package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.{Aggregates, Filters}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import scala.util.Try

/** Product-only view. The caller opens the short majority read and checks the full reservation and native token;
  * this code also checks the runtime generation before any probe, even on EOF. No native handle, order or payload
  * survives a call. */
private[mongodb] object MongoTransferWorkQueue {
  import MongoTransferWorkQueueCodec.*

  private val Id = "_id"
  private val Ascending = Doc(Id -> Doc.int(1))
  private val Descending = Doc(Id -> Doc.int(-1))
  private val OnlyId = Doc(Id -> Doc.int(1))
  private val Size = "nativeBytes"
  private val KeyBytes = "keyBytes"
  private val Locator = "locator"
  private[mongodb] val InspectedJobs = 512
  private[mongodb] val CollectorRows = 2048
  private[mongodb] val CollectorOrderBytes = 4L * 1024 * 1024
  private val PageNativeBytes = 8L * 1024 * 1024
  private val PageDecodeBytes = 24L * 1024 * 1024

  private case class LocatorKey(native: String, keyBytes: Int)
  private case class Probe(native: String, bytes: Int)
  private case class CollectorKey(owner: String, collector: String, locator: LocatorKey) {
    val tuple: (String, String) = owner -> collector
    val key: Key = Key(Kind.Collector, Vector(Part.Text(owner), Part.Text(collector)))
  }
  private val CollectorOrdering = Ordering.Tuple2(using Keys.textOrder, Keys.textOrder)

  private def checkAt(unit: ReadUnit, at: ExportWitness.Target): Unit =
    if (at.reservation.target != at.head.target || at.head.target.backend != Backend.MongoDB || unit.head != at.head.generation)
      throw TransferFailure(Refusal.TargetChanged)

  private def cursor(kind: Kind, at: ExportWitness.Target, after: Option[Cursor]): Option[Key] = after.map { c =>
    try c.check(kind, at.snapshot) catch { case _: TransferFailure => throw TransferFailure(Refusal.InvalidCursor, Some(kind)) }
    c.position.asInstanceOf[CursorPosition.Keyset].last
  }

  private def checked[A](k: Key)(work: => A): A = try work catch {
    case f: MongoFailure if f.kind == MongoFailure.Kind.StoredRow => refuse(Refusal.InvalidRecord, k)
  }

  // Do not fetch a large, malformed locator, or a full value merely to find its charge. Match, sort and limit come
  // BEFORE projection; the window is over physical keys, not only over jobs passing the purge/link predicates.
  private val IdSize = Doc("$bsonSize" -> Doc(Id -> Doc.text("$_id")))
  private val KeyFields = Doc(Id -> Doc.int(0), KeyBytes -> IdSize,
    Locator -> Doc("$cond" -> Doc.array(Vector(Doc("$lte" -> Doc.array(Vector(IdSize, Doc.int(LocatorBytes)))),
      Doc.text("$_id"), org.bson.BsonNull.VALUE))))
  private val SizeMeasure = Doc("$bsonSize" -> Doc.text("$$ROOT"))
  private val ProbeProjection = Aggregates.project(KeyFields.clone().append(Size, SizeMeasure))
  private val KeyProjection = Aggregates.project(KeyFields)

  private def seek(after: Option[String], limit: Int, project: Bson): Vector[Bson] =
    after.toVector.map(id => Aggregates.`match`(Filters.gt(Id, id))) ++
      Vector(Aggregates.sort(Ascending), Aggregates.limit(limit), project)

  private[mongodb] def jobSeek(after: Option[String]): Vector[Bson] = seek(after, InspectedJobs + 1, ProbeProjection)

  private val KeySizeProjection = Aggregates.project(Doc(Id -> Doc.int(0), KeyBytes -> IdSize))
  private[mongodb] def collectorCensus(sizesOnly: Boolean): Vector[Bson] =
    Vector(Aggregates.sort(Ascending), Aggregates.limit(CollectorRows + 1), if (sizesOnly) KeySizeProjection else KeyProjection)

  private def excessCollector(index: Int): Vector[Bson] =
    Vector(Aggregates.sort(Ascending), Aggregates.skip(index), Aggregates.limit(1), KeyProjection)

  private def rawLocator(kind: Kind, doc: BsonDocument): LocatorKey = {
    val keyBytes = doc.getInt32(KeyBytes).getValue
    if (keyBytes > LocatorBytes) throw TransferFailure(Refusal.Limit, Some(kind))
    val id = Option(doc.get(Locator)).collect { case s: org.bson.BsonString => s.getValue }
      .getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(kind)))
    LocatorKey(id, keyBytes)
  }

  private def jobId(id: String): UUID = Try(UUID.fromString(id)).toOption.filter(_.toString == id)
    .getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(Kind.Job)))

  /** A string seek is type bracketed. Non-string types that sort before or after strings must also be seen.
    * The server compares symbols in the string bracket; those are rejected when materializing its locator. */
  private def jobEdges(unit: ReadUnit): Unit = Vector(Ascending, Descending).foreach { order =>
    JobDocs.collection.in(unit).aggregate(Vector(Aggregates.sort(order), Aggregates.limit(1), KeyProjection), None)
      .foreach(row => jobId(rawLocator(Kind.Job, row).native))
  }

  private def jobProbes(unit: ReadUnit, after: Option[String]): Vector[Probe] =
    JobDocs.collection.in(unit).aggregate(jobSeek(after), None).map(row => Probe(rawLocator(Kind.Job, row).native, row.getInt32(Size).getValue))

  /** Estimates retained order allocation separately from the transient payloads. Charge native locator bytes,
    * decoded owner/id strings, typed keys, vector slots and sort scratch; no reports in the order. Rebuild under
    * the same checked head after reopening. */
  final case class CollectorOrderCost(records: Int = 0, bytes: Long = 0L) {
    /** Import preflight walks the frozen kind once, before reservation, under the same retained-order ceiling. */
    def add(row: Record.Collector): CollectorOrderCost = add(key(row), utf8(collectorLocator(row)).size + LocatorBsonOverhead)
    private def add(k: Key, locatorBsonBytes: Int): CollectorOrderCost = {
      val next = sized(locatorBsonBytes)
      if (!next.fits) refuse(Refusal.Limit, k)
      next
    }
    private[MongoTransferWorkQueue] def sized(locatorBsonBytes: Int): CollectorOrderCost =
      CollectorOrderCost(records + 1, bytes + 256L + 8L * locatorBsonBytes)
    private[MongoTransferWorkQueue] def fits: Boolean = records <= CollectorRows && bytes <= CollectorOrderBytes
  }

  private def collectorKey(raw: BsonDocument): CollectorKey = {
    val p = rawLocator(Kind.Collector, raw)
    val (owner, collector) = try Collectors.named(p.native) catch {
      case f: MongoFailure if f.kind == MongoFailure.Kind.StoredRow => throw TransferFailure(Refusal.InvalidRecord, Some(Kind.Collector))
    }
    CollectorKey(owner, collector, p)
  }

  /** Aggregate retains its whole answer. Survey fixed-width sizes first, at most 2,049 BSON documents of 19
    * bytes each, with no locators or reports. Only a charged order earns the locator scan in the same snapshot.
    * On refusal, an indexed skip within that same cap names just the offending locator. */
  private def chargeCollectorCensus(unit: ReadUnit): Unit = {
    val reads = Collectors.collection.in(unit)
    var charged = CollectorOrderCost()
    reads.aggregate(collectorCensus(sizesOnly = true), None).iterator.zipWithIndex.foreach { (raw, index) =>
      val bytes = raw.getInt32(KeyBytes).getValue
      if (bytes > LocatorBytes) throw TransferFailure(Refusal.Limit, Some(Kind.Collector))
      val next = charged.sized(bytes)
      if (!next.fits) {
        val row = reads.aggregate(excessCollector(index), None).headOption.getOrElse(throw TransferFailure(Refusal.TargetChanged))
        refuse(Refusal.Limit, collectorKey(row).key)
      }
      charged = next
    }
  }

  private def collectorOrder(unit: ReadUnit): Vector[CollectorKey] = {
    chargeCollectorCensus(unit)
    val order = Collectors.collection.in(unit).aggregate(collectorCensus(sizesOnly = false), None)
      .map(collectorKey).sortBy(_.tuple)(using CollectorOrdering)
    order.iterator.sliding(2).withPartial(false).foreach { pair =>
      if (pair(0).key == pair(1).key) refuse(Refusal.Duplicate, pair(1).key)
    }
    order
  }

  private[mongodb] def sizeAt(native: String): Vector[Bson] = Vector(Aggregates.`match`(Filters.eq(Id, native)),
    Aggregates.limit(1), Aggregates.project(Doc(Id -> Doc.int(0), Size -> SizeMeasure)))

  private def collectorSize(unit: ReadUnit, loc: LocatorKey, k: Key): Probe = {
    val bsonBytes = Collectors.collection.in(unit).aggregate(sizeAt(loc.native), None).headOption
      .getOrElse(refuse(Refusal.TargetChanged, k)).getInt32(Size).getValue
    Probe(loc.native, bsonBytes)
  }

  private def point(unit: ReadUnit, rows: Collection, probe: Probe, k: Key, max: Int): BsonDocument = {
    if (probe.bytes > max) refuse(Refusal.Limit, k)
    rows.in(unit).first(Query.id(probe.native).hinted(Ascending)).getOrElse(refuse(Refusal.TargetChanged, k))
  }

  private def ownsSource(unit: ReadUnit, held: StoredJob, k: Key): Boolean = {
    // Bind to the immutable owner of the source. Bound just the fields this link consumes, not the full envelope.
    val keys = Doc("owner" -> Doc.int(1), "tombstone" -> Doc.int(1))
    val fits = Doc("$lte" -> Doc.array(Vector(Doc("$bsonSize" -> Doc.text("$$ROOT")), Doc.int(LocatorBytes + 128))))
    val link = Doc("$cond" -> Doc.array(Vector(fits, Doc.text("$$ROOT"), org.bson.BsonNull.VALUE)))
    val source = Sources.collection.in(unit).aggregate(Vector(Aggregates.`match`(Filters.eq(Id, held.source.toString)),
      Aggregates.project(keys), Aggregates.project(Doc(Id -> Doc.int(0), "link" -> link))), None).headOption
      .getOrElse(refuse(Refusal.MissingLink, k))
    if (!source.get("link").isDocument) refuse(Refusal.Limit, k)
    val linked = Stored(Sources.collection.name, source.getDocument("link"))
    if (linked.text("owner") != held.owner) refuse(Refusal.MissingLink, k)
    val marker = PurgedSources.queue.in(unit).first(Query.id(held.source.toString).projected(OnlyId).hinted(Ascending)).nonEmpty
    if (linked.flag("tombstone") != marker) refuse(Refusal.MissingLink, k)
    if (!marker && (held.revision <= 0 || Revisions.collection.in(unit).first(
      Query.id(Revisions.key(held.source, held.revision)).projected(OnlyId).hinted(Ascending)).isEmpty)) refuse(Refusal.MissingLink, k)
    !marker
  }

  private final class Output(kind: Kind, at: ExportWitness.Target, after: Option[Cursor], bounds: Bounds) {
    private var bytes = 0L
    private var native = 0L
    private var decode = 0L
    private var rows = Vector.empty[Record]
    def full: Boolean = rows.size == bounds.records
    def room(p: Probe, k: Key, max: Int): Boolean = {
      if (p.bytes > max) refuse(Refusal.Limit, k)
      val charge = decodeCharge(kind, p.bytes)
      if (native + p.bytes <= PageNativeBytes && decode + charge <= PageDecodeBytes) {
        native += p.bytes
        decode += charge
        true
      }
      else if (rows.nonEmpty) false
      else refuse(Refusal.Limit, k)
    }
    def add(row: Record): Boolean = {
      val size = encode(row).size.toLong
      if (bytes + size <= bounds.bytes) { bytes += size; rows :+= row; true }
      else if (rows.nonEmpty) false
      else refuse(Refusal.Limit, key(row))
    }
    def result(more: Boolean, obstruction: Option[Key] = None): Page = {
      if (more && rows.isEmpty) obstruction.fold[Nothing](throw TransferFailure(Refusal.Limit, Some(kind)))(refuse(Refusal.Limit, _))
      val out = Page(rows, Option.when(more)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(rows.last)))))
      out.check(kind, after, at.snapshot, bounds)
      out
    }
  }

  private def jobs(unit: ReadUnit, at: ExportWitness.Target, after: Option[Cursor], start: Option[Key], bounds: Bounds): Page = {
    jobEdges(unit)
    val probes = jobProbes(unit, start.map(_.parts.head.asInstanceOf[Part.Id].value.toString))
    val out = new Output(Kind.Job, at, after, bounds)
    val window = probes.take(InspectedJobs).iterator
    while (window.hasNext) {
      val probe = window.next()
      val id = jobId(probe.native)
      val k = Key(Kind.Job, Vector(Part.Id(id)))
      if (out.full || !out.room(probe, k, JobBytes)) return out.result(true, Some(k))
      val live = checked(k) {
        val held = JobDocs.job(point(unit, JobDocs.collection, probe, k, JobBytes))
        Option.when(ownsSource(unit, held, k))(job(held))
      }
      if (live.exists(row => !out.add(row))) return out.result(true, Some(k))
    }
    val beyond = probes.lift(InspectedJobs).map(p => Key(Kind.Job, Vector(Part.Id(jobId(p.native)))))
    out.result(beyond.nonEmpty, beyond)
  }

  private def reports(unit: ReadUnit, at: ExportWitness.Target, after: Option[Cursor], start: Option[Key], bounds: Bounds): Page = {
    val out = new Output(Kind.Collector, at, after, bounds)
    val order = collectorOrder(unit)
    val offset = start.fold(0) { k =>
      val tuple = k.parts(0).asInstanceOf[Part.Text].value -> k.parts(1).asInstanceOf[Part.Text].value
      var low = 0
      var high = order.size
      while (low < high) {
        val middle = (low + high) >>> 1
        if (CollectorOrdering.lteq(order(middle).tuple, tuple)) low = middle + 1 else high = middle
      }
      low
    }
    val candidates = order.iterator.drop(offset)
    while (candidates.hasNext) {
      val found = candidates.next()
      val k = found.key
      if (out.full) return out.result(true, Some(k))
      val probe = collectorSize(unit, found.locator, k)
      if (!out.room(probe, k, ReportBytes)) return out.result(true, Some(k))
      if (Users.collection.in(unit).first(Query.id(found.owner).projected(OnlyId).hinted(Ascending)).isEmpty)
        refuse(Refusal.MissingLink, k)
      val row = checked(k)(collector(found.owner, found.collector, point(unit, Collectors.collection, probe, k, ReportBytes)))
      if (!out.add(row)) return out.result(true, Some(k))
    }
    out.result(false)
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    checkAt(unit, at)
    val start = cursor(kind, at, after)
    kind match {
      case Kind.Job => jobs(unit, at, after, start, bounds)
      case Kind.Collector => reports(unit, at, after, start, bounds)
      case Kind.ValueBlock if after.isEmpty =>
        // Preflight rejects all blocked reports; inline parents never advertise blocks for this family.
        val empty = Page(Vector.empty, None)
        empty.check(kind, after, at.snapshot, bounds)
        empty
      case Kind.ValueBlock => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
  }

  /** Reverse sweep over native locators, with neither a state predicate nor a purge join. It also checks the
    * collector census even if no collector page was emitted. Live rows from this census are emitted by `page`,
    * so extras/substitutions are compared by the control's canonical accumulator, not by equal counts here. */
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    checkAt(unit, at)
    val continued = after.map(raw => Manifest.decodeCursor(new String(raw.toArray, UTF_8)))
    val start = cursor(Kind.Job, at, continued).map(_.parts.head.asInstanceOf[Part.Id].value.toString)
    jobEdges(unit)
    val named = JobDocs.collection.in(unit).aggregate(seek(start, bounds.records + 1, KeyProjection), None)
      .map(row => jobId(rawLocator(Kind.Job, row).native))
    if (named.size > bounds.records) {
      val k = Key(Kind.Job, Vector(Part.Id(named(bounds.records - 1))))
      Some(utf8(encodeCursor(Cursor(Kind.Job, at.snapshot, CursorPosition.Keyset(k)))))
    } else {
      collectorOrder(unit)
      None
    }
  }
}
