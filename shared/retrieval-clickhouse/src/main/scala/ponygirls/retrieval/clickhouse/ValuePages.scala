package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{Parameter, ReadView, Record, SnapshotQuery}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.util.control.NonFatal

private[clickhouse] final case class ValueSelection(sql: String, parameters: List[(String, Parameter)], facets: Boolean)
private[clickhouse] object ValueSelection {
  val Heads = "admitted_heads"
  private val AdmittedRowsParameter = "admitted_rows"
  private val AdmittedRows = s"{$AdmittedRowsParameter:Array(String)}"
  private def identity(kind: String, raw: String, count: String): String =
    s"base64URLEncode(SHA256(formatRow('RowBinary', tuple(toInt32($kind), $raw, $count))))"
  private def admitted(kind: String): String = s"(empty($AdmittedRows) OR has($AdmittedRows, ${identity(kind, "raw", "n")}))"
  private def rowsParameter(keys: Vector[String]): (String, Parameter) =
    AdmittedRowsParameter -> Parameter.Text(keys.iterator.map(key => s"'$key'").mkString("[", ",", "]"))

  private def order(by: ValueOrder): String = by match {
    case ValueOrder.ByValue => "raw ASC"
    case ValueOrder.ByCount => "n DESC, raw ASC"
  }
  def values(query: ValuesQuery): ValueSelection = {
    RetrievalChecks(query.limit >= 1 && query.limit <= ValuesQuery.MaxLimit, "invalid", "invalid retrieval values limit")
    val after = query.after.map {
      case ValueCursor.ByValue(value) if query.order == ValueOrder.ByValue => (value, 0L)
      case ValueCursor.ByCount(count, value) if query.order == ValueOrder.ByCount && count > 0L => (value, count)
      case _ => throw RetrievalError("invalid", "invalid retrieval values cursor")
    }
    after.foreach(pair => RetrievalChecks.encodable(pair._1.value))
    val needle = query.contains.map { raw => RetrievalChecks.encodable(raw); LexicalRule.fold(raw) }.filter(_.nonEmpty)
    val operands = new ScopeParameters("page_operand")
    val rawKey = operands.literal(SourceRow.attributePrefix(query.key))
    val raw = s"arrayFilter(term -> startsWith(term, $rawKey), a1)"
    val terms = needle.fold(raw) { folded =>
      val foldedKey = operands.literal(SourceRow.foldedPrefix(query.key))
      val foldedTerms = s"arrayFilter(term -> startsWith(term, $foldedKey), a1)"
      s"arrayMap(pair -> pair.1, arrayFilter(pair -> position(substring(pair.2, length($foldedKey) + 1), ${operands.literal(folded)}) > 0, arrayZip($raw, $foldedTerms)))"
    }
    val compare = after.fold("1") { (value, _) =>
      val greater = s"raw > ${operands.literal(value.value)}"
      query.order match {
        case ValueOrder.ByValue => greater
        case ValueOrder.ByCount => s"(n < {after_n:UInt64} OR (n = {after_n:UInt64} AND $greater))"
      }
    }
    val ordering = order(query.order)
    val sql = s"""SELECT toInt32(0) AS kind, row_number() OVER (ORDER BY $ordering) AS ordinal, raw, n FROM (
      |  SELECT substring(term, length($rawKey) + 1) AS raw, count() AS n FROM $Heads ARRAY JOIN $terms AS term
      |  GROUP BY raw HAVING $compare AND ${admitted("0")} ORDER BY $ordering LIMIT {limit:UInt32})""".stripMargin
    val count = after.filter(_ => query.order == ValueOrder.ByCount).map(pair => "after_n" -> Parameter.Whole(pair._2))
    ValueSelection(sql, operands.result() ++ count.toList ++ List("limit" -> Parameter.Whole(query.limit.toLong)), facets = false)
  }

  def facets(query: FacetsQuery): ValueSelection = {
    val fields = query.fields
    RetrievalChecks(fields.nonEmpty && fields.forall(f => f.kind >= 0 && f.limit > 0) && fields.distinctBy(_.kind).size == fields.size &&
      fields.iterator.map(_.limit.toLong).sum <= ValuesQuery.MaxLimit, "invalid", "invalid retrieval facet fields")
    val parameter = fields.map { field => s"(${field.kind},'${Names.base64(SourceRow.attributePrefix(field.key))}',${field.limit})" }.mkString("[", ",", "]")
    val ordering = order(ValueOrder.ByCount)
    val sql = s"""WITH arrayMap(field -> (field.1, base64URLDecode(field.2), field.3), {fields:Array(Tuple(Int32,String,UInt32))}) AS wanted_fields,
      |  arrayMap(field -> field.2, wanted_fields) AS wanted_keys
      |SELECT field.1 AS kind, row_number() OVER (PARTITION BY kind ORDER BY $ordering) AS ordinal, raw, n FROM (
      |  SELECT raw, n, arrayJoin(arrayFilter(field -> field.2 = pair_key, wanted_fields)) AS field FROM (
      |    SELECT substring(term, 1, position(term, '=')) AS pair_key, substring(term, length(pair_key) + 1) AS raw, count() AS n
      |    FROM $Heads ARRAY JOIN arrayFilter(term -> startsWith(term, '${SourceRow.AttributeTerm}'), a1) AS term
      |    WHERE has(wanted_keys, pair_key) GROUP BY pair_key, raw))
      |WHERE ${admitted("field.1")} QUALIFY ordinal <= field.3""".stripMargin
    ValueSelection(sql, List("fields" -> Parameter.Text(parameter)), facets = true)
  }

  // ValueCount.bytes documents this JSON form. Count ASCII controls and JSON escapes by bytes, not code points.
  private val ExtraFive = "'[\\\\x00-\\\\x07\\\\x0B\\\\x0E-\\\\x1F]'"
  private val ExtraOne = "'[\\\\x08-\\\\x0A\\\\x0C\\\\x0D\\\\x22\\\\x5C]'"
  private val ValueSyntax = "{\"value\": \"\", \"n\": }".length
  private val FacetSyntax = "\"kind\": , \"ordinal\": , ".length
  private val WireRowOverhead = 96L
  private val PageBound = "scoped retrieval values exceed the single-page read bound"

  /** Measure the page and retain only fixed-size identities of its selected buckets. Hydration filters to those
    * identities before ranking, so it preserves order and ordinals even if a charge adds a better bucket. */
  def answer(query: SnapshotQuery, facets: Boolean, read: ValueRead): Vector[FacetValueCount] = {
    val wireBytes = s"arraySum(r -> toUInt128(intDiv(4 * length(r.3) + 2, 3) + $WireRowOverhead), selected)"
    val prefix = s"WITH selected_page AS (${query.text}), (SELECT arraySort(groupArray((kind, ordinal, raw, n))) FROM selected_page) AS selected, " +
      s"toUInt8($wireBytes <= ${RetrievalStatements.SearchBytes}) AS fits"
    val pinned = read.charge.map { charge =>
      val extra = if (facets) s" + $FacetSyntax + length(toString(r.1)) + length(toString(r.2))" else ""
      val bytes = s"arraySum(r -> toUInt128(length(r.3) + 5 * countMatches(r.3, $ExtraFive) + countMatches(r.3, $ExtraOne) + $ValueSyntax + length(toString(r.4))$extra), selected)"
      val keys = s"arrayMap(r -> ${identity("r.1", "r.3", "r.4")}, selected)"
      val measure = query.copy(text = s"SELECT * FROM ($prefix SELECT fits, if(fits = 1, $keys, []) AS keys, toUInt64(if(fits = 1, $bytes, 0)) AS bytes)",
        parameters = query.parameters :+ rowsParameter(Vector.empty))
      val (measuredRows, measuredBytes) = one(read.select(measure) { row =>
        RetrievalChecks(row.whole("fits") == 1L, "unavailable", PageBound)
        (row.texts("keys"), row.whole("bytes"))
      })
      charge(measuredBytes)
      measuredRows
    }
    if (pinned.exists(_.isEmpty)) Vector.empty
    else {
      // The groups are unique by kind and raw value, and the identity includes the count. If all the
      // admitted groups remain, the same ordering over just those groups yields exactly the admitted page.
      val complete = pinned.fold("1")(_ => s"length(selected) = length($AdmittedRows)")
      val fetch = query.copy(text = s"""SELECT * FROM ($prefix, toUInt8($complete) AS complete,
        |  if(fits = 1 AND complete = 1, selected, []) AS delivered
        |SELECT fits, complete, delivered.1 AS kinds, delivered.2 AS ordinals,
        |  arrayMap(v -> base64URLEncode(v), delivered.3) AS raw_values, delivered.4 AS counts)""".stripMargin,
        parameters = query.parameters :+ rowsParameter(pinned.getOrElse(Vector.empty)))
      one(read.select(fetch) { row =>
        RetrievalChecks(row.whole("complete") == 1L, "invalid", "scoped retrieval values changed during charge")
        RetrievalChecks(row.whole("fits") == 1L, "unavailable", PageBound)
        val (kinds, ordinals, values, counts) = (row.wholes("kinds"), row.wholes("ordinals"), row.texts("raw_values"), row.wholes("counts"))
        if (kinds.size != values.size || ordinals.size != values.size || counts.size != values.size) throw new IllegalStateException("retrieval invariant: inconsistent value page")
        values.indices.map(i => FacetValueCount(Math.toIntExact(kinds(i)), Math.toIntExact(ordinals(i)), AttributeValue(Names.text(values(i))), counts(i))).toVector
      })
    }
  }
  private def one[A](rows: Vector[A]): A = rows match {
    case Vector(row) => row
    case _ => throw new IllegalStateException("retrieval invariant: value page statement answered other than one row")
  }
}

