package ponygirls.retrieval.mongodb

import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoStore, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

private[mongodb] object StagedValues {
  final case class Root(head: String, pairs: Int)
  final case class Candidates(roots: Map[String, Root], matchesPairs: String => Boolean)
  private final case class Pointer(root: String, page: String, ordinal: Int, count: Long)
  private final case class Result(pointer: Pointer, facet: Option[(Int, Int)])
  private val ScanRows = 128
  private val InlineCursorBytes = 2 * 1024 * 1024
  private val CommandFramingBytes = 1024
}

/** Work only with current metadata roots admitted by the caller's snapshot. Raw bucket grouping,
  * order and count stay on the server. The charge is for the selected pointers, not the backing pages. */
private[mongodb] final class StagedValues(keys: StagedKeys, time: ReadDeadline.Running,
  read: Seq[BsonDocument] => Vector[Stored], candidates: (RetrievalScope, ValueCorpus) => StagedValues.Candidates,
  current: (String, String) => Boolean) {
  import StagedValues.*
  import StagedView.{capacity, incomplete, invalid}
  import RetrievalScopePlan.matching

  private def op(name: String, args: BsonValue*): BsonDocument = Doc(name -> Doc.array(args))
  private def field(name: String): BsonValue = Doc.text("$" + name)
  private def keyed(field: String, keys: Iterable[String]): BsonDocument = Doc(field -> Doc("$in" -> Doc.texts(keys)))

  private final class Selection(scope: RetrievalScope, corpus: ValueCorpus) {
    private val eligible = candidates(scope, corpus)
    private val nonempty = eligible.roots.filter(_._2.pairs > 0)
    // These are short, engine-generated root ids, not user scope operands. The 64 MiB input budget
    // has already paid for the complete head and description header for each such id.
    private def pageMatch(ids: Iterable[String]): BsonDocument =
      matching(Doc("$and" -> Doc.array(Vector(StagedKeys.prefixCondition(keys.pairPrefix), keyed("root", ids)))))
    private val eligiblePages = pageMatch(nonempty.keys)
    if (Encoded.bytes(eligiblePages) > MongoStore.DocumentBytes - CommandFramingBytes - InlineCursorBytes) capacity()
    if (nonempty.nonEmpty) {
      // A negative attribute match is authoritative only after checking coverage of every eligible root.
      val covered = read(Vector(eligiblePages, Doc("$group" -> Doc("_id" -> field("root"),
        "n" -> Doc("$sum" -> Doc("$toLong" -> Doc("$size" -> field("pairs"))))))))
      if (covered.size != nonempty.size || covered.exists(row => !nonempty.get(row.id).exists(_.pairs.toLong == row.long("n")))) incomplete()
    }
    private val roots = nonempty.filter((id, _) => eligible.matchesPairs(id))
    private val pages = if (roots.size == nonempty.size) eligiblePages else pageMatch(roots.keys)

    def buckets(key: AttributeKey, order: ValueOrder, after: Option[(AttributeValue, Long)], needle: Option[String], limit: Int): Vector[Pointer] = {
      if (roots.isEmpty) return Vector.empty
      val inline = after.filter((v, _) => v.value.length <= InlineCursorBytes && Encoded.utf8(v.value) <= InlineCursorBytes)
      val seek = inline.toVector.map { (value, count) =>
        val tail = Doc("_id" -> Doc("$gt" -> Doc.text(value.value)))
        matching(if (order == ValueOrder.ByValue) tail else
          Doc("$or" -> Doc.array(Vector(Doc("n" -> Doc("$lt" -> Doc.long(count))), tail.append("n", Doc.long(count))))))
      }
      val sort = if (order == ValueOrder.ByValue) Doc("_id" -> Doc.int(1)) else Doc("n" -> Doc.int(-1), "_id" -> Doc.int(1))
      val keyMatch = matching(Doc("pairs.k" -> Doc.text(key.value)))
      val stages = Vector(pages, keyMatch, Doc("$unwind" -> Doc("path" -> field("pairs"), "includeArrayIndex" -> Doc.text("ordinal"))), keyMatch,
        Doc("$group" -> Doc("_id" -> field("pairs.v"), "n" -> Doc("$sum" -> Doc.long(1L)),
          "address" -> Doc("$first" -> Doc("root" -> field("root"), "page" -> field("_id"), "ordinal" -> field("ordinal")))))) ++
        seek :+ Doc("$sort" -> sort)
      def scan(skip: Long, size: Int): Vector[Pointer] = {
        val page = stages ++ Option.when(skip != 0L)(Doc("$skip" -> Doc.long(skip))) ++
          Vector(Doc("$limit" -> Doc.int(size)), Doc("$project" -> Doc("_id" -> Doc.int(0), "n" -> Doc.int(1), "address" -> Doc.int(1))))
        read(page).map { row =>
          val a = row.nested("address")
          Pointer(a.text("root"), a.text("page"), Fields.number(a, "ordinal").intValue(), row.long("n"))
        }
      }
      val localCursor = after.filterNot(inline.contains)
      if (localCursor.isEmpty && needle.isEmpty) scan(0L, limit)
      else {
        // Exact Unicode folding is the library's rule, not MongoDB's ASCII-only lowercase operation.
        // Inspect one raw bucket *key* at a time; the ordered scan and retained selection remain pointers.
        Iterator.unfold(0L) { skip =>
          val batch = scan(skip, ScanRows)
          Option.when(batch.nonEmpty)(batch -> (skip + batch.size))
        }.flatten.filter { pointer =>
          val value = payload(pointer)
          time.check()
          localCursor.forall { (cursor, count) =>
            val tail = AttributeValue.byteOrder.compare(value, cursor) > 0
            if (order == ValueOrder.ByValue) tail else pointer.count < count || (pointer.count == count && tail)
          } && needle.forall(LexicalRule.fold(value.value).contains)
        }.take(limit).toVector
      }
    }

    def deliver[A](rows: Vector[Result], budget: ValuesBudget)(build: (Result, AttributeValue) => A): List[A] = {
      budget match {
        case ValuesBudget.Unrestricted => ()
        case ValuesBudget.Admitted(_, charge) =>
          val bytes = measure(rows)
          time.run(charge(bytes))
          rows.iterator.map(_.pointer.root).toSet.foreach { root =>
            if (!current(roots(root).head, root)) throw RetrievalError("invalid", "selected manifest value was replaced by the charge callback")
          }
      }
      val fetched = payloads(rows.map(_.pointer))
      rows.map { row =>
        val pointer = row.pointer
        build(row, fetched.getOrElse(pointer.page -> pointer.ordinal, incomplete()))
      }.toList
    }
  }

  private def payload(pointer: Pointer): AttributeValue = {
    val rows = read(Vector(matching(Doc("_id" -> Doc.text(pointer.page), "root" -> Doc.text(pointer.root))),
      Doc("$project" -> Doc("_id" -> Doc.int(0), "value" -> op("$arrayElemAt", field("pairs.v"), Doc.int(pointer.ordinal))))))
    rows match {
      case Vector(row) if row.document.containsKey("value") => AttributeValue(row.text("value"))
      case _ => incomplete()
    }
  }
  /** A page holds at most 8 MiB; its distinct selected entries still fit one projected BSON document.
    * Only raw values at the named ordinals come back, in one bounded request for the entire result. */
  private def payloads(pointers: Vector[Pointer]): Map[(String, Int), AttributeValue] = {
    val byPage = pointers.distinctBy(p => p.page -> p.ordinal).groupBy(_.page)
    if (byPage.isEmpty) return Map.empty
    val branches = byPage.iterator.map { (page, selected) =>
      Doc("case" -> op("$and", op("$eq", field("_id"), Doc.text(page)), op("$eq", field("root"), Doc.text(selected.head.root))),
        "then" -> Doc.array(selected.map(p => Doc.int(p.ordinal))))
    }.toVector
    val requested = Doc("$switch" -> Doc("branches" -> Doc.array(branches), "default" -> Doc.array(Vector.empty)))
    val chosen = Doc("$map" -> Doc("input" -> requested, "as" -> Doc.text("ordinal"), "in" ->
      Doc("ordinal" -> Doc.text("$$ordinal"), "value" -> op("$arrayElemAt", field("pairs.v"), Doc.text("$$ordinal")))))
    val projected = read(Vector(matching(keyed("_id", byPage.keys)), Doc("$project" -> Doc("chosen" -> chosen))))
    val found = projected.iterator.flatMap { page =>
      Fields.documents(page, "chosen").iterator.map { row =>
        if (!row.document.containsKey("value")) incomplete()
        (page.id -> row.int("ordinal")) -> AttributeValue(row.text("value"))
      }
    }.toMap
    if (found.size != byPage.valuesIterator.map(_.size).sum) incomplete()
    found
  }

  private def measure(rows: Vector[Result]): Long = if (rows.isEmpty) 0L else {
    val byPage = rows.groupBy(_.pointer.page)
    val empty = AttributeValue("")
    val base = ValueCount.bytes(empty, 1L)
    val branches = byPage.iterator.map { (page, selected) =>
      val root = selected.head.pointer.root
      val fields = selected.map { row =>
        val facet = row.facet.fold(0L)((kind, ordinal) => FacetValueCount.bytes(kind, ordinal, empty, 1L) - base)
        Doc("ordinal" -> Doc.int(row.pointer.ordinal), "extra" -> Doc.long(facet + row.pointer.count.toString.length - 1L))
      }
      Doc("case" -> op("$and", op("$eq", field("_id"), Doc.text(page)), op("$eq", field("root"), Doc.text(root))), "then" -> Doc.array(fields))
    }.toVector
    val requested = Doc("$switch" -> Doc("branches" -> Doc.array(branches), "default" -> Doc.array(Vector.empty)))
    val cost = Doc("$map" -> Doc("input" -> requested, "as" -> Doc.text("row"), "in" ->
      op("$add", op("$arrayElemAt", field("pairs.b"), Doc.text("$$row.ordinal")), Doc.text("$$row.extra"))))
    val found = read(Vector(matching(keyed("_id", byPage.keys)), Doc("$project" -> Doc("cost" -> cost)), Doc("$unwind" -> field("cost")),
      matching(Doc("cost" -> Doc("$type" -> Doc.text("long")))), Doc("$group" -> Doc("_id" -> BsonNull.VALUE,
        "bytes" -> Doc("$sum" -> field("cost")), "n" -> Doc("$sum" -> Doc.int(1))))))
    found match {
      case Vector(row) if row.int("n") == rows.size => row.long("bytes")
      case _ => incomplete()
    }
  }

  def values(query: ValuesQuery): List[ValueCount] = {
    invalid(query.limit >= 1 && query.limit <= ValuesQuery.MaxLimit, "invalid retrieval values limit")
    val after = query.after.map {
      case ValueCursor.ByValue(value) if query.order == ValueOrder.ByValue => (value, 0L)
      case ValueCursor.ByCount(count, value) if query.order == ValueOrder.ByCount && count > 0L => (value, count)
      case _ => throw RetrievalError("invalid", "invalid retrieval values cursor")
    }
    after.foreach((v, _) => RetrievalChecks.encodable(v.value))
    query.contains.foreach(RetrievalChecks.encodable)
    val needle = query.contains.map(LexicalRule.fold).filter(_.nonEmpty)
    val selection = new Selection(query.scope, query.corpus)
    val rows = selection.buckets(query.key, query.order, after, needle, query.limit).map(Result(_, None))
    selection.deliver(rows, query.budget)((row, value) => ValueCount(value, row.pointer.count))
  }
  def facets(query: FacetsQuery): List[FacetValueCount] = {
    val fields = query.fields
    invalid(fields.nonEmpty && fields.forall(f => f.kind >= 0 && f.limit > 0) && fields.distinctBy(_.kind).size == fields.size &&
      fields.iterator.map(_.limit.toLong).sum <= ValuesQuery.MaxLimit, "invalid retrieval facet fields")
    val selection = new Selection(query.scope, query.corpus)
    val selected = fields.groupMapReduce(_.key)(_.limit)(math.max).map { (key, limit) =>
      key -> selection.buckets(key, ValueOrder.ByCount, None, None, limit)
    }
    val rows = fields.sortBy(_.kind).flatMap { field =>
      selected(field.key).take(field.limit).zipWithIndex.map((p, i) => Result(p, Some(field.kind -> (i + 1))))
    }
    selection.deliver(rows, query.budget) { (row, value) =>
      val (kind, ordinal) = row.facet.getOrElse(throw new IllegalStateException("facet result has no field"))
      FacetValueCount(kind, ordinal, value, row.pointer.count)
    }
  }
}
