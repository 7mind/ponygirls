package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, MessageContextPolicy, ReadBudget}
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotQuery}
import scala.concurrent.duration.FiniteDuration

/** What Find within a session and the context of a message read of a revision's messages (`MessageSearchReader`,
  * `ContextReader`; slice A4a of the design), for the statements of a read's unit. A message is one row of
  * `ch_messages`: its value whole, and the fold of its text beside it. So Find is one statement over the folds, which
  * the server matches (the port's rule: the fold of the literal occurs in the fold of the text; an occurrence of valid
  * UTF-8 in valid UTF-8 never begins inside a scalar), and no match straddles two stored values. The context of a
  * message is computed in its statements, by bytes: where the anchor's message is, whether the anchor cuts a scalar,
  * and where each side ends, are numbers that the server answers, whatever the message measures.
  *
  * '''A read fetches a row after its charge''' (the design's section 11, from A1). The rows that either read returns
  * (a locator; an excerpt) are measured in a statement that answers numbers alone, by the read budget's measure of the
  * row ([[measure]], which is `ReadBudget.bytes` of a string, in SQL), charged, and fetched by a last statement only
  * then. */
private[clickhouse] object Find {
  private val MessagesPlace = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Messages) + 1
  private val Table = ChronicleTables.Messages.name
  /** The rows of the revision at the positions from `from` to below `until`, and the parameters of the two. */
  private def between(held: Content.Held, from: Int, until: Int): (String, List[(String, Parameter)]) =
    (held.rows(MessagesPlace, " AND n1 < {until:Int64} AND n1 + n2 > {from:Int64}") + " AND ordinal >= {from:Int64} AND ordinal < {until:Int64}",
      held.parameters ++ List("from" -> Parameter.Whole(from.toLong), "until" -> Parameter.Whole(until.toLong)))
  /** What `ReadBudget.bytes` gives a string, as an expression over `text`: its quotes and its bytes; one more for `"`
    * and for `\`; a control below U+0020 six in all, or two when it has a short escape (U+0008, U+0009, U+000A, U+000C,
    * U+000D). ReadBudget states the rule; the contract's cases of the two reads hold this expression to it. */
  private def measure(text: String): String =
    s"(2 + length($text) + countSubstrings($text, '\"') + countSubstrings($text, '\\\\') + 5 * countMatches($text, '[\\\\x00-\\\\x1f]') - 4 * countMatches($text, '[\\\\x08\\\\x09\\\\x0a\\\\x0c\\\\x0d]'))"
  private def digits(number: String): String = s"length(toString($number))"
  /** The positions of `wanted` as a statement's parameter, and the condition that a row is at one of them. */
  private val wanted = "has(splitByChar(',', {wanted:String}), toString(ordinal))"
  private def missing: Nothing = throw DomainError("projection", "message projection missing")

  /** The first `most` messages after the position `after` whose fold contains `needle`, the fold of the literal, in
    * the order of their positions, each with what its locator row `{"messageId","position"}` costs a read: one
    * statement, which reads the folds and the ids of the revision's messages past `after` and answers two numbers a
    * message. */
  def matches(view: ReadView, held: Content.Held, needle: String, after: Int, most: Int, bound: Option[FiniteDuration]): Vector[(Int, Long)] = {
    val (rows, parameters) = between(held, after + 1, held.revision.messages)
    view.select(SnapshotQuery(s"SELECT ordinal, toUInt64(29 + ${measure("message_id")} + ${digits("ordinal")}) AS cost FROM $Table WHERE $rows AND position(fold, {needle:String}) > 0 " +
      "ORDER BY ordinal ASC LIMIT {most:UInt64}", List(held.table), parameters ++ List("needle" -> Parameter.Text(needle), "most" -> Parameter.Whole(most.toLong)), bound))(record =>
      record.whole("ordinal").toInt -> record.whole("cost"))
  }
  /** The ids of the messages at `positions`, which a read has charged: one statement. */
  def ids(view: ReadView, held: Content.Held, positions: Vector[Int], bound: Option[FiniteDuration]): Map[Int, String] = if (positions.isEmpty) Map.empty else {
    val (rows, parameters) = between(held, positions.min, positions.max + 1)
    val found = view.select(SnapshotQuery(s"SELECT ordinal, message_id FROM $Table WHERE $rows AND $wanted ORDER BY ordinal ASC LIMIT {count:UInt64}", List(held.table),
      parameters ++ List("wanted" -> Parameter.Text(positions.mkString(",")), "count" -> Parameter.Whole(positions.size.toLong + 1L)), bound))(record => record.whole("ordinal").toInt -> record.text("message_id")).toMap
    if (found.keySet != positions.toSet) missing
    found
  }

  /** Whether the text `body` may be cut at the point `p`: at its end, or before a byte that begins a scalar. */
  private def cut(p: String): String = s"($p <= length(body) AND ($p = length(body) OR bitAnd(reinterpretAsUInt8(substring(body, $p + 1, 1)), 192) != 128))"
  /** The first point at or after `raw`, among four, and the last at or before it, at which `body` may be cut: within
    * four consecutive points of well-formed text one is. Neither passes `limit`, the point the side started from. */
  private def atOrAfter(raw: String, limit: String): String = s"arrayFirst(p -> ${cut("p")}, range(toUInt64($raw), toUInt64(least($raw + 4, $limit + 1))))"
  private def atOrBefore(raw: String, limit: String): String = s"arrayFirst(p -> ${cut("p")}, arrayReverse(range(toUInt64(greatest($raw - 3, $limit)), toUInt64($raw + 1))))"
  private def texts(rows: String): String = s"(SELECT ordinal, JSONExtractString(value, 'text') AS body FROM $Table WHERE $rows ORDER BY ordinal ASC LIMIT {count:UInt64})"

  /** The anchor's message as the context of a message first reads it: where it stands, the bytes of its text, whether
    * the anchor lies in it without cutting a scalar, and where the two sides end in it. */
  final case class Anchored(position: Int, bytes: Int, valid: Boolean, start: Int, end: Int)
  /** The message of the id `anchor` names, None when the revision has none: one statement, which answers numbers. A
    * side with a budget ends at the farthest point within it at which the text may be cut; one without ends at the
    * anchor. */
  def anchored(view: ReadView, held: Content.Held, anchor: Span, before: Int, after: Int, bound: Option[FiniteDuration]): Option[Anchored] = {
    val rows = held.rows(MessagesPlace) + " AND message_id = {message:String} AND ordinal < {messages:Int64}"
    val found = view.select(SnapshotQuery("SELECT ordinal, toUInt64(length(body)) AS bytes, " + s"toUInt8(${cut("{start:Int64}")} AND ${cut("{end:Int64}")}) AS valid, " +
      s"toUInt64(${atOrAfter("greatest({start:Int64} - {before:Int64}, 0)", "{start:Int64}")}) AS started, toUInt64(${atOrBefore("least(toInt64(length(body)), {end:Int64} + {after:Int64})", "{end:Int64}")}) AS ended " +
      s"FROM ${texts(rows)}", List(held.table), held.parameters ++ List("message" -> Parameter.Text(anchor.messageId), "messages" -> Parameter.Whole(held.revision.messages.toLong), "count" -> Parameter.Whole(2L),
      "start" -> Parameter.Whole(anchor.start.toLong), "end" -> Parameter.Whole(anchor.`end`.toLong), "before" -> Parameter.Whole(before.toLong), "after" -> Parameter.Whole(after.toLong)), bound)) { record =>
      Anchored(record.whole("ordinal").toInt, Math.toIntExact(record.whole("bytes")), record.whole("valid") == 1L,
        if (before > 0) record.whole("started").toInt else anchor.start, if (after > 0) record.whole("ended").toInt else anchor.`end`)
    }
    if (found.size > 1) throw DomainError("projection", "message projection holds an id twice")
    found.headOption
  }
  /** A message beside the anchor's: the bytes of its text, and where a side that reaches it ends in it. */
  final case class Beside(position: Int, bytes: Int, outer: Int)
  /** The messages at the positions from `from` to below `until` but the one at `center`, in their order: one statement,
    * which answers numbers. A side reaches a message with what its budget (`tail` of the side before the centre,
    * `lead` of the one after it) has left once every message nearer to the centre was taken whole: the statement
    * gives each message the point at which the side ends in it then, which is the message's far edge where the side
    * takes it whole. */
  def beside(view: ReadView, held: Content.Held, center: Int, from: Int, until: Int, tail: Int, lead: Int, bound: Option[FiniteDuration]): Vector[Beside] = {
    val (rows, parameters) = between(held, from, until)
    val left = "greatest(bytes - greatest(remaining, 0), 0)"
    val right = "least(bytes, greatest(remaining, 0))"
    view.select(SnapshotQuery("SELECT ordinal, toUInt64(bytes) AS size, " + s"toUInt64(if(ordinal < {center:Int64}, ${atOrAfter(left, "bytes")}, ${atOrBefore(right, "0")})) AS outer FROM (" +
      "SELECT ordinal, body, toInt64(length(body)) AS bytes, if(ordinal < {center:Int64}, {tail:Int64}, {lead:Int64}) - " +
      "ifNull(sum(toInt64(length(body))) OVER (PARTITION BY ordinal < {center:Int64} ORDER BY abs(ordinal - {center:Int64}) ASC ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS remaining " +
      s"FROM ${texts(rows + " AND ordinal != {center:Int64}")}) ORDER BY ordinal ASC", List(held.table), parameters ++ List("center" -> Parameter.Whole(center.toLong),
      "count" -> Parameter.Whole((until - from).toLong + 1L), "tail" -> Parameter.Whole(tail.toLong), "lead" -> Parameter.Whole(lead.toLong)), bound))(record =>
      Beside(record.whole("ordinal").toInt, Math.toIntExact(record.whole("size")), record.whole("outer").toInt))
  }
  /** The excerpts `ranges` (a position with the bytes of its message's text from a start to below an end), in the
    * order of their positions: each measured as its row `{"source": {"messageId","messagePosition","start","end"},
    * "role","text"}` ([[costs]]: one statement, which answers a number an excerpt), or fetched ([[excerpts]]: one
    * statement, once the read has charged them). */
  private def ranged(held: Content.Held, ranges: List[(Int, (Int, Int))], selected: String): (String, List[(String, Parameter)]) = {
    val (rows, parameters) = between(held, ranges.head._1, ranges.last._1 + 1)
    val at = "indexOf(splitByChar(',', {wanted:String}), toString(ordinal))"
    (s"SELECT ordinal, $selected FROM (SELECT ordinal, message_id, JSONExtractString(value, 'role') AS role, toInt64(splitByChar(',', {starts:String})[$at]) AS started, " +
      s"toInt64(splitByChar(',', {ends:String})[$at]) AS ended, substring(JSONExtractString(value, 'text'), started + 1, ended - started) AS excerpt FROM $Table WHERE $rows AND $wanted " +
      "ORDER BY ordinal ASC LIMIT {count:UInt64})", parameters ++ List("wanted" -> Parameter.Text(ranges.map(_._1).mkString(",")), "starts" -> Parameter.Text(ranges.map(_._2._1).mkString(",")),
      "ends" -> Parameter.Text(ranges.map(_._2._2).mkString(",")), "count" -> Parameter.Whole(ranges.size.toLong + 1L)))
  }
  def costs(view: ReadView, held: Content.Held, ranges: List[(Int, (Int, Int))], bound: Option[FiniteDuration]): Long = {
    val (text, parameters) = ranged(held, ranges, s"toUInt64(88 + ${measure("message_id")} + ${digits("ordinal")} + ${digits("started")} + ${digits("ended")} + ${measure("role")} + ${measure("excerpt")}) AS cost")
    val found = view.select(SnapshotQuery(text, List(held.table), parameters, bound))(record => record.whole("ordinal").toInt -> record.whole("cost"))
    if (found.map(_._1) != ranges.map(_._1).toVector) missing
    found.map(_._2).foldLeft(0L)(Math.addExact)
  }
  def excerpts(view: ReadView, held: Content.Held, ranges: List[(Int, (Int, Int))], bound: Option[FiniteDuration]): List[ContextExcerpt] = {
    val (text, parameters) = ranged(held, ranges, "message_id, role, excerpt")
    val found = view.select(SnapshotQuery(text, List(held.table), parameters, bound))(record => record.whole("ordinal").toInt -> (record.text("message_id"), record.text("role"), record.text("excerpt"))).toMap
    if (found.keySet != ranges.map(_._1).toSet) missing
    ranges.map { case (position, (start, end)) => val (id, role, excerpt) = found(position); ContextExcerpt(PassageSourceSpan(id, position, start, end), role, excerpt) }
  }

  /** The context of the anchor in the revision `held` holds, as the port states it and PostgreSQL's adapter computes
    * it: the anchor's message with as many bytes of its text before and after the anchor as the sides' budgets allow,
    * cut where a scalar begins, and the messages next to it (at most four a side) where a side reaches its message's
    * edge, with or without budget left, an empty one included; a side ends at the first message it does not take
    * whole. `budget`: the read's own (`MessageContextPolicy.budget`), which the session's view was charged before.
    * What is charged here, each a row by the read budget's measure: the anchor's row (nothing when the revision has
    * no such message); for each side that goes on beside the anchor's message, the rows of the messages read there,
    * one charge a side; last, in one charge, the excerpts, before they are fetched. Three statements, or four where a
    * side goes on: the anchor's message; the messages beside it; the excerpts' costs; the excerpts. */
  def context(view: ReadView, held: Content.Held, session: UUID, selected: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget, bound: Option[FiniteDuration]): MessageContextResult = {
    def number(name: String, value: Long): (String, Json) = name -> Json.fromLong(value)
    val total = held.revision.messages
    val center = anchored(view, held, anchor, before, after, bound).getOrElse(throw DomainError("not-found", "message not found"))
    budget.admit(ReadBudget.bytes(Json.obj(number("position", center.position), number("bytes", center.bytes), number("total", total), "valid" -> Json.fromBoolean(center.valid),
      number("start", if (center.valid) center.start else 0), number("end", if (center.valid) center.end else 0))))
    Check(center.valid, "invalid", "context anchor is outside the message or cuts a Unicode scalar")
    // A side goes on beside the anchor's message when it has a budget, took the message to its edge, and a message is there.
    val tail = if (before > 0 && center.start == 0 && center.position > 0) before - anchor.start else -1
    val lead = if (after > 0 && center.end == center.bytes && center.position < total - 1) after - (center.end - anchor.`end`) else -1
    val neighbours = if (tail < 0 && lead < 0) Vector.empty[Beside] else beside(view, held, center.position,
      if (tail >= 0) math.max(0, center.position - MessageContextPolicy.maximumAdjacentMessages) else center.position + 1,
      if (lead >= 0) math.min(total, center.position + MessageContextPolicy.maximumAdjacentMessages + 1) else center.position, math.max(tail, 0), math.max(lead, 0), bound)
    val ranges = scala.collection.mutable.Map(center.position -> (center.start, center.end))
    val sizes = scala.collection.mutable.Map(center.position -> center.bytes)
    def walk(side: Vector[Beside], backwards: Boolean): Unit = {
      budget.admit(side.map(message => ReadBudget.bytes(Json.obj(number("position", message.position), number("bytes", message.bytes), number("boundary", message.outer)))).sum)
      var stopped = false
      side.foreach { message =>
        if (!stopped) {
          sizes(message.position) = message.bytes
          val at = if (backwards) message.bytes else 0
          if (message.bytes == 0 || message.outer != at) ranges(message.position) = if (backwards) (message.outer, at) else (at, message.outer)
          stopped = if (backwards) message.outer > 0 else message.outer < message.bytes
        }
      }
    }
    if (tail >= 0) walk(neighbours.filter(_.position < center.position).reverse, backwards = true)
    if (lead >= 0) walk(neighbours.filter(_.position > center.position), backwards = false)
    val taken = ranges.toList.sortBy(_._1)
    budget.admit(costs(view, held, taken, bound))
    val read = excerpts(view, held, taken, bound)
    val (first, last) = (read.head.source, read.last.source)
    val previous = if (first.start > 0 || first.messagePosition > 0) Some(Span(first.messageId, first.start, first.start)) else None
    val next = if (last.`end` < sizes(last.messagePosition) || last.messagePosition < total - 1) Some(Span(last.messageId, last.`end`, last.`end`)) else None
    MessageContextPolicy.result(MessageContextResult(session, selected, PassageSourceSpan(anchor.messageId, center.position, anchor.start, anchor.`end`), read, previous, next))
  }
}
