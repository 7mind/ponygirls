package ponygirls.mongodb

import com.mongodb.MongoCommandException
import com.mongodb.client.{ClientSession, MongoCollection, MongoDatabase}
import com.mongodb.client.model.{Filters, FindOneAndDeleteOptions, FindOneAndReplaceOptions, FindOneAndUpdateOptions, ReplaceOptions, ReturnDocument, UpdateOptions}
import java.time.Instant
import java.util.concurrent.TimeUnit
import org.bson.{BsonArray, BsonDocument, BsonInt64, BsonString, BsonValue, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import org.bson.conversions.Bson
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
  /** Runs a step in this transaction. Reads see its writes and a successful step keeps them. For a failure named
    * by `refusal`, first undo every write through this unit since entry, newest first, then return `refusal`'s
    * answer. Documents (including ids and fields) and unique keys are as at entry. Earlier and later writes stay.
    * Attempts nest; a failure not named by this or an enclosing attempt propagates and precludes commit. Store, driver and
    * runtime failures are never refusals. A failed undo precludes commit. Even undone writes set [[wrote]] and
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
  private val attempts = new Attempts(charge)
  private val layouts = mutable.Map.empty[String, IndexEntries]
  def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A = attempts.attempt(step)(refusal)
  private[mongodb] def check(): Unit = attempts.check()
  def admit(documents: Long, indexEntries: Long): Unit = attempts.declare(documents, indexEntries)
  private def charge(documents: Long, indexEntries: Long): Unit = {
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

  def now: Instant = clock.getOrElse(attempts.call {
    val answer = database.aggregate(session, List[Bson](new BsonDocument("$documents", new BsonArray(java.util.List.of(new BsonDocument()))),
      new BsonDocument("$project", new BsonDocument("now", new BsonString("$$NOW")))).asJava, classOf[BsonDocument]).maxTime(bound(None), TimeUnit.MILLISECONDS).first()
    val read = Instant.ofEpochMilli(answer.getDateTime("now").getValue)
    clock = Some(read)
    read
  })
  def head: Long = count.getOrElse(attempts.call {
    val read = new View(MongoStore.StoreCollection).get(MongoStore.HeadId).map(Stored(MongoStore.StoreCollection, _).long("n")).getOrElse(throw MongoFailure(MongoFailure.Kind.Layout))
    count = Some(read)
    read
  })
  def in(name: String): Writes = attempts.call {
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
    def first(query: Query): Option[BsonDocument] = attempts.call(Option(found(query.limited(1)).first()))
    def foreach(query: Query)(each: BsonDocument => Unit): Unit = {
      val cursor = attempts.call(found(query).iterator())
      try while (attempts.call(cursor.hasNext)) each(attempts.call(cursor.next())) finally cursor.close()
    }
    def count(filter: Bson, within: Option[FiniteDuration]): Long =
      attempts.call(collection.countDocuments(session, filter, new com.mongodb.client.model.CountOptions().maxTime(bound(within), TimeUnit.MILLISECONDS)))
    def aggregate(pipeline: Seq[Bson], within: Option[FiniteDuration]): Vector[BsonDocument] = attempts.call {
      val rows = Vector.newBuilder[BsonDocument]
      val cursor = collection.aggregate(session, pipeline.asJava).maxTime(bound(within), TimeUnit.MILLISECONDS).iterator()
      try while (cursor.hasNext) rows += cursor.next() finally cursor.close()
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
      val query = new RawBsonDocument(Doc("_id" -> document.get("_id")), new BsonDocumentCodec())
      attempts.record(layout.cost(None, Some(document))) { writes(); require(collection.deleteOne(session, query).getDeletedCount == 1, "inserted document missing at undo") }
    }
    private def replace(before: BsonDocument): Unit = {
      writes(); require(collection.replaceOne(session, key(before), before).getMatchedCount == 1, "changed document missing at undo")
    }
    private def replaced(before: BsonDocument, next: => BsonDocument): Unit = {
      val cost = if (layout.hasSecondary) layout.cost(Some(before), Some(next)) else 1L
      attempts.record(cost)(replace(before))
    }
    private def removed(before: BsonDocument): Unit = attempts.record(layout.cost(Some(before), None)) { writes(); collection.insertOne(session, before); () }
    def insert(document: BsonDocument): Unit = sent { collection.insertOne(session, identified(document)); () } {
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
    def updateAll(filter: Bson, update: Bson): Long = sent(collection.updateMany(session, filter, update).getMatchedCount) {
      val predicate = filter.toBsonDocument(classOf[BsonDocument], database.getCodecRegistry)
      val changes = update.toBsonDocument(classOf[BsonDocument], database.getCodecRegistry)
      val repeatable = repeatableFilter(predicate)
      if (!repeatable && positional(changes)) {
        // Both the target and its positional array binding must come from the same evaluation. Traverse the
        // repeatable conjuncts in query order, not an imposed _id order. An index-key change may revisit a row.
        val candidates = new BsonDocument()
        predicate.entrySet().asScala.foreach { e => if (repeatableFilter(new BsonDocument(e.getKey, e.getValue))) candidates.append(e.getKey, e.getValue) }
        val changedIds = mutable.HashSet.empty[AnyRef]
        var scanned = false
        foreach(Query(candidates)) { doc =>
          scanned = true
          val id = IndexEntries.key(doc.get("_id"))
          if (!changedIds(id) && changed(Filters.and(key(doc), predicate), changes, new FindOneAndUpdateOptions()).nonEmpty) changedIds += id
        }
        if (scanned) changedIds.size.toLong else collection.updateMany(session, predicate, changes).getMatchedCount
      } else {
        // Capture without prescribing the update's plan or its visitation order: an earlier row of the native
        // updateMany can free a unique key a later row takes. Charge each preimage before retaining it.
        val images = mutable.ArrayBuffer.empty[(BsonDocument, Long)]
        foreach(Query(predicate)) { before =>
          val cost = layout.cost(Some(before), None)
          attempts.observe(1, cost); images += ((before, cost))
        }
        writes()
        val matched = if (repeatable) collection.updateMany(session, predicate, changes).getMatchedCount
        else if (images.isEmpty) collection.updateMany(session, Filters.and(predicate, Filters.in("_id", java.util.List.of[BsonValue]())), changes).getMatchedCount
        else {
          // Freeze a volatile selection once, in the original matching cursor's order. No positional binding is
          // needed here, so the writes can address those exact ids without a second evaluation of the selector.
          images.iterator.map { (doc, _) => writes(); collection.updateOne(session, key(doc), changes).getMatchedCount }.sum
        }
        require(matched == images.size, "batch update and its preimages disagree in one snapshot")
        val clearFirst = repeatable && images.size > 1 && layout.hasUniqueSecondary
        var extraEntries = 0L
        if (images.nonEmpty && layout.hasSecondary) images.foreach { (before, oldCost) =>
          val next = after(before.get("_id"))
          val cost = layout.cost(Some(before), Some(next))
          attempts.observe(0, cost - oldCost)
          if (clearFirst) extraEntries += oldCost + layout.cost(None, Some(next)) - cost
        }
        if (images.nonEmpty) attempts.inverse {
          if (clearFirst) {
            // A find need not visit these rows in the plan order of updateMany. Release all their unique keys
            // before restoring any; charge the actual delete + insert rather than one replacement per row.
            charge(images.size.toLong, extraEntries)
            images.reverseIterator.foreach { (doc, _) => writes(); require(collection.deleteOne(session, key(doc)).getDeletedCount == 1, "batch document missing at undo") }
            images.iterator.foreach { (doc, _) => writes(); collection.insertOne(session, doc) }
          } else images.reverseIterator.foreach((doc, _) => replace(doc))
        }
        matched
      }
    }
    private def positional(changes: BsonDocument): Boolean = changes.values().asScala.exists { args =>
      args.isDocument && args.asDocument.keySet.asScala.exists(_.split("\\.", -1).contains("$"))
    }
    // A native bulk command is safe to journal by a separate read only for a selector whose answer cannot
    // change between statements in this snapshot. Unknown operators take the single-evaluation path too.
    private def repeatableFilter(value: BsonValue): Boolean = value match {
      case doc: BsonDocument => doc.entrySet().asScala.forall { field =>
        val k = field.getKey
        if (k == "$expr") repeatableExpression(field.getValue)
        else if (!k.startsWith("$") || OpenUnit.NestedMatchers(k)) repeatableFilter(field.getValue)
        else OpenUnit.LiteralMatchers(k)
      }
      case array: BsonArray => array.iterator().asScala.forall(repeatableFilter)
      case _ => true
    }
    private def repeatableExpression(value: BsonValue): Boolean = value match {
      case doc: BsonDocument => doc.entrySet().asScala.forall { field =>
        val k = field.getKey
        k == "$literal" || k == "$const" || ((!k.startsWith("$") || OpenUnit.RowExpressions(k)) && repeatableExpression(field.getValue))
      }
      case array: BsonArray => array.iterator().asScala.forall(repeatableExpression)
      case text: BsonString => !text.getValue.startsWith("$$") || Set("$$ROOT", "$$CURRENT")(text.getValue.takeWhile(_ != '.'))
      case _ => true
    }
    private def eachMatch(filter: Bson)(change: Bson => Option[BsonDocument]): Long = {
      var matched = 0L
      var before = change(filter)
      while (before.nonEmpty) {
        matched += 1
        val afterId = Doc("$gt" -> Doc.array(List(Doc.text("$_id"), Doc("$literal" -> before.get.get("_id")))))
        before = change(Filters.and(filter, Doc("$expr" -> afterId)))
      }
      matched
    }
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
      before.foreach(removed)
      before
    }
    def delete(id: String): Boolean = sent(collection.deleteOne(session, Filters.eq("_id", id)).getDeletedCount > 0)(remove(Filters.eq("_id", id), new FindOneAndDeleteOptions()).isDefined)
    def deleteAll(filter: Bson): Long = sent(collection.deleteMany(session, filter).getDeletedCount) {
      val options = new FindOneAndDeleteOptions().sort(Doc("_id" -> Doc.int(1)))
      eachMatch(filter)(selected => remove(selected, options))
    }
  }
}

private object OpenUnit {
  val NestedMatchers = Set("$and", "$or", "$nor", "$not", "$elemMatch", "$all")
  val LiteralMatchers = Set("$eq", "$ne", "$gt", "$gte", "$lt", "$lte", "$in", "$nin", "$exists", "$type", "$mod", "$size", "$regex", "$options",
    "$bitsAllSet", "$bitsAnySet", "$bitsAllClear", "$bitsAnyClear", "$geoWithin", "$geoIntersects", "$near", "$nearSphere", "$minDistance", "$maxDistance", "$text", "$jsonSchema", "$comment")
  val RowExpressions = Set("$eq", "$ne", "$gt", "$gte", "$lt", "$lte", "$cmp", "$and", "$or", "$not", "$in", "$add", "$subtract", "$multiply", "$divide", "$ifNull", "$cond")
  val NamespaceNotFound = 26
}
