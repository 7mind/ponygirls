package ponygirls.mongodb

import com.mongodb.client.{ClientSession, MongoCollection, MongoDatabase}
import com.mongodb.client.model.{Filters, FindOneAndUpdateOptions, ReplaceOptions, ReturnDocument, UpdateOptions}
import java.time.Instant
import java.util.concurrent.TimeUnit
import org.bson.{BsonArray, BsonDocument, BsonInt64, BsonString}
import org.bson.conversions.Bson
import ponygirls.storage.{StorageFailure, StorageFailureClass}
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
  * older than the store's bound of a unit, which is not sent. After any failure of a call the unit is over: the
  * server has ended its transaction, and every later call of the unit fails. */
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
  * whatever commits meanwhile. A unit that only reads waits for no unit that writes, of this process or another. */
sealed trait ReadUnit {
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
  /** Counts what a store is about to write in this unit: so many documents (written, changed or deleted) and so many
    * index entries (of each such document its `_id`, one for each index of its collection and one for every element
    * of an indexed array). The counts of a unit add up, whoever of its stores declares them. A count that takes the
    * unit beyond the store's bound of a unit ([[MongoLimits.unitDocuments]], [[MongoLimits.unitIndexEntries]]) fails
    * the unit `unit-too-large`, here and not at the server, whose answer beyond that bound is not one
    * ([[MongoStore.UnitDocuments]]). A count that is refused is not counted: a caller that goes on with the unit has
    * what the unit had declared before. The runtime counts nothing itself: a write that no call declared is not
    * counted. */
  def admit(documents: Long, indexEntries: Long): Unit
}

/** The unit a store runs: a session with one transaction open. */
private[mongodb] final class OpenUnit(session: ClientSession, database: MongoDatabase, limits: MongoLimits, writing: Boolean) extends WriteUnit {
  private val opened = System.nanoTime()
  private var clock: Option[Instant] = None
  private var count: Option[Long] = None
  private var written = false
  private var documents = 0L
  private var indexEntries = 0L
  def wrote: Boolean = written
  def admit(documents: Long, indexEntries: Long): Unit = {
    require(documents >= 0 && indexEntries >= 0, "what a unit writes is counted from 0")
    if (!writing) throw new IllegalStateException("a unit that only reads writes nothing")
    val counted = (Math.addExact(this.documents, documents), Math.addExact(this.indexEntries, indexEntries))
    if (counted._1 > limits.unitDocuments || counted._2 > limits.unitIndexEntries) throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(new IllegalStateException(
      s"a unit would write ${counted._1} documents and ${counted._2} index entries, and one unit of this store writes at most ${limits.unitDocuments} and ${limits.unitIndexEntries}")))
    this.documents = counted._1
    this.indexEntries = counted._2
  }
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
    val head = raw(MongoStore.StoreCollection).findOneAndUpdate(session, Filters.eq("_id", MongoStore.HeadId), new BsonDocument("$inc", new BsonDocument("n", new BsonInt64(1L))),
      new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER).maxTime(bound(None), TimeUnit.MILLISECONDS))
    if (head == null) throw MongoFailure(MongoFailure.Kind.Layout)
  }
  /** A write of the unit is about to be sent. */
  private def writes(): Unit = {
    if (!writing) throw new IllegalStateException("a unit that only reads writes nothing")
    bound(None)
    written = true
  }

  def now: Instant = clock.getOrElse {
    val answer = database.aggregate(session, List[Bson](new BsonDocument("$documents", new BsonArray(java.util.List.of(new BsonDocument()))),
      new BsonDocument("$project", new BsonDocument("now", new BsonString("$$NOW")))).asJava, classOf[BsonDocument]).maxTime(bound(None), TimeUnit.MILLISECONDS).first()
    val read = Instant.ofEpochMilli(answer.getDateTime("now").getValue)
    clock = Some(read)
    read
  }
  def head: Long = count.getOrElse {
    val read = new View(MongoStore.StoreCollection).get(MongoStore.HeadId).map(Stored(MongoStore.StoreCollection, _).long("n")).getOrElse(throw MongoFailure(MongoFailure.Kind.Layout))
    count = Some(read)
    read
  }
  def in(name: String): Writes = {
    require(name != MongoStore.StoreCollection, "the store's own collection is no collection of an adapter")
    new View(name)
  }

  private final class View(val name: String) extends Writes {
    private val collection = raw(name)
    private def found(query: Query) = {
      val answer = collection.find(session, query.filter).maxTime(bound(query.within), TimeUnit.MILLISECONDS)
      query.sort.foreach(answer.sort)
      query.projection.foreach(answer.projection)
      query.hint.foreach(answer.hint)
      if (query.skip > 0) answer.skip(query.skip)
      query.limit.foreach(answer.limit)
      answer
    }
    def get(id: String): Option[BsonDocument] = first(Query.id(id))
    def all(query: Query): Vector[BsonDocument] = { val rows = Vector.newBuilder[BsonDocument]; foreach(query)(rows += _); rows.result() }
    def first(query: Query): Option[BsonDocument] = Option(found(query.limited(1)).first())
    def foreach(query: Query)(each: BsonDocument => Unit): Unit = {
      val cursor = found(query).iterator()
      try while (cursor.hasNext) each(cursor.next()) finally cursor.close()
    }
    def count(filter: Bson, within: Option[FiniteDuration]): Long =
      collection.countDocuments(session, filter, new com.mongodb.client.model.CountOptions().maxTime(bound(within), TimeUnit.MILLISECONDS))
    def aggregate(pipeline: Seq[Bson], within: Option[FiniteDuration]): Vector[BsonDocument] = {
      val rows = Vector.newBuilder[BsonDocument]
      val cursor = collection.aggregate(session, pipeline.asJava).maxTime(bound(within), TimeUnit.MILLISECONDS).iterator()
      try while (cursor.hasNext) rows += cursor.next() finally cursor.close()
      rows.result()
    }
    /** Every document a unit writes names its `_id`: the driver would add one of its own to a document without. */
    private def identified(document: BsonDocument): BsonDocument = { require(document.containsKey("_id"), s"a document of $name is written with its _id"); document }
    def insert(document: BsonDocument): Unit = { writes(); collection.insertOne(session, identified(document)); () }
    def insertAll(documents: Seq[BsonDocument]): Unit = if (documents.nonEmpty) { writes(); collection.insertMany(session, documents.map(identified).asJava); () }
    def put(document: BsonDocument): Unit = {
      writes()
      collection.replaceOne(session, Filters.eq("_id", identified(document).get("_id")), document, new ReplaceOptions().upsert(true))
      ()
    }
    def update(filter: Bson, update: Bson): Boolean = { writes(); collection.updateOne(session, filter, update).getMatchedCount > 0 }
    def updateAll(filter: Bson, update: Bson): Long = { writes(); collection.updateMany(session, filter, update).getMatchedCount }
    def upsert(filter: Bson, update: Bson): Unit = { writes(); collection.updateOne(session, filter, update, new UpdateOptions().upsert(true)); () }
    def updated(filter: Bson, update: Bson): Option[BsonDocument] = {
      writes()
      Option(collection.findOneAndUpdate(session, filter, update, new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER).maxTime(bound(None), TimeUnit.MILLISECONDS)))
    }
    def delete(id: String): Boolean = { writes(); collection.deleteOne(session, Filters.eq("_id", id)).getDeletedCount > 0 }
    def deleteAll(filter: Bson): Long = { writes(); collection.deleteMany(session, filter).getDeletedCount }
  }
}
