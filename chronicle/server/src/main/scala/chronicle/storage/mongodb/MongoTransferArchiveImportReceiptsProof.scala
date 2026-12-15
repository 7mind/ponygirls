package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.api.{IngestReceipt, UploadOpen}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import org.bson.BsonDocument
import scala.collection.mutable

/** Prove both joins from the frozen source, in short ordered reads. Only intent coordinates and measured
  * costs survive the proof; declarations and marker payloads are not retained in the preflight directory. */
private[mongodb] object MongoTransferArchiveImportReceiptsProof {
  import MongoTransferArchiveImportReceipts.*
  import MongoTransferArchiveImportProof.{Plan as Archive, Rows}
  import MongoTransferArchiveImportValues.{canonical, located, need, offsets, reference}
  import MongoTransferArchiveNative.refuse
  import MongoTransferArchiveReceiptsAdmission as Admission
  import MongoTransferKindSeam.Cost

  private val IntentSlotBytes = 512L
  private final case class Slot(id: Key, intent: Admission.Intent, readBytes: Long)
  private final case class TerminalCost(frame: Digest, cost: Cost)

  private def room(bounds: Bounds, row: Record, bytes: Long): Unit = need(bytes <= bounds.bytes, row, Refusal.Limit)
  private def product(row: Record, collection: Collection, doc: BsonDocument): Cost = {
    val made = Admission.cost(row, collection, doc, UnitBounds.production, ContentLimits.production)
    Cost(made.documents, made.indexEntries, made.bsonBytes, made.largestDocument)
  }
  private def stored(archive: Archive, row: Record.IngestReceipt, json: io.circe.Json): StoredReceipt = {
    val result = Admission.decode(IngestReceipt.codecJson, json, meter(row))._1
    val source = archive.sources.getOrElse(result.sessionId, refuse(key(row), Refusal.MissingLink))
    val receipt = Admission.receipt(row, json, source, None)
    // A matching terminal and receipt are not independent evidence: both must agree with the retained envelope.
    if (!source.tombstone) {
      val revision = RevisionId(result.sessionId, result.revision)
      need(archive.cuts.get(revision).exists(_.requestId == result.requestId), row, Refusal.MissingLink)
    }
    receipt
  }

  final class Plan private[MongoTransferArchiveImportReceiptsProof] (archive: Archive, bounds: Bounds,
    stageBytes: Record => Long, windows: Record => Long, commits: Map[Key, Long], terminals: Map[Key, TerminalCost], markerPeak: Cost) {
    def cost(row: Record, resolve: Resolve[IO]): IO[Cost] = IO(Admission.charge(row)) *> IO.defer {
      row match {
        case r: Record.IngestReceipt =>
          val scratch = stageBytes(r) + windows(r)
          val commit = commits.get(key(r))
          room(bounds, r, scratch + math.max(archive.owners.getOrElse(r.owner, 0L), commit.getOrElse(0L)))
          resolve(r, ValueField.Result, r.result).map { json => located(r) {
            val bare = stored(archive, r, json)
            // The frozen join has already proved that this intent's committed result is this very receipt.
            val native = if (commit.nonEmpty) bare.copy(digest = MongoUploads.receiptDigest(bare.digest)) else bare
            product(r, Receipts.collection, Receipts.document(native))
          }}
        case r: Record.TerminalUpload => IO {
          val done = terminals.getOrElse(key(r), refuse(key(r), Refusal.MissingLink))
          need(done.frame == Digest.hash(encode(r)), r, Refusal.ManifestMismatch)
          done.cost
        }
        // The separate, complete marker walk used the actual checked builder for every marker. Pricing
        // the largest product here avoids retaining one locator per marker; control charges each scratch row itself.
        case _: Record.UploadPart => IO.pure(markerPeak)
        case _ => IO(refuse(key(row), Refusal.InvalidRecord))
      }
    }
  }

  private final class Scan(archive: Archive, input: ExportView, bounds: Bounds, stageBytes: Record => Long, windows: Record => Long, files: Boolean) {
    private val slots = mutable.ArrayBuffer.empty[Slot]
    private val owners = mutable.Map.empty[String, Long]
    private val binds = mutable.Map.empty[Key, Admission.Binding]
    private val terminals = mutable.Map.empty[Key, TerminalCost]
    private val blocks = new Rows(input, Kind.ValueBlock, bounds)
    private val parts = new Rows(input, Kind.UploadPart, bounds)
    private var nextPart = Option.empty[Record.UploadPart]
    private var partsEnded = false
    private var markerPeak = Cost(0, 0, 0, 0)

    private def attemptOrder: IO[Map[Key, Long]] = {
      var bytes = 0L
      new Rows(input, Kind.TerminalUpload, bounds).foreach { row => IO(located(row) {
        val r = row.asInstanceOf[Record.TerminalUpload]
        Admission.charge(r)
        val size = IntentSlotBytes + 2L * (r.owner.length.toLong + r.sourceKey.length)
        need(size <= Admission.PlanBytes - bytes, r, Refusal.Limit)
        bytes += size
        val intent = Admission.intent(r)
        val promotionRead = if (intent.committed) stageBytes(r) + windows(r) else 0L
        slots += Slot(key(r), intent, promotionRead)
        owners.getOrElseUpdate(r.owner, 0L)
      }) } *> IO {
        def group(s: Slot) = intentKey(s.intent.owner, s.intent.key, s.intent.request)
        var previous = Option.empty[Slot]
        val commits = Map.newBuilder[Key, Long]
        slots.sortInPlaceBy(s => (group(s), s.intent.serial))(using Ordering.Tuple2(using keyOrder, Ordering.Int))
        slots.foreach { s =>
          previous.filter(p => group(p) == group(s)).foreach(p => Admission.intentOrder(p.intent, s.intent, s.id))
          if (s.intent.committed) commits += group(s) -> s.readBytes
          previous = Some(s)
        }
        slots.clear()
        commits.result()
      }
    }

    private def resolve(row: Record, field: ValueField, value: Value): IO[io.circe.Json] = IO.defer {
      def next(offset: Long): IO[Record.ValueBlock] = blocks.next.flatMap {
        case Some(b: Record.ValueBlock) if keyOrder.lt(b.parent, key(row)) => next(offset)
        case Some(b: Record.ValueBlock) if b.parent == key(row) && b.field == field && b.offset == offset => IO.pure(b)
        case _ => IO(refuse(key(row), Refusal.InvalidBytes))
      }
      reference(value, row).fold(IO(canonical(row, field, value)(Iterator.empty))) { ref =>
        offsets(ref).toVector.traverse(next).map(found => canonical(row, field, value)(found.iterator))
      }.map(json(row))
    }

    private def receipts(commits: Map[Key, Long]): IO[Unit] = {
      var charged = 0L
      var previous = Option.empty[(String, String)]
      new Rows(input, Kind.IngestReceipt, bounds).foreach { row =>
        val r = row.asInstanceOf[Record.IngestReceipt]
        IO {
          Admission.charge(r)
          val name = r.owner -> r.sourceKey
          if (!previous.contains(name)) {
            charged = Admission.chargeSource(key(r), r.owner, r.sourceKey, charged, Admission.PlanBytes)
            previous = Some(name)
          }
        } *> commits.get(key(r)).traverse_ { peer =>
          IO(room(bounds, r, stageBytes(r) + windows(r) + peer)) *> resolve(r, ValueField.Result, r.result).map { result =>
            binds.put(key(r), Admission.binding(r.owner, r.sourceKey, stored(archive, r, result)))
          }.void
        }
      }
    }

    private def cut(r: Record.TerminalUpload, number: Int, compareState: Boolean): Option[Admission.Cut] =
      archive.sources.get(r.session).filterNot(_.tombstone).map { source =>
        val id = RevisionId(r.session, number)
        val at = key(r)
        val candidate = archive.cuts.getOrElse(id, refuse(at, Refusal.MissingLink))
        val epoch = candidate.origin match {
          case ArchiveOrigin.Epoch(id) => id
          case _ => refuse(at, Refusal.MissingLink)
        }
        val file = candidate.files.headOption.getOrElse(refuse(at, Refusal.MissingLink))
        val prefix = candidate.prefix.getOrElse(refuse(at, Refusal.MissingLink))
        // Archive proof retains only a hash of the midstate. Supply the actual bytes after checking
        // that hash when the builder compares the committed or unchanged-base raw frontier.
        // A directory archive's frontier is compact: the admission compares it with the whole state the cut keeps, which the raw pass proved.
        val verified = if (!compareState) prefix else if (files) prefix.copy(rawState = candidate.state) else {
          need(Digest.hash(r.end.rawState).bytes == prefix.rawState, r, Refusal.InvalidBytes)
          prefix.copy(rawState = r.end.rawState)
        }
        Admission.Cut(source.owner, source.key, id, epoch, file.path, file.prefix.sha256.hex, verified)
      }

    private def terminal(r: Record.TerminalUpload): IO[Unit] = for {
      scratch <- IO(located(r) {
        Admission.charge(r)
        val size = stageBytes(r)
        room(bounds, r, size + owners.getOrElse(r.owner, refuse(key(r), Refusal.MissingLink)) + windows(r))
        size
      })
      supplied <- resolved(r, resolve)
      a <- IO(located(r) {
        val open = Admission.decode(UploadOpen.codecJson, supplied.declaration, meter(r))._1
        // A nonzero head was required at open. Purge can remove its cut, but not the source identity.
        if (open.expectedRevision > 0) need(archive.sources.get(r.session).exists(s =>
          s.owner == r.owner && s.key == r.sourceKey && s.head >= open.expectedRevision), r, Refusal.MissingLink)
        val binding = binds.get(intentKey(r.owner, r.sourceKey, r.request))
        val base = Option.when(r.append)(cut(r, open.expectedRevision, r.base.rawBytes == r.end.rawBytes)).flatten
        val committed = Option.when(r.terminal == Terminal.Committed) {
          need(open.expectedRevision < Int.MaxValue && archive.sources.contains(r.session), r, Refusal.MissingLink)
          cut(r, open.expectedRevision + 1, true)
        }.flatten
        val tail = if (r.terminal == Terminal.Committed) committed else base.filter(_ => r.base.rawBytes == r.end.rawBytes)
        val frontier = if (files) Admission.Frontier.Compact(tail.map(_.prefix.rawState)) else Admission.Frontier.Whole
        val checked = Admission.terminal(r, supplied, Admission.Related(base, committed, binding), frontier)
        val cost = product(r, UploadRows.attempts, UploadRows.terminalDocument(checked))
        terminals.put(key(r), TerminalCost(Digest.hash(encode(r)), cost))
        checked
      })
      _ <- markers(r, a, scratch)
    } yield ()

    private def peek: IO[Option[Record.UploadPart]] = IO.defer {
      if (nextPart.nonEmpty || partsEnded) IO.pure(nextPart)
      else parts.next.map { row =>
        nextPart = row.map(_.asInstanceOf[Record.UploadPart])
        partsEnded = row.isEmpty
        nextPart
      }
    }
    private def markers(r: Record.TerminalUpload, a: MongoUpload, parentBytes: Long): IO[Unit] = {
      var previous = Option.empty[UploadRows.TerminalPart]
      var count = 0
      val parent = key(r)
      def step: IO[Unit] = peek.flatMap {
        case Some(p) if p.upload == r.upload => IO(located(p) {
          count += 1
          need(count <= Admission.MaxMarkers, p, Refusal.Limit)
          room(bounds, p, stageBytes(p) + parentBytes)
          val part = Admission.marker(a, p)
          need(previous.forall(old => old.ordinal < part.ordinal && old.end.precedes(part.end)), p, Refusal.InvalidRecord)
          val cost = product(p, UploadRows.parts, UploadRows.terminalPartDocument(a, part))
          if (cost.bsonBytes > markerPeak.bsonBytes) markerPeak = cost
          nextPart = None
          previous = Some(part)
        }) *> IO.defer(step)
        case Some(p) if keyOrder.lt(Key(Kind.TerminalUpload, Vector(Part.Id(p.upload))), parent) => IO(refuse(key(p), Refusal.MissingLink))
        case _ => IO.unit
      }
      step
    }

    def prove: IO[Plan] = for {
      commits <- attemptOrder
      _ <- new Rows(input, Kind.User, bounds).foreach { row => IO {
        val user = row.asInstanceOf[Record.User]
        if (owners.contains(user.id)) owners.update(user.id, stageBytes(user))
      }}
      _ <- receipts(commits)
      _ <- new Rows(input, Kind.TerminalUpload, bounds).foreach(row => terminal(row.asInstanceOf[Record.TerminalUpload]))
      extra <- peek
      _ <- IO(extra.foreach(row => refuse(key(row), Refusal.MissingLink)))
    } yield new Plan(archive, bounds, stageBytes, windows, commits, terminals.toMap, markerPeak)
  }

  def prepare(archive: Archive, input: ExportView, bounds: Bounds, stageBytes: Record => Long, windows: Record => Long, files: Boolean): IO[Plan] = IO.defer {
    new Scan(archive, input, bounds, stageBytes, windows, files).prove
  }
}
