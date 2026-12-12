package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{Uploads, Wire}
import chronicle.api.{IngestReceipt, UploadOpen}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.lang.ref.WeakReference
import org.bson.BsonDocument
import ponygirls.mongodb.MongoStore
import scala.collection.mutable

/** Cost walks 27, 28, 29 in manifest order. The only alternate order retained is the bounded directory
  * of intent coordinates. Merge markers against their checked parent before discarding that parent. */
private[mongodb] object MongoTransferArchiveImportReceiptsProof {
  import MongoTransferArchiveImportReceipts.*
  import MongoTransferArchiveImportProof.{Plan as Archive, Rows}
  import MongoTransferArchiveImportValues.{located, need}
  import MongoTransferArchiveNative.refuse
  import MongoTransferArchiveReceiptsAdmission as Admission
  import MongoTransferKindSeam.Cost

  private val IntentSlotBytes = 512L
  private final case class Slot(id: Key, intent: Admission.Intent, readBytes: Long)
  private final case class Commit(readBytes: Long, var binding: Option[Admission.Binding])

  final class Plan private[MongoTransferArchiveImportReceiptsProof] (archive: Archive, input: ExportView, bounds: Bounds,
    stageBytes: Record => Long, windows: Record => Long, commits: Map[Key, Commit], owners: Map[String, Long]) {
    private val hold = new WeakReference(input)
    private val parts = new Rows(hold.get(), Kind.UploadPart, bounds)
    private var nextPart = Option.empty[Record.UploadPart]
    private var lastProven = Option.empty[Key]
    private var partsEnded = false
    private var markerPeak = Cost(0, 0, 0, 0)
    private var receiptPlanBytes = 0L
    private var receiptSource = Option.empty[(String, String)]

    private def room(row: Record, bytes: Long): Unit = need(bytes <= bounds.bytes, row, Refusal.Limit)
    private def product(row: Record, collection: Collection, doc: BsonDocument): Cost = {
      val made = Admission.cost(row, collection, doc, UnitBounds.production, ContentLimits.production)
      Cost(made.documents, made.indexEntries, made.bsonBytes, made.largestDocument)
    }
    private def receipt(r: Record.IngestReceipt, resolve: Resolve[IO]): IO[Cost] = resolve(r, ValueField.Result, r.result).map { json => located(r) {
      val result = Admission.decode(IngestReceipt.codecJson, json, meter(r))._1
      val source = archive.sources.getOrElse(result.sessionId, refuse(key(r), Refusal.MissingLink))
      val stored = Admission.receipt(r, json, source, None)
      val commit = commits.get(key(r))
      val scratch = stageBytes(r) + windows(r)
      room(r, scratch + math.max(archive.owners(source.owner), commit.fold(0L)(_.readBytes)))
      val name = r.owner -> r.sourceKey
      if (!receiptSource.contains(name)) {
        receiptPlanBytes = Admission.chargeSource(key(r), r.owner, r.sourceKey, receiptPlanBytes, Admission.PlanBytes)
        receiptSource = Some(name)
      }
      // A prefix is priced here, but the terminal's later cost must prove the exact binding before reservation.
      val native = commit.fold(stored) { c =>
        c.binding = Some(Admission.binding(r.owner, r.sourceKey, stored))
        stored.copy(digest = MongoUploads.receiptDigest(stored.digest))
      }
      product(r, Receipts.collection, Receipts.document(native))
    }}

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
        // Archive proof retains only the hash of each validated midstate. Supply the actual bytes only
        // after checking that hash, and only for the committed or unchanged-base comparison.
        val verified = if (compareState) {
          need(Digest.hash(r.end.rawState).bytes == prefix.rawState, r, Refusal.InvalidBytes)
          prefix.copy(rawState = r.end.rawState)
        } else prefix
        Admission.Cut(source.owner, source.key, id, epoch, file.path, file.prefix.sha256.hex, verified)
      }

    private def terminal(r: Record.TerminalUpload, resolve: Resolve[IO]): IO[Cost] = for {
      supplied <- resolved(r, resolve)
      checked <- IO(located(r) {
        val open = Admission.decode(UploadOpen.codecJson, supplied.declaration, meter(r))._1
        val binding = commits.get(intentKey(r.owner, r.sourceKey, r.request)).flatMap(_.binding)
        val base = Option.when(r.append)(cut(r, open.expectedRevision, r.base.rawBytes == r.end.rawBytes)).flatten
        val committed = Option.when(r.terminal == Terminal.Committed) {
          need(open.expectedRevision < Int.MaxValue && archive.sources.contains(r.session), r, Refusal.MissingLink)
          cut(r, open.expectedRevision + 1, true)
        }.flatten
        val a = Admission.terminal(r, supplied, Admission.Related(base, committed, binding))
        val scratch = stageBytes(r)
        room(r, scratch + owners.getOrElse(r.owner, refuse(key(r), Refusal.MissingLink)) + windows(r))
        (a, scratch, product(r, UploadRows.attempts, UploadRows.terminalDocument(a)))
      })
      (a, scratch, cost) = checked
      _ <- markers(r, a, scratch)
    } yield cost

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
          room(p, stageBytes(p) + parentBytes)
          val part = Admission.marker(a, p)
          need(previous.forall(old => old.ordinal < part.ordinal && old.end.precedes(part.end)), p, Refusal.InvalidRecord)
          val cost = product(p, UploadRows.parts, UploadRows.terminalPartDocument(a, part))
          if (cost.bsonBytes > markerPeak.bsonBytes) markerPeak = cost
          nextPart = None
          previous = Some(part)
          lastProven = Some(key(p))
        }) *> IO.defer(step)
        case Some(p) if keyOrder.lt(Key(Kind.TerminalUpload, Vector(Part.Id(p.upload))), parent) => IO(refuse(key(p), Refusal.MissingLink))
        case _ => IO.unit
      }
      step
    }

    def cost(row: Record, resolve: Resolve[IO]): IO[Cost] = IO(Admission.charge(row)) *> IO.defer {
      row match {
        case r: Record.IngestReceipt => receipt(r, resolve)
        case r: Record.TerminalUpload => terminal(r, resolve)
        case r: Record.UploadPart => IO {
          // All markers up to this frontier were checked by the ordered join; a trailing orphan has no parent.
          need(lastProven.exists(keyOrder.gteq(_, key(r))), r, Refusal.MissingLink)
          markerPeak
        }
        case _ => IO(refuse(key(row), Refusal.InvalidRecord))
      }
    }
  }

  def prepare(archive: Archive, input: ExportView, bounds: Bounds, stageBytes: Record => Long, windows: Record => Long): IO[Plan] = IO.defer {
    val slots = mutable.ArrayBuffer.empty[Slot]
    val attempts = new Rows(input, Kind.TerminalUpload, bounds)
    val owners = mutable.Map.empty[String, Long]
    var bytes = 0L
    attempts.foreach { row => IO(located(row) {
      val r = row.asInstanceOf[Record.TerminalUpload]
      Admission.charge(r)
      val at = key(r)
      val size = IntentSlotBytes + 2L * (r.owner.length.toLong + r.sourceKey.length)
      need(size <= Admission.PlanBytes - bytes, r, Refusal.Limit)
      bytes += size
      val intent = Admission.intent(r)
      val promotionRead = if (intent.committed) stageBytes(r) + windows(r) else 0L
      slots += Slot(at, intent, promotionRead)
      owners.getOrElseUpdate(r.owner, 0L)
    }) } *> IO {
      def group(s: Slot) = intentKey(s.intent.owner, s.intent.key, s.intent.request)
      var previous = Option.empty[Slot]
      val commits = Map.newBuilder[Key, Commit]
      slots.sortInPlaceBy(s => (group(s), s.intent.serial))(using Ordering.Tuple2(keyOrder, Ordering.Int))
      slots.foreach { s =>
        previous.filter(p => group(p) == group(s)).foreach(p => Admission.intentOrder(p.intent, s.intent, s.id))
        if (s.intent.committed) commits += group(s) -> Commit(s.readBytes, None)
        previous = Some(s)
      }
      slots.clear()
      commits.result()
    }.flatMap { commits =>
      new Rows(input, Kind.User, bounds).foreach { row => IO {
        val user = row.asInstanceOf[Record.User]
        if (owners.contains(user.id)) owners.update(user.id, stageBytes(user))
      }}.map(_ => new Plan(archive, input, bounds, stageBytes, windows, commits, owners.iterator.filter(_._2 != 0L).toMap))
    }
  }
}
