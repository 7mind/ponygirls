package ponygirls.retrieval.mongodb

import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, ReadUnit, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** Group current metadata, keeping one representative source/ordinal per raw bucket. An admitted page is
  * measured using only those pointers and counts; its payload is read after the one charge. */
private[mongodb] final class RetrievalValues(index: MongoRetrieval, unit: ReadUnit, views: RetrievalViews) {
  import RetrievalScopePlan.{keep, matching}
  import RetrievalValues.*

  private val sources = unit.in(MongoRetrieval.Sources)
  private val queries = index.queries

  /** Every read asks the server for the smaller of the caller's remaining time and `statementLimit` as its execution
    * allowance, also clipped by the unit's remaining time. MongoDB counts the allowance cumulatively across a
    * cursor's continuations, without wire time, and enforces it at its interrupt points only, so a read can finish
    * after the caller's deadline and no ceiling is stated for how long after. A stalled socket is bounded by the
    * store's socket timeout. Check the caller's time after each read and refuse `deadline-exceeded` if it is over. */
  private final class Deadline(budget: ValuesBudget) {
    private val started = System.nanoTime()
    private val admitted = budget match {
      case ValuesBudget.Unrestricted => None
      case ValuesBudget.Admitted(within, charge) =>
        RetrievalChecks(within.toNanos > 0L, "invalid", "invalid retrieval values deadline")
        Some((within.toNanos, charge))
    }
    def check(): Unit = admitted.foreach { (nanos, _) =>
      if (System.nanoTime() - started >= nanos) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
    }
    def within(): Option[FiniteDuration] = admitted.map { (nanos, _) =>
      val left = (nanos - (System.nanoTime() - started)).nanos
      if (left < 1.milli) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      left.min(unit.statementLimit)
    }
    def read[A](work: => A): A = {
      check()
      val result = try work catch { case NonFatal(error) => check(); throw error }
      check()
      result
    }
    def deliver[A](rows: Vector[Result])(fetch: Boolean => A): A = admitted match {
      case None => read(fetch(false))
      case Some((_, charge)) =>
        val bytes = measure(rows, this)
        check()
        charge(bytes)
        read(fetch(true))
    }
  }

  def values(query: ValuesQuery): List[ValueCount] = {
    val deadline = new Deadline(query.budget)
    RetrievalChecks(query.limit >= 1 && query.limit <= ValuesQuery.MaxLimit, "invalid", "invalid retrieval values limit")
    val after = query.after.map { cursor =>
      val pair = cursor match {
        case ValueCursor.ByValue(value) if query.order == ValueOrder.ByValue => (value, 0L)
        case ValueCursor.ByCount(count, value) if query.order == ValueOrder.ByCount && count > 0L => (value, count)
        case _ => throw RetrievalError("invalid", "invalid retrieval values cursor")
      }
      RetrievalChecks.encodable(pair._1.value)
      pair
    }
    query.contains.foreach(RetrievalChecks.encodable)
    val selection = new Selection(query.scope, query.corpus, deadline)
    val needle = deadline.read(query.contains.map(LexicalRule.fold).filter(_.nonEmpty))
    val chosen = selection.buckets(query.key, query.order, after, needle, query.limit).map(pointer => Result(pointer, None))
    deadline.deliver(chosen) { charged =>
      chosen.iterator.map(row => ValueCount(hydrate(row.pointer, deadline, charged), row.pointer.count)).toList
    }
  }

  def facets(query: FacetsQuery): List[FacetValueCount] = {
    val deadline = new Deadline(query.budget)
    val fields = query.fields
    RetrievalChecks(fields.nonEmpty && fields.forall(f => f.kind >= 0 && f.limit > 0) && fields.distinctBy(_.kind).size == fields.size &&
      fields.iterator.map(_.limit.toLong).sum <= ValuesQuery.MaxLimit, "invalid", "invalid retrieval facet fields")
    val selection = new Selection(query.scope, query.corpus, deadline)
    val buckets = fields.groupMapReduce(_.key)(_.limit)(math.max).map { (key, limit) =>
      key -> selection.buckets(key, ValueOrder.ByCount, None, None, limit)
    }
    val chosen = fields.sortBy(_.kind).flatMap { field =>
      buckets(field.key).take(field.limit).zipWithIndex.map((pointer, index) => Result(pointer, Some((field.kind, index + 1))))
    }
    deadline.deliver(chosen) { charged =>
      val held = mutable.Map.empty[(String, Int), AttributeValue]
      chosen.iterator.map { row =>
        val (kind, ordinal) = row.facet.getOrElse(throw new IllegalStateException("retrieval facet without a field"))
        val pointer = row.pointer
        FacetValueCount(kind, ordinal, held.getOrElseUpdate(pointer.source -> pointer.ordinal, hydrate(pointer, deadline, charged)), pointer.count)
      }.toList
    }
  }

  private final class Selection(scope: RetrievalScope, corpus: ValueCorpus, deadline: Deadline) {
    private val plan = new RetrievalScopePlan(queries, index.ns, scope, Some(index.searchLimits.scopeCommandBytes), unit, () => deadline.within())
    deadline.read(MongoRetrieval.checkRule(unit, index.namespace, index.ns, () => deadline.within()))
    private val publications = corpus == ValueCorpus.Publications
    private val preferences = if (publications) index.preferences else None
    preferences.foreach { documents =>
      deadline.read(views.foreachPreference(documents, None, () => deadline.within())((_, _) => deadline.check()))
    }
    private val publication = Vector(Doc("pub.id" -> Doc("$exists" -> Doc.flag(true))))

    /** Keep a scalar witness, not a document per owner. The preference scan above validated these facts in
      * this snapshot. Compare the count on default-off so a missing preference is not an opt-in. */
    private def preferenceStages(documents: PreferenceDocuments): Vector[BsonDocument] = {
      val policy = Doc("$ifNull" -> Doc.array(Vector(Doc.text("$override"), Doc.text("$choice"), Doc.flag(documents.defaultEnabled))))
      val matchException = matching(Doc("$expr" -> call("$eq", policy, Doc.flag(!documents.defaultEnabled))))
      val joined = Doc("$lookup" -> Doc("from" -> Doc.text(documents.collection), "localField" -> Doc.text("pub.owners"),
        "foreignField" -> Doc.text("_id"), "pipeline" -> Doc.array(Vector(matchException, Doc("$count" -> Doc.text("n")))), "as" -> Doc.text("consent")))
      val count = call("$ifNull", call("$arrayElemAt", Doc.text("$consent.n"), Doc.int(0)), Doc.int(0))
      val expected = if (documents.defaultEnabled) Doc.int(0) else Doc("$size" -> Doc.text("$pub.owners"))
      Vector(matching(Doc("pub.owners.0" -> Doc("$exists" -> Doc.flag(true)))), joined,
        matching(Doc("$expr" -> call("$eq", count, expected))))
    }

    private def pairs(key: AttributeKey): Vector[BsonDocument] = deadline.read(plan.pipeline(if (publications) publication else Vector.empty)) ++
      preferences.toVector.flatMap(preferenceStages) ++ Vector(keep("attributes", "attributeRevision"),
        Doc("$unwind" -> Doc("path" -> Doc.text("$attributes"), "includeArrayIndex" -> Doc.text("ordinal"))),
        matching(Doc("attributes.k" -> Doc.text(key.value))))

    /** MongoDB orders raw keys and gives each a numeric byte-order rank. Only compact pointers cross the
      * wire while the client finishes the scope. Count one bucket at a time, keeping a bounded global heap. */
    private def wide(key: AttributeKey, order: ValueOrder, after: Option[(AttributeValue, Long)], needle: Option[String], limit: Int): Vector[Pointer] = {
      val ranked = pairs(key) ++ Vector(
        Doc("$project" -> Doc("attributeRevision" -> Doc.int(1), "ordinal" -> Doc.int(1), "value" -> Doc.text("$attributes.v"))),
        Doc("$setWindowFields" -> Doc("sortBy" -> Doc("value" -> Doc.int(1)), "output" -> Doc("rank" -> Doc("$denseRank" -> Doc())))),
        keep("_id", "attributeRevision", "ordinal", "rank"),
        Doc("$sort" -> Doc("rank" -> Doc.int(1), "_id" -> Doc.int(1), "ordinal" -> Doc.int(1))))
      val sort = Ordering.by[(Long, Pointer), (Long, Long)] { (rank, pointer) =>
        (if (order == ValueOrder.ByValue) 0L else -pointer.count, rank)
      }
      val top = mutable.PriorityQueue.empty[(Long, Pointer)](using sort)
      var bucket = Option.empty[(Long, Pointer)]
      def finish(): Unit = bucket.foreach { (rank, pointer) =>
        lazy val value = internalKey(pointer, deadline)
        val seek = after.forall { (cursor, count) =>
          if (order == ValueOrder.ByCount && pointer.count != count) pointer.count < count
          else AttributeValue.byteOrder.gt(value, cursor)
        }
        if (seek && needle.forall(text => deadline.read(LexicalRule.fold(value.value).contains(text)))) {
          top.enqueue(rank -> pointer)
          if (top.size > limit) top.dequeue()
        }
      }
      Iterator.unfold(0L) { skip =>
        val page = deadline.read(sources.aggregate(ranked ++ Vector(Doc("$skip" -> Doc.long(skip)),
          Doc("$limit" -> Doc.int(RetrievalViews.ScopeKeysPerRead))), deadline.within())).map(Stored(sources.name, _))
        Option.when(page.nonEmpty)(page -> (skip + page.size))
      }.foreach { page =>
        val admitted = deadline.read(plan.acceptKeys(sources, page.map(_.id).distinct, () => deadline.check()))
        page.foreach { row =>
          deadline.check()
          if (admitted(row.id)) {
            val rank = Fields.number(row, "rank").longValue
            bucket match {
              case Some((current, pointer)) if current == rank => bucket = Some(rank -> pointer.copy(count = Math.addExact(pointer.count, 1L)))
              case _ =>
                finish()
                bucket = Some(rank -> Pointer(row.id, row.text("attributeRevision"), row.long("ordinal").toInt, 1L))
            }
          }
        }
      }
      finish()
      top.dequeueAll.reverseIterator.map(_._2).toVector
    }

    /** Ordinary pages contain only representative pointers. For exact Unicode folding or an oversized
      * cursor, scan a bounded number of raw bucket keys at a time, before the delivered cut. */
    def buckets(key: AttributeKey, order: ValueOrder, after: Option[(AttributeValue, Long)], needle: Option[String], limit: Int): Vector[Pointer] = {
      val ordering = bucketOrder(order)
      def accepts(value: AttributeValue, count: Long): Boolean = deadline.read {
        after.forall(ordering.gt(value -> count, _)) && needle.forall(text => LexicalRule.fold(value.value).contains(text))
      }
      if (plan.local) wide(key, order, after, needle, limit)
      else {
        val embeddedAfter = after.filter((value, _) => Encoded.utf8(value.value) <= CursorLiteralBytes)
        val scan = needle.nonEmpty || after != embeddedAfter
        val grouped = pairs(key) :+ Doc("$group" -> Doc("_id" -> Doc.text("$attributes.v"), "n" -> Doc("$sum" -> Doc.long(1L)),
          "pointer" -> Doc("$first" -> Doc("source" -> Doc.text("$_id"), "revision" -> Doc.text("$attributeRevision"), "ordinal" -> Doc.text("$ordinal")))))
        val seek = embeddedAfter.map { (value, count) =>
          val beyond = Doc("_id" -> Doc("$gt" -> Doc.text(value.value)))
          matching(if (order == ValueOrder.ByValue) beyond else Doc("$or" -> Doc.array(Vector(
            Doc("n" -> Doc("$lt" -> Doc.long(count))), Doc("n" -> Doc.long(count), "_id" -> beyond.get("_id"))))))
        }
        val sorted = grouped ++ seek :+ Doc("$sort" -> (if (order == ValueOrder.ByValue) queries.byKey else Doc("n" -> Doc.int(-1), "_id" -> Doc.int(1))))
        def read(extra: Seq[BsonDocument], maximum: Int): Vector[Stored] = deadline.read {
          val fields = Doc("n" -> Doc.int(1), "pointer" -> Doc.int(1), "_id" -> Doc.int(if (scan) 1 else 0))
          sources.aggregate(sorted ++ extra ++ Vector(Doc("$limit" -> Doc.int(maximum)), Doc("$project" -> fields)), deadline.within()).map(Stored(sources.name, _))
        }
        def pointer(row: Stored): Pointer = {
          val place = row.nested("pointer")
          Pointer(place.text("source"), place.text("revision"), place.long("ordinal").toInt, row.long("n"))
        }
        if (!scan) read(Vector.empty, limit).map(pointer)
        else Iterator.unfold(0L) { skip =>
          val page = read(Vector(Doc("$skip" -> Doc.long(skip))), BucketScanRows)
          Option.when(page.nonEmpty)(page -> (skip + page.size))
        }.flatten.filter(row => accepts(AttributeValue(row.id), row.long("n"))).take(limit).map(pointer).toVector
      }
    }
  }

  private def at(pointer: Pointer): Vector[BsonDocument] = Vector(
    matching(Doc("_id" -> Doc.text(pointer.source), "attributeRevision" -> Doc.text(pointer.revision))),
    Doc("$project" -> Doc("_id" -> Doc.int(0), "pair" -> call("$arrayElemAt", Doc.text("$attributes"), Doc.int(pointer.ordinal)))))

  private def one(rows: Seq[BsonDocument], deadline: Deadline): Stored = deadline.read {
    sources.aggregate(rows, deadline.within()) match {
      case Vector(row) => Stored(sources.name, row)
      case _ => throw MongoFailure.stored(sources.name, "attributes")
    }
  }

  private def measure(rows: Vector[Result], deadline: Deadline): Long = if (rows.isEmpty) 0L else {
    // The full page contributes at most 300 bounded source keys, even when every value is document-sized.
    val bySource = rows.groupBy(_.pointer.source)
    val cases = bySource.iterator.map { (source, selected) =>
      val fields = selected.map { row =>
        val facet = row.facet.fold(0L)((kind, ordinal) => FacetValueCount.bytes(kind, ordinal, AttributeValue(""), 1L) - ValueCount.bytes(AttributeValue(""), 1L))
        // b already includes the value row's punctuation and one digit of count.
        Doc("ordinal" -> Doc.int(row.pointer.ordinal), "extra" -> Doc.long(facet + row.pointer.count.toString.length - 1L))
      }
      val revision = selected.head.pointer.revision
      if (!selected.forall(_.pointer.revision == revision)) throw MongoFailure.stored(sources.name, "attributeRevision")
      Doc("case" -> call("$and", call("$eq", Doc.text("$_id"), Doc.text(source)),
        call("$eq", Doc.text("$attributeRevision"), Doc.text(revision))), "then" -> Doc.array(fields))
    }.toVector
    val requested = Doc("$switch" -> Doc("branches" -> Doc.array(cases), "default" -> Doc.array(Vector.empty)))
    val measured = Doc("$map" -> Doc("input" -> requested, "as" -> Doc.text("row"), "in" -> call("$add",
      call("$arrayElemAt", Doc.text("$attributes.b"), Doc.text("$$row.ordinal")), Doc.text("$$row.extra"))))
    val totals = one(Vector(matching(queries.keyed(bySource.keys)), Doc("$project" -> Doc("cost" -> measured)),
      Doc("$unwind" -> Doc.text("$cost")), matching(Doc("cost" -> Doc("$type" -> Doc.text("long")))),
      Doc("$group" -> Doc("_id" -> BsonNull.VALUE, "bytes" -> Doc("$sum" -> Doc.text("$cost")), "n" -> Doc("$sum" -> Doc.int(1))))), deadline)
    if (totals.int("n") != rows.size) throw MongoFailure.stored(sources.name, "attributes.b")
    totals.long("bytes")
  }

  private def payload(pointer: Pointer): Vector[BsonDocument] = at(pointer) :+ Doc("$project" -> Doc("value" -> Doc.text("$pair.v")))

  private def internalKey(pointer: Pointer, deadline: Deadline): AttributeValue =
    AttributeValue(one(payload(pointer), deadline).text("value"))

  private def hydrate(pointer: Pointer, deadline: Deadline, charged: Boolean): AttributeValue = deadline.read {
    sources.aggregate(payload(pointer), deadline.within()) match {
      case Vector(row) => AttributeValue(Stored(sources.name, row).text("value"))
      // Measurement proved that the revision existed immediately before the charge. The same snapshot
      // can only lose it after an accepting callback by observing that callback's own writes.
      case Vector() if charged =>
        throw RetrievalError("invalid", "retrieval values charge replaced a selected attribute revision in its own unit")
      case _ => throw MongoFailure.stored(sources.name, "attributes")
    }
  }
}

private[mongodb] object RetrievalValues {
  // A full explicit set can use 11.5 MB. Leave room for both 2 MiB operand budgets, consent and pipeline overhead.
  private val CursorLiteralBytes = 512 * 1024
  private val BucketScanRows = 1
  private final case class Pointer(source: String, revision: String, ordinal: Int, count: Long)
  private final case class Result(pointer: Pointer, facet: Option[(Int, Int)])
  private def call(name: String, arguments: BsonValue*): BsonDocument = Doc(name -> Doc.array(arguments))
  private def bucketOrder(order: ValueOrder): Ordering[(AttributeValue, Long)] = (a, b) => {
    val counts = if (order == ValueOrder.ByCount) java.lang.Long.compare(b._2, a._2) else 0
    if (counts != 0) counts else AttributeValue.byteOrder.compare(a._1, b._1)
  }
}