/** A whole-call budget. Each admitted layout read, scoped id lookup and selection asks the server to limit
  * execution to the remaining time rounded up to a millisecond, subject to the engine's stricter bounds.
  * The HTTP wait retains the engine's bound (25 s in production). The subsequent floor check is separate
  * and also uses engine bounds (20 s server execution, 25 s client wait in production). Either HTTP wait
  * can outlast the remaining page time. Check the caller's time after
  * each read and after the charge callback. A failure that arrives after the caller's time is over is
  * `unavailable/deadline-exceeded`, even if the engine refused first; an earlier failure keeps its class. */
private[clickhouse] final class ValueRead(view: ReadView, budget: ValuesBudget, nanoTime: () => Long) {
  def this(view: ReadView, budget: ValuesBudget) = this(view, budget, () => System.nanoTime())

  private val started = nanoTime()
  private val admitted = budget match {
    case ValuesBudget.Unrestricted => None
    case ValuesBudget.Admitted(within, charge) =>
      RetrievalChecks(within > Duration.Zero, "invalid", "invalid retrieval values deadline")
      Some((within, charge))
  }
  def timed: Boolean = admitted.nonEmpty
  def charge: Option[Long => Unit] = admitted.map { (_, charge) => bytes => bounded(charge(bytes)) }
  private def remaining: Option[FiniteDuration] = admitted.map { (within, _) =>
    (within.toNanos - (nanoTime() - started)).nanos
  }
  private def deadline: RetrievalError = RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
  private def checkTime(): Unit = if (remaining.exists(_ <= Duration.Zero)) throw deadline

  private def bounded[A](work: => A): A = {
    checkTime()
    val result = try work catch { case NonFatal(error) => checkTime(); throw error }
    checkTime()
    result
  }

  def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = ScopeParameters.bounded(selectWithin(query)(decode))

  /** A lookup may split its input on a preflight refusal, before it has sent anything. */
  def selectWithin[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = bounded {
    val bound = remaining.map { wait =>
      if (wait <= Duration.Zero) throw deadline
      val nanos = wait.min(1.hour).toNanos
      // The server takes whole milliseconds; the monotonic check still enforces the exact caller deadline.
      ((nanos - 1L) / 1.milli.toNanos + 1L).millis
    }
    bound match {
      case None => view.select(query)(decode)
      case Some(wait) =>
        try view.select(query.copy(within = Some(wait)))(decode)
        catch {
          // Rejected before sending, not a failed query: the engine enforces its tighter configured bound.
          case error: IllegalArgumentException if Option(error.getMessage).exists(_.startsWith("requirement failed: a statement's own bound is at most the engine's bound")) =>
            checkTime()
            view.select(query)(decode)
        }
    }
  }
}
