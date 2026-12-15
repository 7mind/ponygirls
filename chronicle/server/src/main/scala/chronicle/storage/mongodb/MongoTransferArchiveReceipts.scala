package chronicle.storage.mongodb

import chronicle.{ResumableSha256, Wire}
import chronicle.api.{IngestReceipt, UploadOpen, UploadPhase}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}
import scala.collection.mutable
import scala.util.control.NonFatal

/** An unregistered majority-snapshot view. Only the kind whose order does not match the physical primary
  * key needs a plan: one address per *emitting source*, not one entry per receipt, and no product payload. */
private[mongodb] final class MongoTransferArchiveReceipts(val plan: MongoTransferArchiveReceipts.Plan) {
  import MongoTransferArchiveReceipts.*
  import MongoTransferArchiveReceiptsAdmission as Admission
  import MongoTransferArchiveNative.{Meter, Semantic, checked, guard, refuse}

  private def check(unit: ReadUnit, at: ExportWitness.Target): Unit = guard(unit, at, plan.snapshot)
  private def pointer(kind: Kind, after: Option[Cursor], at: ExportWitness.Target): Option[Key] = after.map { cursor =>
    cursor.check(kind, at.snapshot)
    cursor.position match {
      case CursorPosition.Keyset(key) => key
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    }
  }
  private def seek(after: Option[Key]): Int = {
    var low = 0
    var high = plan.sources.size
    after.foreach { previous =>
      while (low < high) {
        val middle = low + (high - low) / 2
        if (keyOrder.lteq(plan.sources(middle).lastKey, previous)) low = middle + 1 else high = middle
      }
    }
    low
  }
  private def source(unit: ReadUnit, owner: String, key: String, meter: Meter): StoredSource =
    keyedSource(unit, owner, key, meter).getOrElse(meter.fail(Refusal.MissingLink))

  private def upload(unit: ReadUnit, id: UUID, meter: Meter): (MongoUpload, Semantic, Option[Semantic]) = {
    val doc = point(unit, UploadRows.attempts, id.toString, meter)
    val raw = Stored(UploadRows.attempts.name, doc)
    // Bound decimal spellings and semantic decoding before interpreting the product fields.
    val (open, declaration) = Admission.decode(UploadOpen.codecJson, Wire.parse(raw.text("declaration")), meter)
    val result = raw.textOption("receipt").map(text => Admission.decode(IngestReceipt.codecJson, Wire.parse(text), meter))
    val a = try UploadRows.decode(doc, unit.now) catch {
      case _: java.time.DateTimeException => meter.fail(Refusal.InvalidRecord)
    }
    meter.require(a.id == id && a.declaration == open && a.receipt == result.map(_._1), Refusal.InvalidRecord)
    (a, declaration, result.map(_._2))
  }
  private def latest(unit: ReadUnit, owner: String, key: String, request: UUID, meter: Meter): Option[(UUID, UploadPhase)] =
    UploadRows.latestIdentity(unit, owner, key, request).map { raw =>
      meter.read(Admission.bsonSize(raw))
      val row = Stored(UploadRows.attempts.name, raw)
      val phase = UploadPhase.parse(row.text("phase")).getOrElse(meter.fail(Refusal.InvalidRecord))
      ContentRows.uuid(UploadRows.attempts, "_id", row.id) -> phase
    }
  private def receipt(unit: ReadUnit, owner: StoredSource, request: UUID, meter: Meter): (Record.IngestReceipt, Semantic) = {
    val stored = Receipts.receipt(point(unit, Receipts.collection, Receipts.key(owner.id, request), meter))
    val found = stored.receipt
    meter.require(found.requestId == request && found.sessionId == owner.id && found.revision <= owner.head, Refusal.MissingLink)
    val bound = Admission.binding(owner.owner, owner.key, stored)
    meter.require(UploadRows.hexDigest(bound.digest), Refusal.InvalidRecord)
    latest(unit, owner.owner, owner.key, request, meter) match {
      case Some((id, UploadPhase.Committed)) =>
        val (a, _, _) = upload(unit, id, meter)
        meter.require(stored.digest == MongoUploads.receiptDigest(bound.digest) && Admission.exactCommit(a, bound), Refusal.MissingLink)
      case _ => meter.require(stored.digest == bound.digest, Refusal.MissingLink)
    }
    val value = Admission.render(Wire.encode(IngestReceipt.codecJson, found), meter)
    (Record.IngestReceipt(owner.owner, owner.key, request, bound.digest, value.value), value)
  }
  private def terminal(unit: ReadUnit, id: UUID, meter: Meter): (Record.TerminalUpload, Semantic, Option[Semantic]) = {
    val (a, declaration, result) = upload(unit, id, meter)
    val phase = a.phase match {
      case UploadPhase.Open => meter.fail(Refusal.LiveWork)
      case UploadPhase.Committed => Terminal.Committed
      case UploadPhase.Aborted => Terminal.Aborted
      case UploadPhase.Failed => Terminal.Failed
      case UploadPhase.Expired => Terminal.Expired
    }
    val cut = a.retained.getOrElse(meter.fail(Refusal.InvalidRecord)) // ordinary terminals erase the source evidence
    a.receipt.foreach { r =>
      val named = source(unit, a.owner, a.key, meter)
      meter.require(named.id == r.sessionId && r.revision <= named.head, Refusal.MissingLink)
      val stored = Receipts.receipt(point(unit, Receipts.collection, Receipts.key(named.id, a.requestId), meter))
      meter.require(stored.digest == a.digest && stored.receipt == r &&
        latest(unit, a.owner, a.key, a.requestId, meter).contains(a.id -> UploadPhase.Committed), Refusal.MissingLink)
    }
    val b = UploadRows.baseMessages(a, cut)
    val e = UploadRows.endMessages(cut)
    val declared = a.declaration.base
    val base = UploadBase(declared.fold(0)(_.messageCount), declared.fold(0L)(_.rawBytes), UploadRows.baseRecords(a, cut), b.bytes, b.fragments)
    // A directory archive's manifest carries the frontier compact (the chaining words and the length); the stored state is whole.
    val state = UploadRows.terminalSha(a).state
    val end = Prefix(a.messageEnd, Math.toIntExact(a.recordEnd), a.rawEnd, e.bytes, e.fragments, (if (plan.compact) state.take(ResumableSha256().state.length) else state).toVector,
      Digest(a.chain.toVector), a.last)
    val digest = MongoUploads.bareUploadDigest(a.digest).getOrElse(meter.fail(Refusal.InvalidRecord))
    (Record.TerminalUpload(a.id, a.owner, a.key, a.requestId, a.attempt, a.source, cut.epoch, declared.nonEmpty, declaration.value, digest,
      base, end, a.parts, a.maxRecordIndex, phase, result.map(_.value), a.failure, a.expires, a.ended.getOrElse(meter.fail(Refusal.InvalidRecord))), declaration, result)
  }
  private def marker(unit: ReadUnit, id: UUID, ordinal: Int, meter: Meter): Record.UploadPart = {
    val (a, _, _) = upload(unit, id, meter)
    meter.require(a.phase != UploadPhase.Open, Refusal.LiveWork)
    val address = UploadRows.partKey(id, ordinal)
    val found = UploadRows.terminalPart(a, point(unit, UploadRows.parts, address, meter))
    meter.require(found.ordinal == ordinal, Refusal.MissingLink)
    val prior = UploadRows.parts.in(unit).first(Query(Filters.and(Keys.under(Keys.id(id)), Filters.lt("_id", address)))
      .sorted(descending).projected(ContentRows.keyAlone))
    prior.foreach { row =>
      meter.read(Admission.bsonSize(row))
      val previous = UploadRows.terminalPart(a, point(unit, UploadRows.parts, Stored(UploadRows.parts.name, row).id, meter))
      meter.require(previous.ordinal < ordinal && previous.end.precedes(found.end), Refusal.InvalidRecord)
    }
    Record.UploadPart(id, ordinal, found.digest, found.end.messages, found.end.raw, found.end.records)
  }

  private def candidates(unit: ReadUnit, kind: Kind, from: Option[Key], max: Int, work: ReadWork): Iterator[() => Record] = kind match {
    case Kind.IngestReceipt =>
      (seek(from) until plan.sources.size).iterator.flatMap { index =>
        val group = plan.sources(index)
        val after = from.flatMap { k => k.parts match {
          case Vector(Part.Text(owner), Part.Text(key), Part.Id(req)) if owner == group.owner && key == group.key => Some(Receipts.key(group.id, req))
          case _ => None
        }}
        val filter = Keys.under(Keys.id(group.id))
        val range = after.fold(filter)(key => Filters.and(filter, Filters.gt("_id", key)))
        work.spend(group.lastKey) { meter =>
          val ids = addresses(unit, Receipts.collection, range, max, meter)
          // Every group in the plan emitted a key that is strictly greater than the cursor.
          meter.require(ids.nonEmpty, Refusal.TargetChanged)
          ids.map { id =>
            val (_, request) = checked(meter, Refusal.InvalidRecord)(Receipts.address(id))
            () => work.spend(receiptKey(group.owner, group.key, request)) { meter =>
              val owner = source(unit, group.owner, group.key, meter)
              meter.require(owner.id == group.id, Refusal.MissingLink)
              receipt(unit, owner, request, meter)._1
            }
          }.iterator
        }
      }
    case Kind.TerminalUpload | Kind.UploadPart =>
      val collection = if (kind == Kind.TerminalUpload) UploadRows.attempts else UploadRows.parts
      val native = from.map(k => nativeCursor(k, kind))
      val ids = work.spend(from.getOrElse(Key(kind, Vector.empty)))(meter => addresses(unit, collection, later(native), max, meter))
      ids.iterator.map(id => () => byAddress(unit, kind, id, work))
    case _ => throw TransferFailure(Refusal.SourceLayout, Some(kind))
  }
  private def byAddress(unit: ReadUnit, kind: Kind, id: String, work: ReadWork): Record = kind match {
    case Kind.TerminalUpload =>
      val upload = parsed(kind)(ContentRows.uuid(UploadRows.attempts, "_id", id))
      work.spend(uploadKey(upload))(meter => terminal(unit, upload, meter)._1)
    case Kind.UploadPart =>
      val (upload, ordinal) = parsed(kind)(UploadRows.partAddress(id))
      work.spend(partKey(upload, ordinal))(meter => marker(unit, upload, ordinal, meter))
    case Kind.IngestReceipt =>
      val (idOfSource, request) = parsed(kind)(Receipts.address(id))
      val owner = work.spend(Key(kind, Vector.empty))(meter => sourceById(unit, idOfSource, meter))
      val k = receiptKey(owner.owner, owner.key, request)
      work.spend(k) { meter =>
        meter.require(source(unit, owner.owner, owner.key, meter).id == owner.id, Refusal.MissingLink)
        receipt(unit, owner, request, meter)._1
      }
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page =
    pageMeasured(unit, at, kind, after, bounds)._1
  def pageMeasured(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): (Page, Work) = {
    check(unit, at)
    val start = pointer(kind, after, at)
    val work = new ReadWork
    val rows = candidates(unit, kind, start, bounds.records + 1, work)
    val out = Vector.newBuilder[Record]
    var remaining = bounds.bytes
    var last = Option.empty[Key]
    var count = 0
    var tooWide = false
    while (!tooWide && count < bounds.records && (count == 0 || work.room) && rows.hasNext) {
      val row = rows.next()()
      val size = encode(row).size.toLong
      if (size > remaining) {
        if (count == 0) refuse(key(row), Refusal.Limit)
        tooWide = true
      } else {
        out += row
        last = Some(key(row))
        remaining -= size
        count += 1
      }
    }
    val next = if (tooWide || rows.hasNext) last.map(k => Cursor(kind, at.snapshot, CursorPosition.Keyset(k))) else None
    val answer = Page(out.result(), next)
    answer.check(kind, after, at.snapshot, bounds)
    answer -> work.counted
  }

  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
    check(unit, at)
    val parent = obligation.parent
    val meter = new Meter(parent, Admission.limits)
    checked(meter, Refusal.InvalidRecord) {
      meter.require(obligation.binding == at.reservation.binding && obligation.form == ValueForm.SemanticJson && offset >= 0L && offset % BlockBytes == 0L && offset < obligation.ref.length,
        Refusal.InvalidBytes)
      val content = (parent.kind, parent.parts, obligation.field) match {
        case (Kind.IngestReceipt, Vector(Part.Text(owner), Part.Text(key), Part.Id(id)), ValueField.Result) =>
          receipt(unit, source(unit, owner, key, meter), id, meter)._2
        case (Kind.TerminalUpload, Vector(Part.Id(id)), ValueField.Declaration) => terminal(unit, id, meter)._2
        case (Kind.TerminalUpload, Vector(Part.Id(id)), ValueField.Receipt) => terminal(unit, id, meter)._3.getOrElse(meter.fail(Refusal.MissingLink))
        case _ => meter.fail(Refusal.InvalidRecord)
      }
      meter.require(content.value == Value.Blocked(obligation.form, obligation.ref), Refusal.InvalidBytes)
      content.bytes.slice(offset.toInt, math.min(offset + BlockBytes, obligation.ref.length).toInt)
    }
  }

  /** Independent physical-order sweep. Receipt discovery does not depend on the plan or on a join
    * that could filter out an orphan. Terminal and marker collections are selected without phase filters. */
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    check(unit, at)
    val (first, key) = after.fold(0 -> Option.empty[String])(decodeAudit(_, plan.snapshot))
    val work = new ReadWork
    var index = first
    while (index < audit.size) {
      val (kind, collection) = audit(index)
      val afterKey = if (index == first) key else None
      val ids = work.spend(Key(kind, Vector.empty))(meter => addresses(unit, collection, later(afterKey), bounds.records, meter))
      var remaining = bounds.bytes
      var last = Option.empty[String]
      var truncated = false
      val rows = ids.iterator
      while (!truncated && (last.isEmpty || work.room) && rows.hasNext) {
        val id = rows.next()
        val found = byAddress(unit, kind, id, work)
        val size = encode(found).size.toLong
        if (size > remaining) {
          if (last.isEmpty) refuse(Manifest.key(found), Refusal.Limit)
          truncated = true
        } else { last = Some(id); remaining -= size }
      }
      if (last.nonEmpty) return last.map(encodeAudit(index, _, plan.snapshot))
      index += 1
    }
    None
  }
}

