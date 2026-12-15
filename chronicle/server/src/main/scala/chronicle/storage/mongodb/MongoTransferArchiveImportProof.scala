package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.ResumableSha256
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import scala.collection.mutable

/** Frozen preflight evidence, independent of the target. Keep coordinates and cut proofs, never messages,
  * envelopes, or raw data between windows. The controller checks the frozen frames again on the stage. */
private[mongodb] object MongoTransferArchiveImportProof {
  import MongoTransferArchiveCensus.{RecordRangeBytes, RecordRangeKeys, RecordRangeSpan}
  import MongoTransferArchiveImportValues.*
  import MongoTransferArchiveNative.*

  private val RequestIdentityBytes = 40L

  /** `state`: of a directory archive's cut, the revision's WHOLE raw state (at most 103 bytes) that the raw pass proves against the files' bytes
    * (its hash is `prefix.rawState`); empty for a Store archive, whose terminal frontiers are whole. */
  final class Cut(val id: RevisionId, val requestId: UUID, val origin: ArchiveOrigin, val messages: Int, val base: Int, val files: Vector[Record.RevisionFile],
    val prefix: Option[Prefix], val state: Bytes, val envelopeStage: Long, val envelopeWindows: Long, val binding: UUID) {
    var observedMessages: Messages = emptyMessages
    var messageStageBytes: Long = 0L
  }
  final class Plan private[MongoTransferArchiveImportProof] (
    val sources: Map[UUID, StoredSource], val cuts: Map[RevisionId, Cut], val origins: Map[ArchiveOrigin, Record.Origin],
    val files: Map[FileId, Record.File], val owners: Map[String, Long], val sourceRows: Map[UUID, Record.Source],
    val extents: Map[FileId, Vector[Record.FileExtent]]) {
    def epoch(origin: ArchiveOrigin, focus: Record): ContentEpoch = origin match {
      case ArchiveOrigin.Legacy(id) => ContentEpoch(id.session, id.revision)
      case ArchiveOrigin.Epoch(_) => ContentEpoch(origins.getOrElse(origin, refuse(key(focus), Refusal.MissingLink)).session, 1)
    }
  }

  final class Rows(source: ExportView, kind: Kind, bounds: Bounds) {
    private var after = Option.empty[Cursor]
    private var rows = Iterator.empty[Record]
    private var exhausted = false
    def next: IO[Option[Record]] = IO.defer {
      if (rows.hasNext) IO.pure(Some(rows.next()))
      else if (exhausted) IO.pure(None)
      else source.page(kind, after).flatMap { page =>
        page.check(kind, after, source.witness.snapshot, bounds)
        after = page.next
        exhausted = after.isEmpty
        rows = page.records.iterator
        next
      }
    }
    def foreach(use: Record => IO[Unit]): IO[Unit] = next.flatMap {
      case None => IO.unit
      case Some(row) => use(row) *> IO.defer(foreach(use))
    }
  }

  private final class Scan(source: ExportView, bounds: Bounds, stageBytes: Record => Long, placement: Option[MongoTransferArchiveFiles.Placement]) {
    private val sources = mutable.LinkedHashMap.empty[UUID, Record.Source]
    private val nativeSources = mutable.HashMap.empty[UUID, StoredSource]
    private val owners = mutable.HashMap.empty[String, Long]
    private val pointers = mutable.HashMap.empty[UUID, PublishedGeneration]
    private val cuts = mutable.LinkedHashMap.empty[RevisionId, Cut]
    private val byOrigin = mutable.HashMap.empty[ArchiveOrigin, mutable.ArrayBuffer[Cut]]
    private val origins = mutable.LinkedHashMap.empty[ArchiveOrigin, Record.Origin]
    private val revisionFiles = mutable.LinkedHashMap.empty[RevisionId, mutable.ArrayBuffer[Record.RevisionFile]]
    private val files = mutable.LinkedHashMap.empty[FileId, Record.File]
    private val extents = mutable.LinkedHashMap.empty[FileId, mutable.ArrayBuffer[Record.FileExtent]]
    private val rawCuts = mutable.HashMap.empty[FileId, mutable.ArrayBuffer[(Cut, Record.RevisionFile)]]
    private val blocks = new Rows(source, Kind.ValueBlock, bounds)
    private var retained = 0L
    private var nativePlan = 0L
    private var lastRevision = Option.empty[Cut]

    private def charge(focus: Record, bytes: Long, native: Long = 0L): Unit = {
      need(bytes <= production.planBytes - retained && native <= production.planBytes - nativePlan, focus, Refusal.Limit)
      retained += bytes
      nativePlan += native
    }
    private def one[A <: Record](kind: Kind)(use: A => Unit): IO[Unit] = new Rows(source, kind, bounds).foreach { row =>
      IO(located(row)(use(row.asInstanceOf[A])))
    }
    private def bytes(row: Record, field: ValueField, value: Value): IO[Bytes] = IO.defer {
      reference(value, row) match {
        case None => IO(canonical(row, field, value)(Iterator.empty))
        case Some(ref) =>
          def next(offset: Long): IO[Record.ValueBlock] = blocks.next.flatMap {
            case Some(b: Record.ValueBlock) if b.parent.kind.id < Kind.Revision.id => next(offset)
            case Some(b: Record.ValueBlock) if b.parent == key(row) && b.field == field && b.offset == offset => IO.pure(b)
            case _ => IO.raiseError(TransferFailure(Refusal.InvalidBytes, Some(row.kind), Some(rangeOf(key(row)))))
          }
          offsets(ref).toVector.traverse(next).map(windows => canonical(row, field, value)(windows.iterator))
      }
    }

    private def windowCharge(row: Record, field: ValueField, value: Value): Long = reference(value, row).fold(0L) { ref =>
      val one = stageBytes(Record.ValueBlock(key(row), field, 0L, Vector(0.toByte))) - 1L
      ref.length + offsets(ref).size * one
    }

    private def sourcesPass: IO[Unit] = one[Record.Source](Kind.Source) { row =>
      need(row.revision > 0 && !(row.tombstone && row.published.nonEmpty), row, Refusal.InvalidRecord)
      charge(row, stageBytes(row) + 160L, 144L)
      need(sources.put(row.session, row).isEmpty, row, Refusal.Duplicate)
      if (row.tombstone) nativeSources.put(row.session, MongoTransferArchiveAdmission.source(row, None, None))
    } *> IO.defer {
      if (!sources.valuesIterator.exists(_.published.nonEmpty)) IO.unit
      else one[Record.Generation](Kind.Generation) { g =>
        sources.get(g.id.session).filter(_.published.contains(g.id.id)).foreach { row =>
          need(pointers.put(row.session, pointer(row, g)).isEmpty, row, Refusal.Duplicate)
        }
      }
    }
    private def ownersPass: IO[Unit] = IO.defer {
      val expected = sources.valuesIterator.map(_.owner).toSet
      one[Record.User](Kind.User) { row => if (expected(row.id)) owners.put(row.id, stageBytes(row)) }
    }
    private def originPass: IO[Unit] = one[Record.Origin](Kind.Origin) { row =>
      val source = sources.getOrElse(row.session, refuse(key(row), Refusal.MissingLink))
      need(!source.tombstone && row.messageEnd >= 0 && row.recordEnd >= 0, row, Refusal.InvalidRecord)
      row.id match {
        case ArchiveOrigin.Legacy(id) =>
          need(id.session == row.session && id.revision > 0 && row.rawPath.isEmpty && row.recordEnd == 0, row, Refusal.InvalidRecord)
        case _: ArchiveOrigin.Epoch => need(row.rawPath.nonEmpty, row, Refusal.InvalidRecord)
      }
      charge(row, stageBytes(row) + 144L, 240L)
      need(origins.put(row.id, row).isEmpty, row, Refusal.Duplicate)
    }
    private def filePass: IO[Unit] = one[Record.RevisionFile](Kind.RevisionFile) { row =>
      val group = revisionFiles.getOrElseUpdate(row.revision, mutable.ArrayBuffer.empty)
      need(row.file == group.size && row.origin.file == row.file && row.prefix.length < Long.MaxValue, row, Refusal.InvalidDensity)
      charge(row, stageBytes(row) + 96L)
      group += row
    } *> one[Record.File](Kind.File) { row =>
      need(row.id.file >= 0 && row.length.length < Long.MaxValue && origins.contains(row.id.origin), row, Refusal.InvalidRecord)
      charge(row, stageBytes(row) + 96L, 128L)
      need(files.put(row.id, row).isEmpty, row, Refusal.Duplicate)
    }
    /** The family's placement is the manifest's: a Store family reads no extents, a Files family only its own root. */
    private def placementPass: IO[Unit] = IO {
      (source.witness.header.placement, placement) match {
        case (Placement.Store, None) => ()
        case (Placement.Files(root), Some(held)) => if (held.root != root) throw MongoTransferArchiveFiles.refusal(Refusal.RootAuthority)
        case _ => throw TransferFailure(Refusal.Placement)
      }
    }
    private def extentPass: IO[Unit] = if (placement.isEmpty) IO.unit else one[Record.FileExtent](Kind.FileExtent) { row =>
      need(files.contains(row.file), row, Refusal.MissingLink)
      need(row.root == placement.get.root, row, Refusal.RootAuthority)
      charge(row, stageBytes(row) + 96L)
      extents.getOrElseUpdate(row.file, mutable.ArrayBuffer.empty) += row
    }
    private def revisionPass: IO[Unit] = new Rows(source, Kind.Revision, bounds).foreach { record =>
      val row = record.asInstanceOf[Record.Revision]
      bytes(row, ValueField.Envelope, row.envelope).map { canonical => located(row) {
        val owner = sources.getOrElse(row.id.session, refuse(key(row), Refusal.MissingLink))
        val origin = origins.getOrElse(row.origin, refuse(key(row), Refusal.MissingLink))
        val prior = lastRevision.filter(_.id.session == row.id.session)
        val parts = revisionFiles.remove(row.id).fold(Vector.empty[Record.RevisionFile])(_.toVector)
        need(!owner.tombstone && owner.revision >= row.id.revision && row.id.revision == prior.fold(1)(x => Math.incrementExact(x.id.revision)),
          row, Refusal.InvalidDensity)
        need(origin.session == row.id.session && parts.size == row.files && parts.forall(_.origin.origin == row.origin), row, Refusal.MissingLink)
        val group = byOrigin.getOrElseUpdate(row.origin, mutable.ArrayBuffer.empty)
        val previous = group.lastOption
        need(previous.isEmpty || previous == prior, row, Refusal.InvalidDensity)
        previous.foreach { cut =>
          need(row.messages >= cut.messages && parts.size == cut.files.size && parts.zip(cut.files).forall { (now, before) =>
            now.path == before.path && now.prefix.length >= before.prefix.length
          }, row, Refusal.InvalidDensity)
        }
        val base = previous.fold(row.id.revision)(_.base)
        val request = decodedEnvelope(row, canonical)
        val evidence = row.prefix.fold(MongoTransferArchiveAdmission.CutEvidence(emptyMessages.chain, None, None)) { p =>
          MongoTransferArchiveAdmission.CutEvidence(p.messageChain, p.messageTime, Some(p))
        }
        MongoTransferArchiveAdmission.revision(row, canonical, origin, base, parts, evidence)
        if (row.id.revision == owner.revision) {
          val native = MongoTransferArchiveAdmission.source(owner, Some(request.source), pointers.get(owner.session))
          nativeSources.put(owner.session, native)
        }
        // Hash the full SHA state proof: the logical cut keeps no pending raw bytes.
        val prefix = row.prefix.map(p => p.copy(rawState = Digest.hash(p.rawState).bytes))
        val windows = windowCharge(row, ValueField.Envelope, row.envelope)
        val state = if (placement.nonEmpty) row.prefix.fold(Vector.empty[Byte])(_.rawState) else Vector.empty[Byte]
        val cut = new Cut(row.id, request.requestId, row.origin, row.messages, base, parts, prefix, state, stageBytes(row), windows, row.binding)
        charge(row, 400L + RequestIdentityBytes + state.size, 304L + (if (windows > 0) 192L else 0L))
        cuts.put(row.id, cut)
        group += cut
        lastRevision = Some(cut)
        parts.foreach { file =>
          need(files.get(file.origin).exists(_.length.length >= file.prefix.length), file, Refusal.MissingLink)
          rawCuts.getOrElseUpdate(file.origin, mutable.ArrayBuffer.empty) += ((cut, file))
        }
      }}
    } *> IO {
      val named = mutable.HashSet.empty[(String, String)]
      sources.valuesIterator.foreach { row =>
        need(nativeSources.contains(row.session) && owners.contains(row.owner), row, Refusal.MissingLink)
        need(named.add(row.owner -> row.sourceKey), row, Refusal.Duplicate)
      }
      revisionFiles.valuesIterator.flatMap(_.headOption).foreach(f => refuse(key(f), Refusal.MissingLink))
      origins.valuesIterator.foreach { row =>
        val last = byOrigin.get(row.id).flatMap(_.lastOption).getOrElse(refuse(key(row), Refusal.MissingLink))
        need(row.messageEnd == last.messages && row.recordEnd == last.prefix.fold(0)(_.recordCount), row, Refusal.InvalidDensity)
      }
      files.valuesIterator.foreach { row =>
        val cut = rawCuts.get(row.id).flatMap(_.lastOption).getOrElse(refuse(key(row), Refusal.MissingLink))._2
        need(cut.prefix == row.length, row, Refusal.InvalidBytes)
      }
    }

    private def messagePass: IO[Unit] = IO.defer {
      val expected = origins.valuesIterator.buffered
      var active = Option.empty[(Record.Origin, scala.collection.BufferedIterator[Cut])]
      var state = emptyMessages
      def compare(cuts: scala.collection.BufferedIterator[Cut]): Unit = {
        while (cuts.hasNext && cuts.head.messages == state.count) {
          val cut = cuts.next()
          if (!cut.prefix.forall(state.matches)) refuse(revisionKey(Kind.Revision, cut.id), Refusal.InvalidRecord)
          cut.observedMessages = state
        }
      }
      def end(): Unit = active.foreach { (origin, cuts) =>
        compare(cuts)
        need(!cuts.hasNext && state.count == origin.messageEnd, origin, Refusal.InvalidDensity)
        active = None
      }
      def begin(origin: Record.Origin): Unit = {
        state = emptyMessages
        val cuts = byOrigin(origin.id).iterator.buffered
        active = Some(origin -> cuts)
        compare(cuts)
      }
      new Rows(source, Kind.Message, bounds).foreach { record =>
        val row = record.asInstanceOf[Record.Message]
        bytes(row, ValueField.Message, row.message).map { canonical => located(row) {
          if (!active.exists(_._1.id == row.origin)) {
            end()
            while (expected.hasNext && expected.head.messageEnd == 0) { begin(expected.next()); end() }
            need(expected.hasNext && expected.head.id == row.origin, row, Refusal.MissingLink)
            begin(expected.next())
          }
          val (origin, cuts) = active.get
          need(row.position == state.count && state.count < origin.messageEnd, row, Refusal.InvalidDensity)
          state = state.add(message(row, canonical))
          if (row.origin.isInstanceOf[ArchiveOrigin.Legacy]) cuts.head.messageStageBytes = cuts.head.messageStageBytes.max(stageBytes(row) +
            windowCharge(row, ValueField.Message, row.message))
          if (reference(row.message, row).nonEmpty) charge(row, 0L, 192L)
          compare(cuts)
        }}
      } *> IO { end(); while (expected.hasNext) { begin(expected.next()); end() } }
    }

    private def rawPass: IO[Unit] = IO.defer {
      val expected = files.valuesIterator.buffered
      val observed = new KindAccumulator(Kind.RecordKey)
      final class Raw(val file: Record.File) {
        val hash = ResumableSha256()
        val cuts = rawCuts(file.id).iterator.buffered
        val line = new ByteArrayOutputStream()
        var records = 0
        private var rangeStart = -1L
        private var rangeKeys = 0
        private var consumed = 0L
        if (file.id.origin.isInstanceOf[ArchiveOrigin.Epoch]) {
          // In readback, successive windows without an intervening revision cut cannot both be shorter
          // than half a block. Each extra window/cut boundary splits at most one sparse range.
          val windows = (file.length.length / BlockBytes) * 2L + rawCuts(file.id).size + 2L
          val ceiling = production.planBytes / RecordRangeBytes
          need(windows <= ceiling, file, Refusal.Limit)
          charge(file, 0L, windows * RecordRangeBytes)
        }
        def compare(): Unit = while (cuts.hasNext && cuts.head._2.prefix.length == hash.length) {
          val (cut, row) = cuts.next()
          need(Digest(hash.digest.toVector) == row.prefix.sha256, row, Refusal.InvalidBytes)
          if (!cut.prefix.forall(p => records == p.recordCount && line.size() == 0 && Digest.hash(hash.state.toVector).bytes == p.rawState))
            refuse(revisionKey(Kind.Revision, cut.id), Refusal.InvalidBytes)
        }
        def write(raw: Array[Byte], start: Int, size: Int): Unit = {
          hash.update(raw, start, size)
          if (file.id.origin.isInstanceOf[ArchiveOrigin.Epoch]) {
            val meter = new Meter(key(file), production)
            val end = start + size
            var at = start
            while (at < end) {
              var through = at
              while (through < end && raw(through) != '\n'.toByte) through += 1
              val complete = through < end
              if (complete) through += 1
              need(through - at <= production.lineBytes - line.size(), file, Refusal.Limit)
              line.write(raw, at, through - at)
              if (complete) {
                val bytes = line.toByteArray
                var keys = 0
                records = rawRecords(bytes, bytes.length, records, meter) { (index, ids) =>
                  val hashes = ids.map(id => Digest.hash(utf8(id))).distinct.sortWith((a,b) => a.hex < b.hex)
                  keys += hashes.size
                  hashes.foreach(digest => observed.add(Record.RecordKey(file.id.origin, index, digest)))
                }
                if (keys > 0) {
                  val endOfLine = consumed + through - start
                  if (rangeStart < 0 || endOfLine - rangeStart > RecordRangeSpan || rangeKeys.toLong + keys > RecordRangeKeys) {
                    charge(file, 0L, RecordRangeBytes)
                    rangeStart = endOfLine - bytes.length
                    rangeKeys = 0
                  }
                  rangeKeys += keys
                }
                line.reset()
              }
              at = through
            }
            consumed += size
          }
        }
        def add(row: Record.FileBlock): Unit = {
          need(hash.length == row.offset && row.offset < file.length.length && row.offset % BlockBytes == 0 &&
            row.bytes.size.toLong == (file.length.length - row.offset).min(BlockBytes), row, Refusal.InvalidBytes)
          feed(row.bytes.toArray)
        }
        def feed(bytes: Array[Byte]): Unit = {
          var at = 0
          compare()
          while (at < bytes.length) {
            val size = cuts.headOption.fold(bytes.length - at)((_, cut) => (cut.prefix.length - hash.length).min(bytes.length - at).toInt)
            need(size > 0, file, Refusal.InvalidBytes)
            write(bytes, at, size)
            at += size
            compare()
          }
        }
        def finish(): Unit = {
          compare()
          need(!cuts.hasNext && line.size() == 0 && hash.length == file.length.length &&
            Digest(hash.digest.toVector) == file.length.sha256, file, Refusal.InvalidBytes)
        }
      }
      var current = Option.empty[Raw]
      // The bytes of a file in a directory are the borrowed objects the extents name, in extent order: no block of the
      // manifest stands for them, and the same prefix, line and record-key proofs are drawn from what the root holds.
      def borrowed(held: MongoTransferArchiveFiles.Placement): IO[Unit] = IO.blocking {
        files.valuesIterator.foreach { file => located(file) {
          val raw = new Raw(file)
          var at = 0L
          extents.get(file.id).fold(Vector.empty[Record.FileExtent])(_.toVector).foreach { e =>
            need(e.offset == at && e.length > 0L && e.objectOffset == 0L && e.length <= file.length.length - at, file, Refusal.InvalidDensity)
            var done = 0L
            while (done < e.length) {
              val size = math.min(BlockBytes.toLong, e.length - done).toInt
              val got = MongoTransferArchiveFiles.boundary { held.live(); held.borrow.read(e.objectId, done, size) }
              need(got.length == size, file, Refusal.InvalidBytes)
              raw.feed(got)
              done += size
            }
            at += e.length
          }
          raw.finish()
        }}
      }
      val pass: IO[Unit] = placement.fold(new Rows(source, Kind.FileBlock, bounds).foreach { record =>
        val row = record.asInstanceOf[Record.FileBlock]
        IO(located(row) {
          if (!current.exists(_.file.id == row.file)) {
            current.foreach(_.finish())
            while (expected.hasNext && expected.head.length.length == 0L) new Raw(expected.next()).finish()
            need(expected.hasNext && expected.head.id == row.file, row, Refusal.MissingLink)
            current = Some(new Raw(expected.next()))
          }
          current.get.add(row)
        })
      } *> IO { current.foreach(_.finish()); while (expected.hasNext) new Raw(expected.next()).finish() })(borrowed)
      pass *> IO.defer {
        val wanted = observed.finish()
        val claimed = new KindAccumulator(Kind.RecordKey)
        one[Record.RecordKey](Kind.RecordKey)(claimed.add) *> IO {
          val actual = claimed.finish()
          wanted.ranges.zipAll(actual.ranges, null, null).find((a, b) => a != b).foreach { (a, b) =>
            throw TransferFailure(Refusal.InvalidRecord, Some(Kind.RecordKey), Some(Option(a).getOrElse(b).range))
          }
        }
      }
    }

    /** Before reserve, the whole directory against the extents the manifest names: an object no extent owns vetoes the
      * admission (nothing is erased, adopted or copied), and the root is held and listed page by page. */
    private def directoryPass: IO[Unit] = placement.fold(IO.unit) { held =>
      IO.blocking { MongoTransferArchiveFiles.directory(held, extents.valuesIterator.flatMap(_.iterator.map(_.objectId)).toSet); () }
    }

    def build: IO[Plan] = placementPass *> sourcesPass *> ownersPass *> originPass *> filePass *> extentPass *> revisionPass *> messagePass *> rawPass *>
      directoryPass *> IO {
      new Plan(nativeSources.toMap, cuts.toMap, origins.toMap, files.toMap, owners.toMap, sources.toMap, extents.view.mapValues(_.toVector).toMap)
    }
  }

  def prepare(source: ExportView, bounds: Bounds, stageBytes: Record => Long, placement: Option[MongoTransferArchiveFiles.Placement] = None): IO[Plan] = IO.defer {
    new Scan(source, bounds, stageBytes, placement).build
  }
}
