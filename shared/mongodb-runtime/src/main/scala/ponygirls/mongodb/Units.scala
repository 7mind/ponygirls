package ponygirls.mongodb

import com.mongodb.MongoCommandException
import com.mongodb.client.{ClientSession, MongoCollection, MongoCursor, MongoDatabase}
import com.mongodb.client.model.{Filters, FindOneAndDeleteOptions, FindOneAndReplaceOptions, FindOneAndUpdateOptions, ReplaceOptions, ReturnDocument, UpdateOptions}
import java.time.Instant
import java.util.concurrent.TimeUnit
import org.bson.{BsonDocument, BsonInt64, BsonString, BsonValue, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import org.bson.conversions.Bson
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** A read of a collection inside a unit: which documents, in which order, which fields, how many, and how long the
  * server may take (`within`: None for the store's bound of a statement). Built from a filter by the methods below. */
final case class Query(filter: Bson, sort: Option[Bson], projection: Option[Bson], skip: Int, limit: Option[Int], within: Option[FiniteDuration], hint: Option[Bson]) {
  def sorted(order: Bson): Query = copy(sort = Some(order))
  def projected(fields: Bson): Query = copy(projection = Some(fields))
  def skipping(count: Int): Query = copy(skip = count)
  def limited(count: Int): Query = copy(limit = Some(count))
  def within(bound: FiniteDuration): Query = copy(within = Some(bound))
  /** The index the server is to read by, as its key document. */
  def hinted(index: Bson): Query = copy(hint = Some(index))
}
object Query {
  def apply(filter: Bson): Query = Query(filter, None, None, 0, None, None, None)
  /** Every document of a collection. */
  val all: Query = Query(new BsonDocument())
  /** The document of this id. */
  def id(id: String): Query = Query(Filters.eq("_id", id))
}

/** A collection as a unit that only reads sees it: every call reads the unit's one state, and none writes.
  *
  * A call that the server ends at its time bound fails the unit `unit-too-long`; so does a call of a unit that is
  * older than the store's bound of a unit, which is not sent. An unavailable snapshot fails `store-unavailable`.
  * A failed statement ends the unit, even if its caller catches the failure. */
sealed trait Reads {
  /** The collection's name. */
  def name: String
  /** The document of this id. */
  def get(id: String): Option[BsonDocument]
  /** The documents of `query`, all of them, in its order. */
  def all(query: Query): Vector[BsonDocument]
  /** The first document of `query`. */
  def first(query: Query): Option[BsonDocument]
  /** Gives `each` the documents of `query` one after another as the server sends them, for an answer that is not to
    * be held whole. */
  def foreach(query: Query)(each: BsonDocument => Unit): Unit
  /** How many documents `filter` selects, within `within` (None: the store's bound of a statement). */
  def count(filter: Bson, within: Option[FiniteDuration]): Long
  /** The documents an aggregation pipeline over the collection answers, within `within` (None: the store's bound).
    * The pipeline writes nothing (`$out` and `$merge` are no stages of a unit). */
  def aggregate(pipeline: Seq[Bson], within: Option[FiniteDuration]): Vector[BsonDocument]
}

/** A collection as a unit that may write sees it. Its reads see the unit's own writes. Every write is part of the
  * unit: it takes effect with the unit's commit or not at all.
  *
  * A unique key that a write would duplicate fails the unit (`store-fault`) as any refusal of the server does: a unit
  * reads whether a key is there before it writes it, and the writers' order makes that read hold. */
sealed trait Writes extends Reads {
  def insert(document: BsonDocument): Unit
  def insertAll(documents: Seq[BsonDocument]): Unit
  /** Puts `document` in the place of the document of its `_id`, or as a new one. */
  def put(document: BsonDocument): Unit
  /** Applies `update` to the first document `filter` selects; whether one was selected. */
  def update(filter: Bson, update: Bson): Boolean
  /** Applies `update` to every document `filter` selects; how many were selected. */
  def updateAll(filter: Bson, update: Bson): Long
  /** Applies `update` to the document `filter` selects, or to a new one made of the filter's equalities; never fails
    * for a document that is not there. */
  def upsert(filter: Bson, update: Bson): Unit
  /** Applies `update` to the first document `filter` selects and answers that document as it is afterwards. */
  def updated(filter: Bson, update: Bson): Option[BsonDocument]
  /** Deletes the document of this id; whether there was one. */
  def delete(id: String): Boolean
  /** Deletes every document `filter` selects; how many there were. */
  def deleteAll(filter: Bson): Long
}

/** One state of the store: everything a unit reads, in any collection and by any call, is of the state of one instant,
  * whatever commits meanwhile. A unit that only reads does not wait for open writes, of this process or another. */
sealed trait ReadUnit {
  /** The store's configured bound for a statement, before limiting it by the remaining unit time. */
  def statementLimit: FiniteDuration
  /** The collection `name` of the store's database. A collection that does not exist reads as an empty one. */
  def in(name: String): Reads
  /** The store's clock, the primary's, read by the unit's first call of this and the same for every later one: the one
    * clock by which a unit judges leases and holds. Whole milliseconds. */
  def now: Instant
  /** How many writing units the store had committed in the unit's state: two units that read the same number read
    * the same state. A unit's own writes do not change it. */
  def head: Long
}

/** A unit of work that may write: its reads are of one state ([[ReadUnit]]) with its own writes, and its writes take
  * effect together, when the unit's work has returned, or not at all. */
sealed trait WriteUnit extends ReadUnit {
  def in(name: String): Writes
  /** Whether the unit has sent a write so far. A unit that sent none commits nothing and moves no head. */
  def wrote: Boolean
  /** Runs a step in this transaction. Reads see its writes and a successful step keeps them. For a failure named
    * by `refusal`, first undo every write through this unit since entry, newest first, then return `refusal`'s
    * answer. Documents (including ids and fields) and unique keys are as at entry. Earlier and later writes stay.
    * An unnamed failure propagates out of this attempt. Its writes stay in the unit and join the journal of any
    * enclosing attempt, which may undo them. As usual, the unit can commit only if its work returns.
    * Supported writes are `insert`, `insertAll`, `put`, `update`, `updated`, `upsert` and `delete`. To change several
    * documents, name them and write each. While an attempt is open, `updateAll` and `deleteAll` fail the unit
    * `batch-write-not-supported-in-attempt` before sending anything; no handler can take this as a refusal.
    * Store, driver and runtime failures are never refusals. A failed undo precludes commit. Even undone writes set [[wrote]] and
    * move the head at commit. Both directions count against the unit's limits: declared room is used once across nested
    * steps; each document and its indexed values (including multikey entries) count even without a declaration,
    * and undo is charged for its writes as well. The journal holds at most
    * one prior BSON document or id per such change (each at most [[MongoStore.DocumentBytes]]). Beyond a bound
    * the unit fails `unit-too-large`, not a refusal. */
  def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A
  /** Counts what a store is about to write in this unit: so many documents (written, changed or deleted) and so many
    * index entries (of each such document its `_id`, one for each index of its collection and one for every element
    * of an indexed array). The counts of a unit add up, whoever of its stores declares them. A count that takes the
    * unit beyond the store's bound of a unit ([[MongoLimits.unitDocuments]], [[MongoLimits.unitIndexEntries]]) fails
    * the unit `unit-too-large`, here and not at the server, whose answer beyond that bound is not one
    * ([[MongoStore.UnitDocuments]]). A count that is refused is not counted: a caller that goes on with the unit has
    * what the unit had declared before. Outside [[attempt]] the runtime counts nothing itself. */
  def admit(documents: Long, indexEntries: Long): Unit
  private[mongodb] def measured[A](work: WriteUnit => MeasuredWrite[A]): MeasuredResult[A]
}

/** The unit a store runs: a transaction, or a read-only snapshot session. */
private[mongodb] final class OpenUnit(session: ClientSession, database: MongoDatabase, limits: MongoLimits, snapshot: Option[Snapshot]) extends WriteUnit {
  private val opened = System.nanoTime()
  private var clock: Option[Instant] = None
  private var count: Option[Long] = None
  private var written = false
  private var documents = 0L
  private var indexEntries = 0L
  private var meter = Option.empty[BsonMeter]
  private var measuredFence = false
  def wrote: Boolean = written

  private[mongodb] def measured[A](work: WriteUnit => MeasuredWrite[A]): MeasuredResult[A] = attempts.measured {
    val measuring = new BsonMeter
    meter = Some(measuring)
    def cost = WriteCost(documents, indexEntries, measuring.bytes)
    try attempts.attempt(work(this))(PartialFunction.empty) match {
      case MeasuredWrite.Observed(answer) =>
        require(!wrote, "a measured observation wrote data without a marker")
        MeasuredResult.Observed(answer)
      case MeasuredWrite.Record(collection, marker, answer) => attempts.attempt {
        require(collection != MongoStore.StoreCollection, "the runtime's own collection cannot hold a marker")
        val next = Math.incrementExact(head)
        fence()
        expire()
        val held = new View(collection)
        // Int64s keep the size and key cardinality identical to the final BSON; the insert still measures that BSON.
        val blank = MeasuredCommit(next, cost).attach(marker)
        require(blank.containsKey("_id"), "a marker names its id")
        // Touch the collection in this transaction before asking for its indexes outside it.
        require(held.first(Query(Filters.eq("_id", blank.get("_id")))).isEmpty, "a new marker must not already exist")
        val total = MeasuredCommit(next, WriteCost(Math.incrementExact(documents),
          Math.addExact(indexEntries, held.measuredEntries(None, blank)), Math.addExact(measuring.bytes, measuring.size(blank))))
        held.insert(total.attach(marker))
        require(cost == total.cost, "recording the charge changed the marker's native cost")
        MeasuredResult.Recorded(answer, total)
      }(PartialFunction.empty)
    } finally meter = None
  }
  private val attempts = new Attempts(charge)
  private val layouts = mutable.Map.empty[String, IndexEntries]
  def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A = attempts.attempt(step)(refusal)
  private[mongodb] def check(): Unit = { attempts.check(); snapshot.foreach(_.check()) }
  def admit(documents: Long, indexEntries: Long): Unit = attempts.declare(documents, indexEntries)
  private def charge(documents: Long, indexEntries: Long): Unit = {
    require(documents >= 0 && indexEntries >= 0, "what a unit writes is counted from 0")
    if (snapshot.isDefined) throw new IllegalStateException("a unit that only reads writes nothing")
    val counted = (Math.addExact(this.documents, documents), Math.addExact(this.indexEntries, indexEntries))
    if (counted._1 > limits.unitDocuments || counted._2 > limits.unitIndexEntries) throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(new IllegalStateException(
      s"a unit would write ${counted._1} documents and ${counted._2} index entries, and one unit of this store writes at most ${limits.unitDocuments} and ${limits.unitIndexEntries}")))
    this.documents = counted._1
    this.indexEntries = counted._2
  }
  def statementLimit: FiniteDuration = limits.statement
  private[mongodb] def aged: Boolean = System.nanoTime() - opened >= limits.unit.toNanos
  /** The time a statement sent now may take on the server: `asked`, or the store's bound of a statement, and no more
    * than the unit has left. A unit with nothing left sends nothing more. */
  private def bound(asked: Option[FiniteDuration]): Long = {
    val left = limits.unit.toNanos - (System.nanoTime() - opened)
    if (left < 1000000L) throw StorageFailure(StorageFailureClass.UnitTooLong, None)
    math.max(1L, math.min(asked.getOrElse(limits.statement).toMillis, left / 1000000L))
  }
  /** Fails the unit that is older than its bound, before its commit is sent. */
  private[mongodb] def expire(): Unit = { bound(None); () }
  private def raw(name: String): MongoCollection[BsonDocument] = database.getCollection(name, classOf[BsonDocument])

  /** The fence, the last write of a unit that wrote, sent by the store before the commit: the store's head moves on by
    * one. Of two units that read the same head at most one commits, whatever the two write: the server refuses a
    * change of the head's document by a transaction whose state is older than the document's last change, or while
    * another transaction's change of it is open. It is the last write so that a unit holds the head for the time of
    * its commit alone: a unit that dies earlier holds nothing that every other writer needs. */
  private[mongodb] def fence(): Unit = {
    if (measuredFence) return
    val measured = meter.map { measuring =>
      val held = new View(MongoStore.StoreCollection)
      val before = held.get(MongoStore.HeadId)
      writes()
      (measuring, held, before)
    }
    val head = raw(MongoStore.StoreCollection).findOneAndUpdate(session, Filters.eq("_id", MongoStore.HeadId), new BsonDocument("$inc", new BsonDocument("n", new BsonInt64(1L))),
      new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER).maxTime(bound(None), TimeUnit.MILLISECONDS))
    if (head == null) throw MongoFailure(MongoFailure.Kind.Layout)
    measured.foreach { (measuring, held, before) =>
      charge(1L, held.measuredEntries(before, head))
      measuring.record(head)
      measuredFence = true
    }
  }
  /** A write of the unit is about to be sent. */
  private def writes(): Unit = {
    if (snapshot.isDefined) throw new IllegalStateException("a unit that only reads writes nothing")
    bound(None)
    written = true
  }

  private def reading[A](within: Option[FiniteDuration])(run: (ClientSession, Long) => A)(discard: A => Unit): A = attempts.call {
    snapshot match {
      case Some(read) => read.statement(bound(within))(run)(discard)
      case None => run(session, bound(within))
    }
  }
  private def value[A](within: Option[FiniteDuration])(run: (ClientSession, Long) => A): A = reading(within)(run)(_ => ())
  private def hasNext(cursor: MongoCursor[BsonDocument]): Boolean = attempts.call {
    snapshot match {
      case Some(read) => read.call { expire(); cursor.hasNext }
      case None => cursor.hasNext
    }
  }

  def now: Instant = {
    snapshot.foreach(_.check())
    clock.getOrElse(attempts.call {
      val answer = value(None) { (read, millis) =>
        database.aggregate(read, List[Bson](Snapshot.literal, new BsonDocument("$project", new BsonDocument("now", new BsonString("$$NOW")))).asJava,
          classOf[BsonDocument]).maxTime(millis, TimeUnit.MILLISECONDS).first()
      }
      val read = Instant.ofEpochMilli(answer.getDateTime("now").getValue)
      clock = Some(read)
      read
    })
  }
  def head: Long = {
    snapshot.foreach(_.check())
    count.getOrElse(attempts.call {
      val read = new View(MongoStore.StoreCollection).get(MongoStore.HeadId).map(Stored(MongoStore.StoreCollection, _).long("n")).getOrElse(throw MongoFailure(MongoFailure.Kind.Layout))
      count = Some(read)
      read
    })
  }
  def in(name: String): Writes = attempts.call {
    snapshot.foreach(_.check())
    require(name != MongoStore.StoreCollection, "the store's own collection is no collection of an adapter")
    new View(name)
  }

  private final class View(val name: String) extends Writes {
    private val collection = raw(name)
    // listIndexes is not a transaction command. A collection touched in this snapshot is locked against DDL;
    // a collection just created by this transaction has no visible catalog entry yet and only the _id index.
    private def layout: IndexEntries = layouts.getOrElseUpdate(name, {
      val specs = try {
        val cursor = collection.listIndexes(classOf[BsonDocument]).maxTime(bound(None), TimeUnit.MILLISECONDS).iterator()
        try cursor.asScala.toVector finally cursor.close()
      } catch { case missing: MongoCommandException if missing.getErrorCode == OpenUnit.NamespaceNotFound => Vector.empty }
      new IndexEntries(specs, limits.unitIndexEntries)
    })
    private[OpenUnit] def measuredEntries(before: Option[BsonDocument], after: BsonDocument): Long = layout.cost(before, Some(after))
    private def found(query: Query, read: ClientSession, millis: Long) = {
      val answer = collection.find(read, query.filter).maxTime(millis, TimeUnit.MILLISECONDS)
      query.sort.foreach(answer.sort)
      query.projection.foreach(answer.projection)
      query.hint.foreach(answer.hint)
      if (query.skip > 0) answer.skip(query.skip)
      query.limit.foreach(answer.limit)
      answer
    }
    def get(id: String): Option[BsonDocument] = first(Query.id(id))
    def all(query: Query): Vector[BsonDocument] = { val rows = Vector.newBuilder[BsonDocument]; foreach(query)(rows += _); rows.result() }
    def first(query: Query): Option[BsonDocument] = value(query.within) { (read, millis) =>
      Option(found(query.limited(1), read, millis).first())
    }
    def foreach(query: Query)(each: BsonDocument => Unit): Unit = {
      val cursor = reading(query.within)((read, millis) => found(query, read, millis).iterator())(_.close())
      try while (hasNext(cursor)) each(attempts.call(cursor.next())) finally cursor.close()
    }
    def count(filter: Bson, within: Option[FiniteDuration]): Long = value(within) { (read, millis) =>
      collection.countDocuments(read, filter, new com.mongodb.client.model.CountOptions().maxTime(millis, TimeUnit.MILLISECONDS))
    }
    def aggregate(pipeline: Seq[Bson], within: Option[FiniteDuration]): Vector[BsonDocument] = attempts.call {
      val rows = Vector.newBuilder[BsonDocument]
      val cursor = reading(within)((read, millis) => collection.aggregate(read, pipeline.asJava).maxTime(millis, TimeUnit.MILLISECONDS).iterator())(_.close())
      try while (hasNext(cursor)) rows += cursor.next() finally cursor.close()
      rows.result()
    }
    /** Every document a unit writes names its `_id`: the driver would add one of its own to a document without. */
    private def identified(document: BsonDocument): BsonDocument = { require(document.containsKey("_id"), s"a document of $name is written with its _id"); document }
    /** Both the view and a document handed to insert may be reused by its caller. Check for an attempt at the
      * call, not when the view is obtained; take a private BSON copy of a caller-owned (possibly compound) id. */
    private def sent[A](ordinary: => A)(journaled: => A): A = attempts.call {
      writes()
      if (attempts.active) journaled else ordinary
    }
    private def key(doc: BsonDocument): Bson = Filters.eq("_id", doc.get("_id"))
    private def after(id: BsonValue): BsonDocument = first(Query(Filters.eq("_id", id))).getOrElse(throw new IllegalStateException("written document missing in its transaction"))
    private def added(document: BsonDocument): Unit = {
      meter.foreach(_.record(document))
      val query = new RawBsonDocument(Doc("_id" -> document.get("_id")), new BsonDocumentCodec())
      attempts.record(layout.cost(None, Some(document))) { writes(); require(collection.deleteOne(session, query).getDeletedCount == 1, "inserted document missing at undo") }
    }
    private def replace(before: BsonDocument): Unit = {
      writes(); require(collection.replaceOne(session, key(before), before).getMatchedCount == 1, "changed document missing at undo")
    }
    private def replaced(before: BsonDocument, next: => BsonDocument): Unit = {
      if (meter.isDefined) {
        val resulting = next
        meter.foreach(_.record(resulting))
        attempts.record(measuredEntries(Some(before), resulting)) { () }
        return
      }
      val cost = if (layout.hasSecondary) layout.cost(Some(before), Some(next)) else 1L
      attempts.record(cost)(replace(before))
    }
    private def removed(before: BsonDocument): Unit = attempts.record(layout.cost(Some(before), None)) { writes(); collection.insertOne(session, before); () }
    def insert(document: BsonDocument): Unit = sent { collection.insertOne(session, identified(document)); () } {
      meter.foreach(_.size(document))
      collection.insertOne(session, identified(document)); added(document)
    }
    def insertAll(documents: Seq[BsonDocument]): Unit = if (documents.nonEmpty) {
      // Do not materialize an unbounded batch of ids before enforcing the journal's bound.
      if (attempts.active) documents.foreach(insert)
      else { writes(); collection.insertMany(session, documents.map(identified).asJava); () }
    }
    def put(document: BsonDocument): Unit = sent {
      collection.replaceOne(session, key(identified(document)), document, new ReplaceOptions().upsert(true)); ()
    } {
      meter.foreach(_.size(document))
      val before = collection.findOneAndReplace(session, key(identified(document)), document, new FindOneAndReplaceOptions().upsert(true).maxTime(bound(None), TimeUnit.MILLISECONDS))
      if (before == null) added(document) else replaced(before, document)
    }
    private def changed(filter: Bson, update: Bson, options: FindOneAndUpdateOptions): Option[BsonDocument] = {
      val before = Option(collection.findOneAndUpdate(session, filter, update, options.maxTime(bound(None), TimeUnit.MILLISECONDS)))
      before.foreach(doc => replaced(doc, after(doc.get("_id"))))
      before
    }
    def update(filter: Bson, update: Bson): Boolean = sent(collection.updateOne(session, filter, update).getMatchedCount > 0) {
      changed(filter, update, new FindOneAndUpdateOptions()).isDefined
    }
    private def batchWrite(work: => Long): Long = attempts.call {
      if (attempts.active) throw RuntimeFailure("batch-write-not-supported-in-attempt")
      writes()
      work
    }
    def updateAll(filter: Bson, update: Bson): Long = batchWrite(collection.updateMany(session, filter, update).getMatchedCount)
    def upsert(filter: Bson, update: Bson): Unit = sent { collection.updateOne(session, filter, update, new UpdateOptions().upsert(true)); () } {
      // The driver's findOneAndUpdate returns only `value`; an upsert also needs the server-generated id when
      // there was no preimage. Both come from the *same* findAndModify, never from a second evaluation of filter.
      val changes = update.toBsonDocument(classOf[BsonDocument], database.getCodecRegistry)
      require(!changes.isEmpty && changes.getFirstKey.startsWith("$"), "an upsert specifies update operators")
      val answer = database.runCommand(session, Doc("findAndModify" -> Doc.text(name), "query" -> filter.toBsonDocument(classOf[BsonDocument], database.getCodecRegistry),
        "update" -> changes, "upsert" -> Doc.flag(true), "maxTimeMS" -> Doc.long(bound(None))), classOf[BsonDocument])
      if (answer.get("value").isNull) added(after(answer.getDocument("lastErrorObject").get("upserted")))
      else { val before = answer.getDocument("value"); replaced(before, after(before.get("_id"))) }
    }
    def updated(filter: Bson, update: Bson): Option[BsonDocument] = sent {
      Option(collection.findOneAndUpdate(session, filter, update, new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER).maxTime(bound(None), TimeUnit.MILLISECONDS)))
    } {
      changed(filter, update, new FindOneAndUpdateOptions()).map(before => first(Query(key(before))).get)
    }
    private def remove(filter: Bson, options: FindOneAndDeleteOptions): Option[BsonDocument] = {
      val before = Option(collection.findOneAndDelete(session, filter, options.maxTime(bound(None), TimeUnit.MILLISECONDS)))
      meter.foreach(m => before.foreach(m.record))
      before.foreach(removed)
      before
    }
    def delete(id: String): Boolean = sent(collection.deleteOne(session, Filters.eq("_id", id)).getDeletedCount > 0)(remove(Filters.eq("_id", id), new FindOneAndDeleteOptions()).isDefined)
    def deleteAll(filter: Bson): Long = batchWrite(collection.deleteMany(session, filter).getDeletedCount)
  }
}

private object OpenUnit {
  val NamespaceNotFound = 26
}
