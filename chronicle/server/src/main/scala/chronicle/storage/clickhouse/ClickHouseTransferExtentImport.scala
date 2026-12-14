package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ResumableSha256, Uploads}
import chronicle.storage.files.{ByteFailure, Candidate, CandidatePage, Cursor as DiskCursor, ObjectId, RootBinding, Sha256, Shard, WriterGeneration}
import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.security.MessageDigest
import java.util.UUID
import ponygirls.clickhouse.{ReadView, Row, StagedRow}

/** Offline Files products only. A caller supplies the bounded manifest input and the held read facets;
  * nothing here opens a directory, stages a statement, installs a row, or acknowledges a commit. */
private[clickhouse] object ClickHouseTransferExtentImport {
  import ClickHouseFileRows.{Disposition, Entry, Owner, Root, SliceProof, keyId, objectRow, owned, rootRow, span}
  import ClickHouseTransferArchiveFiles.{fileKey, recordDigests}
  import ClickHouseTransferArchiveImportPlan.{Cut as ImportCut, Input, Plan, body, epoch, origin, revisions, validateOrigin}
  import ClickHouseTransferArchiveProducts.*
  import ClickHouseTransferArchiveValues.{check, checked, nativeRowRoom, refuse}
  import ClickHouseTransferFileExtentsRead.{BoundReader, Cut as ReadCut}
  import ClickHouseTransferKindSeam.{Acknowledged, ProductInsert}

  // Whole-directory envelope, in addition to the existing Archive and per-file reader limits.
  val MaxProofRows = 8
  private val MaxObjects = 7
  private val MaxProductBytes = 17125L // Measured control charge of FileObject, FileOwned and FileSpan together.
  private[clickhouse] val InventoryKinds = Vector(ChronicleKinds.FileObject, ChronicleKinds.FileOwned, ChronicleKinds.FileSpan)
  private val MaxCuts = 3
  private val MaxInventoryPages = 8
  private val InventoryPageSize = 4
  private val limits = ClickHouseTransferArchiveImportPlan.limits
  private val population = measuredPopulation
  private val rawStage = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Raw)

  /** Both this inventory and BoundReader must come from the same held root. These methods are physical
    * reads only; in particular implementations must not enter the engine (the inverse checks a live head). */
  trait DirectoryInventory {
    def shards(): Vector[Shard]
    def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage
  }
  final case class UnownedObjects(count: Int, first: ObjectId) extends RuntimeException("unowned immutable objects")

  private def focus(root: RootBinding): Key = fileKey(Logical.FileExtent, FileId(ArchiveOrigin.Epoch(root.archive), 0), Some(0L))
  private def disk[A](k: Key)(work: => A): A = try work catch {
    case _: ByteFailure.Binding => refuse(k, Refusal.RootAuthority)
    case _: ByteFailure => refuse(k, Refusal.InvalidBytes)
  }
  private def bound(k: Key, root: RootBinding, reader: BoundReader): Unit = {
    check(k, root == reader.binding, Refusal.RootAuthority)
    disk(k)(reader.requireUnchanged())
  }
  private def directory(root: RootBinding, reader: BoundReader, inventory: DirectoryInventory, expected: Set[ObjectId]): Unit = {
    val k = focus(root)
    bound(k, root, reader)
    val shards = disk(k)(inventory.shards())
    check(k, shards.size <= MaxInventoryPages, Refusal.Limit)
    check(k, shards.distinct == shards, Refusal.Duplicate)
    val seen = scala.collection.mutable.HashSet.empty[ObjectId]
    var pages = 0
    shards.foreach { shard =>
      var after = Option.empty[DiskCursor]
      var more = true
      while (more) {
        check(k, pages < MaxInventoryPages, Refusal.Limit)
        pages += 1
        val page = disk(k)(inventory.page(shard, after, InventoryPageSize))
        check(k, page.entries.size <= InventoryPageSize, Refusal.Limit)
        check(k, page.next.isEmpty || (page.entries.size == InventoryPageSize && page.next != after), Refusal.InvalidDensity)
        page.entries.foreach {
          case Candidate.Final(id) =>
            check(k, id.shard == shard, Refusal.InvalidBytes)
            check(k, seen.add(id), Refusal.Duplicate)
          case Candidate.Temporary(_) => refuse(k, Refusal.PrivateFileTail)
        }
        after = page.next
        more = after.nonEmpty
      }
    }
    bound(k, root, reader)
    val extra = seen.iterator.filterNot(expected).toVector.sortBy(_.hex)
    extra.headOption.foreach(id => throw UnownedObjects(extra.size, id))
    check(k, expected.subsetOf(seen), Refusal.MissingLink)
  }

  /** These four point prefixes are the reservation state, its negative receipt and the two terminal events.
    * The controller establishes the empty starting inventory before writing this state. */
  private[clickhouse] def requireReserved(v: ReadView, k: Key, at: ExportWitness.Target): Unit = {
    import ClickHouseTransferRows.{Archive, CompleteEvent, Negative, State, VerifiedEvent, state}
    check(k, v.get(State, Archive).contains(state(at.reservation, serving = false)), Refusal.WrongReservation)
    check(k, v.get(Negative, at.reservation.id.value.toString).isEmpty, Refusal.Disabled)
    check(k, v.get(VerifiedEvent, Archive).isEmpty && v.get(CompleteEvent, Archive).isEmpty, Refusal.NotImporting)
  }

  private final case class FileCut(cut: ReadCut, extents: Vector[Record.FileExtent])
  /** `continuations` is the whole resumable raw state of each planned revision (None for a legacy one), folded from the
    * authenticated windows this plan has just read. It lives in this plan's memory only: a Files frame keeps the compact
    * midstate and the frame's reader takes the pending tail from here ([[ClickHouseTransferArchiveImportFrames.stageFiles]]). */
  final class Prepared private[ClickHouseTransferExtentImport] (val root: RootBinding, val revisions: Map[RevisionId, ImportCut],
      val continuations: Map[RevisionId, Option[Bytes]], files: Vector[FileCut], products: Vector[Row], objects: Set[ObjectId]) {
    def rootProduct: Row = rootRow(Root(root, ready = true))

    /** The caller decides at integration whether a source directory holding objects no extent owns is refused
      * or tolerated at a transfer; this unit refuses. A successful census is not proof of the bytes. These
      * independent reads have the native witness but never use a contract cursor as a cut-specific cursor. */
    def verify(at: ExportWitness.Target, read: ClickHouseTransferFileExtentsRead,
        inventory: DirectoryInventory): IO[Unit] = {
      val k = focus(root)
      read.checkCoverage(at, root, products, reader => directory(root, reader, inventory, objects)) *>
        files.traverse_ { file =>
          read.page(at, file.cut, None, Bounds.Production).map { found =>
            check(k, found.next.isEmpty && found.records.map(key) == file.extents.map(key) &&
              found.records.map(encode) == file.extents.map(encode), Refusal.ManifestMismatch)
          }
        }
    }
  }

  /** Preflight the complete ordered live extent set. Input groups are the bounded Archive manifest groups,
    * not a database scan. No FileBlock or bytes kept by an earlier call are needed. */
  def prepare(in: Input, sources: Vector[Record.Source], extents: Vector[Record.FileExtent], placement: Placement,
      reader: BoundReader, inventory: DirectoryInventory, storage: StorageLimits): Prepared = {
    val k = focus(reader.binding)
    val root = placement match {
      case Placement.Files(binding) => binding
      case _ => refuse(k, Refusal.Placement)
    }
    bound(k, root, reader)
    check(k, extents.size <= MaxProofRows && sources.size <= MaxCuts, Refusal.Limit)
    check(k, sources.map(_.session).distinct.size == sources.size &&
      sources.map(s => s.owner -> s.sourceKey).distinct.size == sources.size, Refusal.Duplicate)
    check(k, extents.map(_.objectId).distinct.size == extents.size, Refusal.Duplicate)
    check(k, extents.map(key).sliding(2).forall { pair => pair.size < 2 || keyOrder.lt(pair.head, pair.last) }, Refusal.InvalidDensity)
    var proofs = 0
    extents.foreach { e =>
      check(key(e), e.root == root, Refusal.RootAuthority)
      check(key(e), e.length > 0 && e.objectOffset == 0L && e.offset >= 0L && e.offset <= Long.MaxValue - e.length, Refusal.InvalidBytes)
      check(key(e), e.offset + e.length <= ClickHouseTransferFileExtentsRead.MaxFileBytes, Refusal.Limit)
      proofs += ClickHouseFilePlacement.proofCuts(e.offset, e.length).size
      check(key(e), proofs <= MaxProofRows, Refusal.Limit)
    }
    check(k, extents.size <= MaxObjects, Refusal.Limit)
    val objectIds = extents.map(_.objectId).toSet
    directory(root, reader, inventory, objectIds)
    val byFile = extents.groupBy(_.file)
    val files = Vector.newBuilder[FileCut]
    val products = Vector.newBuilder[Row]
    val planned = Map.newBuilder[RevisionId, ImportCut]
    val continued = Map.newBuilder[RevisionId, Option[Bytes]]
    val origins = scala.collection.mutable.HashSet.empty[ArchiveOrigin]
    val used = scala.collection.mutable.HashSet.empty[ObjectId]
    var cuts = 0
    var fileCuts = 0
    sources.foreach { src =>
      val sk = key(src)
      check(sk, Keys.fits(src.owner) && Keys.fits(src.sourceKey), Refusal.InvalidRecord)
      check(sk, src.revision > 0 || src.tombstone, Refusal.InvalidDensity)
      val rows = revisions(in, src.session)
      check(sk, rows.size <= MaxCuts - cuts, Refusal.Limit)
      cuts += rows.size
      check(sk, if (src.tombstone) rows.isEmpty else rows.size == src.revision && rows.zipWithIndex.forall { (r, i) =>
        r.id == RevisionId(src.session, i + 1)
      }, Refusal.InvalidDensity)
      val distinctOrigins = rows.map(_.origin).distinct
      check(sk, distinctOrigins.map(epoch).distinct.size == distinctOrigins.size, Refusal.Duplicate)
      distinctOrigins.foreach { id =>
        check(sk, origins.add(id), Refusal.Duplicate)
        validateOrigin(in, origin(in, id), rows)
      }
      var prior = Option.empty[(Record.Revision, StoredRevision)]
      rows.foreach { r =>
        check(key(r), r.files >= 0 && r.files <= MaxCuts - fileCuts, Refusal.Limit)
        fileCuts += r.files
        val (cut, observed, ids, native, continuation) = planCut(in, root, reader, src, r, prior, byFile, storage)
        files ++= observed
        ids.foreach(id => check(key(r), used.add(id), Refusal.Duplicate))
        products ++= native
        planned += (r.id -> cut)
        continued += (r.id -> continuation)
        prior = Some(r -> RevRow.value(cut.row))
      }
    }
    check(k, objectIds.subsetOf(used), Refusal.MissingLink)
    bound(k, root, reader)
    charge(k, Vector(rootRow(Root(root, ready = true))), Vector.empty, storage, Bounds.Production.bytes)
    val control = products.result()
    val complement = control.filter(r => InventoryKinds.exists(_.name == r.kind))
    check(k, complement.iterator.map(Measure.of).sum <= MaxProductBytes, Refusal.Limit)
    new Prepared(root, planned.result(), continued.result(), files.result(), control, objectIds)
  }

  private def planCut(in: Input, root: RootBinding, reader: BoundReader, src: Record.Source, row: Record.Revision,
      previous: Option[(Record.Revision, StoredRevision)], byFile: Map[FileId, Vector[Record.FileExtent]],
      storage: StorageLimits): (ImportCut, Vector[FileCut], Vector[ObjectId], Vector[Row], Option[Bytes]) = {
    val k = key(row)
    val o = origin(in, row.origin)
    val envelope = body(in, row, ValueField.Envelope, row.envelope, limits.envelopeBytes)
    check(k, o.id == row.origin && o.session == src.session && Uploads.sourceKey(ClickHouseTransferArchiveProducts.envelope(k, envelope).source) == src.sourceKey,
      Refusal.MissingLink)
    val legacy = row.origin.isInstanceOf[ArchiveOrigin.Legacy]
    val prior = previous.collect { case (r, p) if r.origin == row.origin => p }
    val nativeEpoch = epoch(row.origin)
    val ordinal = prior.fold(0)(_.segments)
    val first = prior.fold(0)(_.messages)
    val firstRecord = prior.fold(0)(_.records)
    val (files, originFiles) = ClickHouseTransferArchiveImportPlan.filesMetadata(in, row)
    check(k, files.size <= MaxCuts && first <= row.messages && row.messages <= o.messageEnd && o.messageEnd <= population.originMessages, Refusal.InvalidDensity)
    if (legacy) check(k, prior.isEmpty && o.rawPath.isEmpty && o.recordEnd == 0 && o.messageEnd == row.messages)
    else check(k, files.size == 1 && o.rawPath.contains(files.head.path) && row.prefix.nonEmpty)
    prior.foreach(p => check(k, p.files.map(_.path) == files.map(_.path).toList, Refusal.InvalidDensity))

    val heldMessages = in.group(Logical.Message, key(o).parts).map(_.asInstanceOf[Record.Message])
    check(k, heldMessages.size == o.messageEnd && heldMessages.map(_.id).distinct.size == heldMessages.size, Refusal.InvalidDensity)
    var messages = MessageCut.empty
    var fragmentOrdinal = 0L
    val stagedMessages = Vector.newBuilder[StagedRow]
    val stagedFragments = Vector.newBuilder[StagedRow]
    val room = storage.stagedRowBytes - Measure.json(src.owner)
    heldMessages.iterator.take(row.messages).zipWithIndex.foreach { (m, i) =>
      check(key(m), m.position == i && m.origin == row.origin, Refusal.InvalidDensity)
      val product = messageRow(m, body(in, m, ValueField.Message, m.message, population.valueBytes), room, population.valueBytes)
      val wire = product.row.values.iterator.collect { case ponygirls.clickhouse.StagedValue.Text(text) => utf8(text).size.toLong }.sum
      check(key(m), product.bytes <= population.originMessageBytes - messages.bytes &&
        product.bytes <= nativeRowRoom(storage.answerBytes) && wire <= nativeRowRoom(storage.answerBytes), Refusal.Limit)
      messages = messages.append(product.message, product.bytes)
      if (i >= first) {
        stagedMessages += product.row
        product.fragments(fragmentOrdinal).foreach { fragment => stagedFragments += fragment; fragmentOrdinal += 1 }
      }
    }

    var records = 0
    val aggregate = MessageDigest.getInstance("SHA-256")
    val resumable = Option.unless(legacy)(ResumableSha256())
    val keys = in.group(Logical.RecordKey, key(o).parts).iterator.buffered
    val stagedKeys = Vector.newBuilder[StagedRow]
    val selected = Vector.newBuilder[FileCut]
    val additions = Vector.newBuilder[(Record.FileExtent, Vector[SliceProof])]
    files.zip(originFiles).foreach { (f, actual) =>
      val fk = key(f)
      val start = prior.fold(0L)(_.files(f.file).bytes)
      val end = f.prefix.length
      val all = byFile.getOrElse(f.origin, Vector.empty)
      var frontier = 0L
      all.foreach { e =>
        check(fk, e.offset == frontier, Refusal.InvalidDensity)
        frontier += e.length
      }
      check(fk, end >= start && end <= actual.length.length && frontier == actual.length.length, Refusal.InvalidDensity)
      val held = all.takeWhile(_.offset < end)
      check(fk, held.lastOption.fold(0L)(e => e.offset + e.length) == end &&
        held.takeWhile(_.offset < start).lastOption.fold(0L)(e => e.offset + e.length) == start, Refusal.InvalidDensity)
      val h = MessageDigest.getInstance("SHA-256")
      var lf = end == 0L
      val parts = held.iterator.flatMap { e =>
        val ek = key(e)
        val objectHash = MessageDigest.getInstance("SHA-256")
        val proof = Vector.newBuilder[SliceProof]
        ClickHouseFilePlacement.proofCuts(e.offset, e.length).map { (from, length) =>
          val bytes = disk(ek)(reader.read(e.objectId, from - e.offset, length.toInt))
          check(ek, bytes.length == length, Refusal.InvalidBytes)
          objectHash.update(bytes); h.update(bytes); aggregate.update(bytes); resumable.foreach(_.update(bytes))
          lf = bytes.last == '\n'.toByte
          if (e.offset >= start) proof += SliceProof(e.objectId, from, length, Sha256.fromBytes(MessageDigest.getInstance("SHA-256").digest(bytes)))
          if (from + length == e.offset + e.length) {
            disk(ek) {
              try { reader.read(e.objectId, e.length, 1); refuse(ek, Refusal.InvalidBytes) }
              catch { case ByteFailure.Short(id) if id == e.objectId => () }
            }
            check(ek, Digest(objectHash.digest().toVector) == e.sha256, Refusal.InvalidBytes)
            if (e.offset >= start) additions += (e -> proof.result())
          }
          bytes.toVector
        }
      }
      recordDigests(fk, parts, ClickHouseTransferFileExtentsRead.MaxFileBytes.toInt).foreach { digests =>
        check(fk, records < population.originRecords, Refusal.Limit)
        if (!legacy) {
          digests.foreach(d => check(fk, keys.hasNext && keys.next() == Record.RecordKey(row.origin, records, d), Refusal.InvalidDensity))
          if (records >= firstRecord) keyRow(row.origin, records, digests).foreach(stagedKeys += _)
        }
        records += 1
      }
      check(fk, Digest(h.digest().toVector) == f.prefix.sha256 && (legacy || lf), Refusal.InvalidBytes)
      selected += FileCut(ReadCut(src.owner, row.id, row.binding, f.origin), held)
    }
    check(k, records >= firstRecord && (legacy || records <= o.recordEnd) && (!keys.hasNext || (keys.head match {
      case r: Record.RecordKey => !legacy && r.index >= records
      case _ => false
    })), Refusal.InvalidDensity)

    val delta = additions.result()
    val msg = stagedMessages.result()
    val fragments = stagedFragments.result()
    val staged = stagedKeys.result()
    val columns = Vector(msg, Vector.empty, staged, fragments)
    val inserts = ChronicleTables.SegmentTables.zip(columns).collect { case (table, data) if data.nonEmpty =>
      ProductInsert(table, src.owner, src.session.toString, data)
    }.toVector
    // Attach the other products and their exact acknowledgements to the last segment. A record can straddle
    // two objects; only the revision cut certifies a record frontier, not an immutable-object boundary.
    val segments = delta.size.max(if (inserts.nonEmpty || records > firstRecord) 1 else 0)
    val assigned = revisionRow(row, envelope, Option.when(legacy)(nativeEpoch), ordinal + segments, files, messages,
      RawCut(records, Digest(aggregate.digest().toVector), resumable.map(_.state.toVector)), limits.envelopeBytes)
    val decoded = RevRow.value(assigned)
    val revision = RevRow.row(decoded.copy(rawState = RevRow.packedRaw(root, resumable.map(ClickHouseFilePlacement.midstate))))
    val names = delta.zipWithIndex.map { case ((e, proof), i) =>
      // Imported ownership has no live writer. The object's own fixed-width address preserves the native shard tag.
      val owner = Owner(src.session, nativeEpoch, ordinal + i, e.file.file, e.offset, e.length, Sha256(e.sha256.hex), WriterGeneration(keyId(e.objectId)))
      e.objectId -> (Vector(objectRow(root, Entry(e.objectId, Disposition.Named, Some(owner), None)), owned(src.session, e.objectId)) ++
        proof.map(span(src.session, nativeEpoch, e.file.file, _)))
    }
    val plan = Plan(inserts, acknowledgements => {
      check(k, acknowledgements.size == inserts.size && acknowledgements.zip(inserts).forall { (a, i) =>
        (a.table, a.namespace, a.source) == ((i.table, i.namespace, i.source)) && a.id.length == RawFiles.StageWidthPlaceholder.length
      }, Refusal.MissingLink)
      val empty = ChronicleTables.SegmentTables.map(_ => "").toVector
      val stages = ChronicleTables.SegmentTables.map(table => acknowledgements.find(_.table == table).fold("")(_.id)).toVector
      check(k, stages(rawStage).isEmpty)
      val ranges = Vector.tabulate(segments) { i =>
        val last = i == segments - 1
        val raw = delta.lift(i).map { (e, _) => RawRange(e.file.file, e.offset, e.length) }.toList
        SegRow.row(StoredSegment(src.session, nativeEpoch, ordinal + i, first, if (last) msg.size else 0, raw, firstRecord,
          if (last) records - firstRecord else 0, if (last) fragments.size else 0, if (last) stages else empty))
      }
      Vector(revision) ++ ranges ++ names.flatMap(_._2)
    })
    val priced = inserts.map(i => Acknowledged(i.table, i.namespace, i.source, ClickHouseTransferRows.SizedStage))
    val control = plan.control(priced)
    check(k, control.forall(ClickHouseTransferFileExtentsRead.readable(storage.answerBytes, _)), Refusal.Limit)
    charge(k, control, inserts, storage, Bounds.Production.bytes)
    (ImportCut(revision, plan), selected.result(), names.map(_._1), control, resumable.map(_.state.toVector))
  }
}
