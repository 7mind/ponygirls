package chronicle.storage.mongodb

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.{Aggregates, Filters}
import org.bson.{BsonDocument, BsonNull, BsonString}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Query, ReadUnit}
import scala.concurrent.duration.*

/** Physical selections are bounded before any value is returned to the JVM. Locator scans never project
  * payloads; a separate indexed size probe admits a point read or a complete range of value chunks. */
private[mongodb] object MongoTransferWorkAcceptedNative {
  import MongoTransferWorkAcceptedCodec.*

  val Id = "_id"
  val Ascending = StoredKeys.ascending
  private val Descending = Doc(Id -> Doc.int(-1))
  val OnlyId = Doc(Id -> Doc.int(1))
  private val Locator = "locator"
  private val LocatorBytes = "keyBytes"
  private val N = "nativeBytes"
  private val MaxLocator = 256
  private val IdSize = Doc("$bsonSize" -> Doc(Id -> Doc.text("$_id")))
  private val SizeMeasure = Doc("$bsonSize" -> Doc.text("$$ROOT"))
  private val KeysMeasure = Doc(Id -> Doc.int(0), LocatorBytes -> IdSize)
  private val KeyFields = KeysMeasure.clone().append(Locator,
    Doc("$cond" -> Doc.array(Vector(Doc("$lte" -> Doc.array(Vector(IdSize, Doc.int(MaxLocator)))), Doc.text("$_id"), BsonNull.VALUE))))
  private val SizeFields = Doc(Id -> Doc.int(0), N -> SizeMeasure)
  // One bounded extra row establishes exhaustion/overflow without using an unbounded total count.
  val Inspected = 512
  val Continuations = 12 * 1024
  val ContinuationRoom = 16L * 1024 * 1024
  val LeftoverRows = 512
  val LeftoverMembers = 25000
  val LeftoverBytes = 4L * 1024 * 1024
  val NativeRoom = 8L * 1024 * 1024
  val DecodeRoom = 288L * 1024 * 1024
  private val ValueMultiplier = 160L
  private val ScalarMultiplier = 16L
  private val DecodeOverhead = 4096L
  private val TimeRoom = 30.seconds

  final class Budget(nativeRoom: Long) {
    private val began = System.nanoTime()
    private var native = 0L
    private var decode = 0L
    def time(kind: Kind, k: Option[Key]): Unit =
      if (System.nanoTime() - began >= TimeRoom.toNanos) throw TransferFailure(Refusal.Limit, Some(kind), k.map(rangeOf))
    def time(k: Key): Unit = time(k.kind, Some(k))
    def charge(bytes: Long, k: Key, value: Boolean): Unit = {
      time(k)
      native += bytes
      decode += DecodeOverhead + bytes * (if (value) ValueMultiplier else ScalarMultiplier)
      demand(native <= nativeRoom && decode <= DecodeRoom, Refusal.Limit, k)
    }
    /** Native text bought rendering work only up to its original width. Expanded decimal digits and their
      * canonical byte vector, whole hash and frame must share the same cumulative materialization budget. */
    def expansion(additional: Long, k: Key): Unit = {
      time(k)
      decode += additional.max(0L) * ValueMultiplier
      demand(decode <= DecodeRoom, Refusal.Limit, k)
    }
  }
  def locator(doc: BsonDocument, kind: Kind): String = {
    if (doc.getInt32(LocatorBytes).getValue > MaxLocator) throw TransferFailure(Refusal.Limit, Some(kind))
    Option(doc.get(Locator)).collect { case s: BsonString => s.getValue }
      .getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(kind)))
  }
  def keyRange(after: Option[String]): Bson = after.fold[Bson](Filters.gte(Id, ""))(Filters.gt(Id, _))
  def keyQuery(filter: Bson, hint: Bson, limit: Int): Query = Query(filter).sorted(Ascending).hinted(hint).projected(KeyFields).limited(limit)
  def locators(unit: ReadUnit, collection: Collection, kind: Kind, query: Query): Vector[String] = collection.in(unit).all(query).map(locator(_, kind))

  /** A string seek cannot report keys outside its type bracket. Check the extremes of the raw unique index too. */
  def edges(unit: ReadUnit, collection: Collection, kind: Kind): Unit = Vector(Ascending, Descending).foreach { order =>
    collection.in(unit).first(Query.all.sorted(order).hinted(Ascending).projected(KeyFields)).foreach(locator(_, kind))
  }

  def censusSizeQuery(limit: Int): Query = Query.all.sorted(Ascending).hinted(Ascending).projected(KeysMeasure).limited(limit)
  def censusRowQuery(limit: Int): Query = Query.all.sorted(Ascending).hinted(Ascending).projected(KeyFields).limited(limit)
  def orderCost(bytes: Long): Long = 256L + 8L * bytes
  final case class ContinuationCost(rows: Int = 0, bytes: Long = 0L) {
    /** The native continuation's source-first key is three UUIDs, separated by the product delimiter. */
    def add(row: Record.Continuation, job: JobBinding): ContinuationCost = {
      demand(row.run.job == job.id, Refusal.MissingLink, key(row))
      add(row)
    }
    def add(row: Record.Continuation): ContinuationCost = {
      val native = 3 * row.run.job.toString.length + 2 * Keys.Separator.length + 15
      val next = ContinuationCost(rows + 1, bytes + orderCost(native))
      demand(next.fits, Refusal.Limit, key(row))
      next
    }
    def fits: Boolean = rows <= Continuations && bytes <= ContinuationRoom
    def sized(n: Long): ContinuationCost = ContinuationCost(rows + 1, bytes + orderCost(n))
  }
  def chargedContinuationLocators(unit: ReadUnit)(keyOf: String => Key): Vector[String] = {
    val in = ContinuedRuns.collection.in(unit)
    val count = Continuations + 1
    var cost = ContinuationCost()
    in.all(censusSizeQuery(count)).iterator.zipWithIndex.foreach { (raw, index) =>
      val n = raw.getInt32(LocatorBytes).getValue
      if (n > MaxLocator) throw TransferFailure(Refusal.Limit, Some(Kind.Continuation))
      cost = cost.sized(n)
      if (!cost.fits) {
        val blocked = in.first(censusRowQuery(1).skipping(index)).map(locator(_, Kind.Continuation))
          .getOrElse(throw TransferFailure(Refusal.TargetChanged))
        refuse(Refusal.Limit, keyOf(blocked))
      }
    }
    in.all(censusRowQuery(cost.rows + 1)).map(locator(_, Kind.Continuation))
  }

  def measure(filter: Bson, limit: Int): Vector[Bson] = Vector(Aggregates.`match`(filter), Aggregates.sort(Ascending),
    Aggregates.limit(limit), Aggregates.project(KeyFields.clone().append(N, SizeMeasure)))
  def pointSize(id: String): Vector[Bson] = Vector(Aggregates.`match`(Filters.eq(Id, id)), Aggregates.limit(1), Aggregates.project(SizeFields))
  def point(unit: ReadUnit, collection: Collection, id: String, k: Key, budget: Budget, max: Int = RowBytes): Option[BsonDocument] = {
    budget.time(k)
    val in = collection.in(unit)
    in.aggregate(pointSize(id), None).headOption.map { size =>
      val n = size.getInt32(N).getValue
      demand(n <= max, Refusal.Limit, k)
      budget.charge(n, k, value = false)
      in.first(Query.id(id).hinted(Ascending)).getOrElse(refuse(Refusal.TargetChanged, k))
    }
  }
  def sourceBinding(unit: ReadUnit, id: String, k: Key, budget: Budget): BsonDocument = {
    val owner = "owner"
    val tombstone = "tombstone"
    val binding = "binding"
    val fields = Doc(owner -> Doc.int(1), tombstone -> Doc.int(1))
    val bounded = Doc("$cond" -> Doc.array(Vector(Doc("$lte" -> Doc.array(Vector(SizeMeasure, Doc.int(RowBytes)))),
      Doc.text("$$ROOT"), BsonNull.VALUE)))
    budget.time(k)
    val selected = Sources.collection.in(unit).aggregate(Vector(Aggregates.`match`(Filters.eq(Id, id)),
      Aggregates.project(fields), Aggregates.project(Doc(Id -> Doc.int(0), N -> SizeMeasure, binding -> bounded))), None)
      .headOption.getOrElse(refuse(Refusal.MissingLink, k))
    val bytes = selected.getInt32(N).getValue
    demand(bytes <= RowBytes && selected.get(binding).isDocument, Refusal.Limit, k)
    budget.charge(bytes, k, value = false)
    selected.getDocument(binding)
  }
  private val PartialType = "partialType"
  private val ActiveType = "activeType"
  private val WindowTypes = Doc(Id -> Doc.int(0), PartialType -> Doc("$type" -> Doc.text("$partial")), ActiveType -> Doc("$type" -> Doc.text("$active")))
  private val TypeBytes = Doc(N -> SizeMeasure, PartialType -> Doc.int(1), ActiveType -> Doc.int(1))
  /** Skipping the other kind costs a point probe of two fixed-width type names, not a decoded window or
    * its job/value. Product closure checks the whole base relation independently, including these rows. */
  def windowEmits(unit: ReadUnit, native: String, k: Key, budget: Budget): Boolean = {
    budget.time(k)
    val found = Windows.collection.in(unit).aggregate(Vector(Aggregates.`match`(Filters.eq(Id, native)), Aggregates.limit(1),
      Aggregates.project(WindowTypes), Aggregates.project(TypeBytes)), None).headOption.getOrElse(refuse(Refusal.TargetChanged, k))
    budget.charge(found.getInt32(N).getValue, k, value = false)
    val p = found.getString(PartialType).getValue
    val m = found.getString(ActiveType).getValue
    demand((p == "object" || p == "null") && (m == "string" || m == "null" || m == "missing") &&
      (p == "object" || m != "missing"), Refusal.InvalidRecord, k)
    if (k.kind == Kind.Partial) p == "object" else m != "missing"
  }
  def exists(unit: ReadUnit, collection: Collection, id: String, k: Key, budget: Budget): Boolean = {
    budget.time(k)
    collection.in(unit).first(Query.id(id).hinted(Ascending).projected(OnlyId)).nonEmpty
  }

  /** MongoDB accounts its fixed-width size survey before the product codec reconstructs the text. The actual
    * range, not just the announced native chunk count, must end exactly at the last expected key. */
  def text(unit: ReadUnit, place: Values.Place, chunks: Int, k: Key, budget: Budget): String = {
    demand(chunks > 0, Refusal.InvalidBytes, k)
    demand(chunks <= ChunkCount, Refusal.Limit, k)
    budget.time(k)
    val rows = Values.collection.in(unit).aggregate(measure(place.all, chunks + 1), None)
    demand(rows.size == chunks, Refusal.InvalidBytes, k)
    var bson = 0L
    var utf8 = 0L
    rows.iterator.zipWithIndex.foreach { (row, n) =>
      val native = locator(row, k.kind)
      demand(native == place.key(n), Refusal.InvalidBytes, k)
      val size = row.getInt32(N).getValue
      val empty = new org.bson.RawBsonDocument(Values.document(place, n, ""), new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining()
      demand(size > empty, Refusal.InvalidBytes, k)
      bson += size
      // The exact overhead applies to a well-shaped value row. Extra native fields charge conservatively.
      utf8 += size - empty
    }
    demand(utf8 <= ValueBytes, Refusal.Limit, k)
    budget.charge(bson, k, value = true)
    checked(k.kind, Some(k))(Values.transferText(unit, place, chunks))
  }
}
