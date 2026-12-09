package ponygirls.retrieval.mongodb

import com.mongodb.MongoExecutionTimeoutException
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.collection.mutable

/** Group current metadata, keeping one representative source/ordinal per raw bucket. An admitted page is
  * measured using only those pointers and counts; its payload is read after the one charge. */
private[mongodb] final class RetrievalValues(index: MongoRetrieval, unit: ReadUnit, views: RetrievalViews) {
  import RetrievalScopePlan.{keep, matching}
  import RetrievalValues.*

  private val sources = unit.in(MongoRetrieval.Sources)
  private val queries = index.queries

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
    def read[A](work: => A): A = {
      check()
      val result = try work catch {
        case error: MongoExecutionTimeoutException => check(); throw error
        case error: StorageFailure if error.failureClass == StorageFailureClass.UnitTooLong => check(); throw error
      }
      check()
      result
    }
    def deliver[A](measure: => Long)(fetch: => A): A = {
      admitted.foreach { (_, charge) =>
        val bytes = measure
        check()
        charge(bytes)
      }
      read(fetch)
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
    deadline.deliver(measure(chosen, deadline)) {
      chosen.iterator.map(row => ValueCount(hydrate(row.pointer, deadline), row.pointer.count)).toList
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
    deadline.deliver(measure(chosen, deadline)) {
      val held = mutable.Map.empty[(String, Int), AttributeValue]
      chosen.iterator.map { row =>
        val (kind, ordinal) = row.facet.getOrElse(throw new IllegalStateException("retrieval facet without a field"))
        val pointer = row.pointer
        FacetValueCount(kind, ordinal, held.getOrElseUpdate(pointer.source -> pointer.ordinal, hydrate(pointer, deadline)), pointer.count)
      }.toList
    }
  }

  private final class Selection(scope: RetrievalScope, corpus: ValueCorpus, deadline: Deadline) {
    private val plan = new RetrievalScopePlan(queries, index.ns, scope, unit, () => { deadline.check(); None })
    deadline.read(views.checkRule())
    private val publications = corpus == ValueCorpus.Publications
    private val allowance = if (publications) deadline.read(views.allowance(None, () => deadline.check())) else Allowance.Everyone
    private val localConsent = !allowance.embedded
    private val publication = Vector(Doc("pub.id" -> Doc("$exists" -> Doc.flag(true))))
    private val base = if (publications) publication ++ (if (localConsent) Vector.empty else queries.allowed("pub.owners", allowance)) else Vector.empty
    private val local = plan.local || localConsent

    /** Ordinary pages contain only representative pointers. For exact Unicode folding or an oversized
      * cursor, scan a bounded number of raw bucket keys at a time, before the delivered cut. */
    def buckets(key: AttributeKey, order: ValueOrder, after: Option[(AttributeValue, Long)], needle: Option[String], limit: Int): Vector[Pointer] = {
      val ordering = bucketOrder(order)
      def accepts(value: AttributeValue, count: Long): Boolean = deadline.read {
        after.forall(ordering.gt(value -> count, _)) && needle.forall(text => LexicalRule.fold(value.value).contains(text))
      }
      if (local) {
        val counts = mutable.HashMap.empty[AttributeValue, Pointer]
        val fields = (plan.localFields ++ Vector("attributes", "attributeRevision")) ++ Option.when(localConsent)("pub.owners")
        deadline.read {
          views.keysIn(plan, base, () => { deadline.check(); None }).foreach { keys =>
            sources.foreach(Query(queries.keyed(keys)).projected(Doc(fields.distinct.map(_ -> Doc.int(1))*))) { raw =>
              deadline.check()
              val row = Stored(sources.name, raw)
              if (plan.accepts(row) && (!localConsent || allowance.allows(row.nested("pub").texts("owners")))) SourceDoc.attributes(row).iterator.zipWithIndex.foreach { (pair, n) =>
                deadline.check()
                if (pair.key == key) counts.updateWith(pair.value) {
                  case None => Some(Pointer(row.id, row.text("attributeRevision"), n, 1L))
                  case Some(found) => Some(found.copy(count = Math.addExact(found.count, 1L)))
                }
              }
            }
          }
        }
        val top = mutable.PriorityQueue.empty[(AttributeValue, Pointer)](using Ordering.by[(AttributeValue, Pointer), (AttributeValue, Long)](row => row._1 -> row._2.count)(using ordering))
        counts.iterator.foreach { (value, pointer) =>
          if (accepts(value, pointer.count)) {
            top.enqueue(value -> pointer)
            if (top.size > limit) top.dequeue()
          }
        }
        top.dequeueAll.reverseIterator.map(_._2).toVector
      } else {
        val embeddedAfter = after.filter((value, _) => Encoded.utf8(value.value) <= CursorLiteralBytes)
        val scan = needle.nonEmpty || after != embeddedAfter
        val grouped = plan.pipeline(base) ++ Vector(keep("attributes", "attributeRevision"),
          Doc("$unwind" -> Doc("path" -> Doc.text("$attributes"), "includeArrayIndex" -> Doc.text("ordinal"))),
          matching(Doc("attributes.k" -> Doc.text(key.value))),
          Doc("$group" -> Doc("_id" -> Doc.text("$attributes.v"), "n" -> Doc("$sum" -> Doc.long(1L)),
            "pointer" -> Doc("$first" -> Doc("source" -> Doc.text("$_id"), "revision" -> Doc.text("$attributeRevision"), "ordinal" -> Doc.text("$ordinal"))))))
        val seek = embeddedAfter.map { (value, count) =>
          val beyond = Doc("_id" -> Doc("$gt" -> Doc.text(value.value)))
          matching(if (order == ValueOrder.ByValue) beyond else Doc("$or" -> Doc.array(Vector(
            Doc("n" -> Doc("$lt" -> Doc.long(count))), Doc("n" -> Doc.long(count), "_id" -> beyond.get("_id"))))))
        }
        val sorted = grouped ++ seek :+ Doc("$sort" -> (if (order == ValueOrder.ByValue) queries.byKey else Doc("n" -> Doc.int(-1), "_id" -> Doc.int(1))))
        def read(extra: Seq[BsonDocument], maximum: Int): Vector[Stored] = deadline.read {
          val fields = Doc("n" -> Doc.int(1), "pointer" -> Doc.int(1), "_id" -> Doc.int(if (scan) 1 else 0))
          sources.aggregate(sorted ++ extra ++ Vector(Doc("$limit" -> Doc.int(maximum)), Doc("$project" -> fields)), None).map(Stored(sources.name, _))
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
    sources.aggregate(rows, None) match {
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
      Doc("case" -> call("$eq", Doc.text("$_id"), Doc.text(source)), "then" -> Doc.array(fields))
    }.toVector
    val requested = Doc("$switch" -> Doc("branches" -> Doc.array(cases)))
    val measured = Doc("$map" -> Doc("input" -> requested, "as" -> Doc.text("row"), "in" -> call("$add",
      call("$arrayElemAt", Doc.text("$attributes.b"), Doc.text("$$row.ordinal")), Doc.text("$$row.extra"))))
    val totals = one(Vector(matching(queries.keyed(bySource.keys)), Doc("$project" -> Doc("cost" -> measured)),
      Doc("$unwind" -> Doc.text("$cost")), matching(Doc("cost" -> Doc("$type" -> Doc.text("long")))),
      Doc("$group" -> Doc("_id" -> BsonNull.VALUE, "bytes" -> Doc("$sum" -> Doc.text("$cost")), "n" -> Doc("$sum" -> Doc.int(1))))), deadline)
    if (totals.int("n") != rows.size) throw MongoFailure.stored(sources.name, "attributes.b")
    totals.long("bytes")
  }

  private def hydrate(pointer: Pointer, deadline: Deadline): AttributeValue =
    AttributeValue(one(at(pointer) :+ Doc("$project" -> Doc("value" -> Doc.text("$pair.v"))), deadline).text("value"))
}

private[mongodb] object RetrievalValues {
  // A full explicit set can use 11.5 MB. Leave room for both 2 MiB operand budgets, consent and pipeline overhead.
  private val CursorLiteralBytes = 512 * 1024
  private val BucketScanRows = 8
  private final case class Pointer(source: String, revision: String, ordinal: Int, count: Long)
  private final case class Result(pointer: Pointer, facet: Option[(Int, Int)])
  private def call(name: String, arguments: BsonValue*): BsonDocument = Doc(name -> Doc.array(arguments))
  private def bucketOrder(order: ValueOrder): Ordering[(AttributeValue, Long)] = (a, b) => {
    val counts = if (order == ValueOrder.ByCount) java.lang.Long.compare(b._2, a._2) else 0
    if (counts != 0) counts else AttributeValue.byteOrder.compare(a._1, b._1)
  }
}