private[mongodb] object MongoTransferArchiveReceipts {
  import MongoTransferArchiveReceiptsAdmission as Admission
  import MongoTransferArchiveNative.{Meter, checked, guard, refuse}

  val kinds: Set[Kind] = Set(Kind.IngestReceipt, Kind.TerminalUpload, Kind.UploadPart)
  private val audit = Vector(Kind.IngestReceipt -> Receipts.collection, Kind.TerminalUpload -> UploadRows.attempts, Kind.UploadPart -> UploadRows.parts)
  private val descending = Doc("_id" -> Doc.int(-1))
  private val CensusBatch = Bounds.Production.records
  val PlanBytes: Long = Admission.PlanBytes
  private val NativeCursorChars = 74

  final case class Work(rows: Long = 0, bsonBytes: Long = 0, canonicalBytes: Long = 0, steps: Long = 0) {
    private[MongoTransferArchiveReceipts] def include(m: Meter): Work = Work(rows + m.rows, bsonBytes + m.nativeBytes,
      canonicalBytes + m.logicalBytes, steps + 1L)
  }
  private final class ReadWork {
    var counted = Work()
    def spend[A](focus: Key)(body: Meter => A): A = {
      val meter = new Meter(focus, Admission.limits)
      val result = checked(meter, Refusal.InvalidRecord)(body(meter))
      counted = counted.include(meter)
      result
    }
    // A next candidate is itself bounded, even when it turns out not to fit the frame budget.
    def room: Boolean = counted.bsonBytes < Admission.limits.unitBytes / 2L && counted.canonicalBytes < Admission.limits.unitBytes / 2L &&
      counted.rows < Admission.limits.unitRows / 2
  }
  final case class ReceiptSource(owner: String, key: String, id: UUID, last: UUID) {
    def lastKey: Key = receiptKey(owner, key, last)
  }
  final case class Plan private[MongoTransferArchiveReceipts] (snapshot: Digest, sources: Vector[ReceiptSource], chargedBytes: Long, census: Work, compact: Boolean)
  /** `compact`: the target is a directory archive, whose terminal frontiers the readback returns as its manifest carries them. */
  final class Census(at: ExportWitness.Target, capacity: Long, compact: Boolean) {
    def this(at: ExportWitness.Target, capacity: Long) = this(at, capacity, false)
    def this(at: ExportWitness.Target) = this(at, PlanBytes, false)
    require(capacity > 0L && capacity <= PlanBytes)
    private val slots = mutable.ArrayBuffer.empty[ReceiptSource]
    private var bytes = 0L
    private var previous = Option.empty[String]
    private var ended = false
    private var census = Work()

    def step(unit: ReadUnit, observed: ExportWitness.Target): Boolean = {
      guard(unit, observed, at.snapshot)
      if (!ended) {
        val work = new ReadWork
        val rows = work.spend(Key(Kind.IngestReceipt, Vector.empty)) { meter =>
          addresses(unit, Receipts.collection, later(previous), CensusBatch, meter)
        }
        val staged = mutable.ArrayBuffer.from(slots.lastOption)
        var charge = bytes
        rows.foreach { id =>
          val (source, request) = parsed(Kind.IngestReceipt)(Receipts.address(id))
          if (staged.lastOption.exists(_.id == source)) staged(staged.size - 1) = staged.last.copy(last = request)
          else work.spend(Key(Kind.IngestReceipt, Vector.empty)) { meter =>
            val found = sourceById(unit, source, meter)
            val k = receiptKey(found.owner, found.key, request)
            charge = Admission.chargeSource(k, found.owner, found.key, charge, capacity)
            meter.require(keyedSource(unit, found.owner, found.key, meter).exists(_.id == source), Refusal.MissingLink)
            staged += ReceiptSource(found.owner, found.key, source, request)
          }
        }
        if (slots.nonEmpty) slots.remove(slots.size - 1)
        slots ++= staged
        bytes = charge
        previous = rows.lastOption.orElse(previous)
        ended = rows.size < CensusBatch
        census = Work(census.rows + work.counted.rows, census.bsonBytes + work.counted.bsonBytes,
          census.canonicalBytes + work.counted.canonicalBytes, census.steps + work.counted.steps)
      }
      !ended
    }
    def finish(): Plan = {
      if (!ended) throw TransferFailure(Refusal.NotReady, Some(Kind.IngestReceipt))
      Plan(at.snapshot, slots.toVector.sortBy(_.lastKey)(using keyOrder), bytes, census, compact)
    }
  }

  private def receiptKey(owner: String, key: String, id: UUID): Key = Key(Kind.IngestReceipt, Vector(Part.Text(owner), Part.Text(key), Part.Id(id)))
  private def uploadKey(id: UUID): Key = Key(Kind.TerminalUpload, Vector(Part.Id(id)))
  private def partKey(id: UUID, ordinal: Int): Key = Key(Kind.UploadPart, Vector(Part.Id(id), Part.Num(ordinal)))
  private def nativeCursor(key: Key, kind: Kind): String = (kind, key.parts) match {
    case (Kind.TerminalUpload, Vector(Part.Id(id))) => id.toString
    case (Kind.UploadPart, Vector(Part.Id(id), Part.Num(ordinal))) if ordinal >= 0 && ordinal.isValidInt => UploadRows.partKey(id, ordinal.toInt)
    case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
  }
  private def encodeAudit(index: Int, key: String, at: Digest): Bytes = (at.bytes :+ index.toByte) ++ utf8(key)
  private def decodeAudit(bytes: Bytes, at: Digest): (Int, Option[String]) = {
    def invalid: Nothing = throw TransferFailure(Refusal.InvalidCursor)
    val size = at.bytes.size
    if (bytes.size <= size + 1 || bytes.size > size + 1 + NativeCursorChars || bytes.take(size) != at.bytes) invalid
    val index = bytes(size).toInt
    if (index < 0 || index >= audit.size) invalid
    val key = new String(bytes.drop(size + 1).toArray, UTF_8)
    val kind = audit(index)._1
    try kind match {
      case Kind.IngestReceipt => Receipts.address(key)
      case Kind.TerminalUpload => ContentRows.uuid(UploadRows.attempts, "_id", key)
      case Kind.UploadPart => UploadRows.partAddress(key)
      case _ => invalid
    } catch { case NonFatal(_) => invalid }
    index -> Some(key)
  }
  private def parsed[A](kind: Kind)(parse: => A): A = checked(new Meter(Key(kind, Vector.empty), Admission.limits), Refusal.InvalidRecord)(parse)
  private def later(from: Option[String]): Bson = from.fold(Query.all.filter)(key => Filters.gt("_id", key))
  private def addresses(unit: ReadUnit, collection: Collection, range: Bson, limit: Int, meter: Meter): Vector[String] =
    collection.in(unit).all(Query(range).sorted(ContentRows.ascending).projected(ContentRows.keyAlone).limited(limit)).map { row =>
      meter.read(Admission.bsonSize(row))
      Stored(collection.name, row).id
    }
  private def point(unit: ReadUnit, collection: Collection, id: String, meter: Meter): BsonDocument = {
    val in = collection.in(unit)
    val size = in.aggregate(Seq(Doc("$match" -> Doc("_id" -> Doc.text(id))),
      Doc("$project" -> Doc("_id" -> Doc.int(0), "bytes" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None)
    meter.require(size.size == 1, Refusal.MissingLink)
    meter.read(Admission.bsonSize(size.head))
    val bytes = Stored(collection.name, size.head).int("bytes").toLong
    meter.require(bytes <= Admission.limits.valueBytes, Refusal.Limit)
    meter.read(bytes)
    val row = in.get(id).getOrElse(meter.fail(Refusal.MissingLink))
    meter.require(Admission.bsonSize(row) == bytes, Refusal.TargetChanged)
    row
  }
  /** Address probes do not acquire a producer’s envelope or revision. */
  private def keyedSource(unit: ReadUnit, owner: String, key: String, meter: Meter): Option[StoredSource] =
    Sources.collection.in(unit).first(Query(Filters.and(Filters.eq("owner", owner), Filters.eq("key", key))).hinted(Sources.Keyed.keys)
      .projected(ContentRows.only("owner", "key", "head", "tombstone"))).map(source(_, meter))
  private def sourceById(unit: ReadUnit, id: UUID, meter: Meter): StoredSource = {
    val row = Sources.collection.in(unit).first(Query.id(id.toString).projected(ContentRows.only("owner", "key", "head", "tombstone")))
      .getOrElse(meter.fail(Refusal.MissingLink))
    val found = source(row, meter)
    meter.require(found.id == id, Refusal.MissingLink)
    found
  }
  private def source(row: BsonDocument, meter: Meter): StoredSource = {
    meter.read(Admission.bsonSize(row))
    val native = Stored(Sources.collection.name, row)
    val found = StoredSource(ContentRows.uuid(Sources.collection, "_id", native.id), native.text("owner"), native.text("key"),
      native.int("head"), native.flag("tombstone"), "", None, None)
    meter.require(found.head > 0 && found.owner.nonEmpty && UploadRows.hexDigest(found.key), Refusal.InvalidRecord)
    found
  }
}
