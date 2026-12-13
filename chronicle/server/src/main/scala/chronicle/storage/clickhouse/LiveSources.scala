package chronicle.storage.clickhouse

import chronicle.DomainError
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import ponygirls.clickhouse.{ClickHouseFailure, Parameter, ReadLimits, ReadView, Record, RequestLimits, SnapshotQuery, SnapshotTable, WriteView}
import scala.concurrent.duration.FiniteDuration

/** A source's admission is its live head: Src by id, SrcBy by owner. Ingest and purge change the two in one
  * block. Direct content/claim access already starts at Src. At the unit boundary, every statement over a
  * dependent index sees only rows with a live head, before its predicates, ordering, counts and limits. Neither
  * the permanent ingest tombstones nor the erasure queue participate in this relation. */
private[clickhouse] object LiveSources {
  import ChronicleKinds.*

  def reading(view: ReadView): ReadView = new Reading(view)
  def writing(view: WriteView): WriteView = new Writing(view)

  private val QueueKeys = 10000
  private val ScanRows = 65536L
  private val ScanBytes = 32L * 1024 * 1024
  private val ScanMemory = 64L * 1024 * 1024
  private val ReplyBytes = 4L * 1024 * 1024
  private val MaxProbes = 64
  private val PrefixTables = 4
  private val SourceIdBytes = 36 // A canonical UUID, including its dashes.
  private val FieldBytes = 96L // A parameter's wire name and separators, besides its value.
  private val ReplyRowBytes = 128L // JSONEachRow fields, framing and numeric fields, besides the keys' text.
  private val Headroom = 2L * RequestLimits.server.valueBytes // Query text (with writer overlays) and engine fields.
  private val RequestBytes = RequestLimits.server.lineBytes - Headroom
  private val ProbeBytes = RequestBytes / 2L
  private val ProofBytes = 640L * 1024
  private val LimitCodes = Set(158, 241, 307)
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$ScanMemory, read_overflow_mode='throw'"

  private def budget(): Nothing = throw DomainError("read-budget", "unfinished queue exceeds its live-source preflight envelope")
  private def bounded[A](view: ReadView, query: SnapshotQuery)(decode: Record => A): Vector[A] = {
    try view.select(query.copy(text = query.text + Settings))(decode)
    catch { case e: ClickHouseFailure if e.exception.exists(LimitCodes) => budget() }
  }
  // The client doubles each of these characters using a backslash escape before URL encoding.
  private def wireSize(value: String): Long = URLEncoder.encode(value, UTF_8).length.toLong +
    3L * value.count(c => c == '\\' || c == '\n' || c == '\t' || c == '\r' || c == '\u0000')
  private def field(size: Long): Long = {
    if (size > RequestLimits.server.valueBytes) budget()
    size + FieldBytes
  }
  private def admitRequest(query: SnapshotQuery): Unit = {
    val values = query.parameters.iterator.map((_, value) => value match {
      case Parameter.Text(text) => field(wireSize(text))
      case Parameter.Whole(n) => field(n.toString.length.toLong)
    }) ++ query.tables.iterator.flatMap(t => (t.kind :: t.prefix :: t.also).iterator.map(s => field(wireSize(s))))
    if (values.sum > RequestBytes) budget()
  }

  private def census(view: ReadView, table: SnapshotTable, predicate: String, parameters: List[(String, Parameter)], within: Option[FiniteDuration]): Vector[String] = {
    // The limit is a lookahead, never a partial census. A too-wide answer is reduced to one typed sentinel
    // before being sent, so a transport error cannot masquerade as an empty queue.
    val query = SnapshotQuery(s"""SELECT /* JobQ census */ if(ok, queue_owner, '') AS owner, if(ok, queue_source, '') AS source, toUInt8(ok) AS admitted
      FROM (SELECT queue_owner, queue_source,
        count() OVER () <= $QueueKeys AND sum($ReplyRowBytes + ${ReadLimits.AnswerShare} * (length(queue_owner) + length(queue_source))) OVER () <= {queue_reply:UInt64} AS ok,
        row_number() OVER () AS place
        FROM (SELECT s1 AS queue_owner, a1[1] AS queue_source FROM ${table.name} WHERE $predicate
          GROUP BY queue_owner, queue_source LIMIT ${QueueKeys + 1}))
      WHERE ok OR place = 1""", List(table), parameters :+ ("queue_reply" -> Parameter.Whole(view.maxAnswerBytes.min(ReplyBytes))), within)
    admitRequest(query)
    bounded(view, query) { row =>
      if (row.whole("admitted") == 0L) budget()
      SrcBy.key(row.text("owner"), Stored.id(JobQ, row.text("source")))
    }
  }

  private def probe(view: ReadView, keys: Vector[String], within: Option[FiniteDuration]): Vector[(String, Long)] = {
    val batches = Vector.newBuilder[List[String]]
    val reply = view.maxAnswerBytes.min(ReplyBytes)
    var current = List.empty[String]
    var count = 0
    var requestBytes = 0L
    var answerBytes = 0L
    def emit(): Unit = {
      batches += current.reverse
      current = Nil; count = 0; requestBytes = 0L; answerBytes = 0L
    }
    keys.sorted.foreach { key =>
      val request = field(wireSize(key))
      val answer = ReplyRowBytes + ReadLimits.AnswerShare.toLong * key.getBytes(UTF_8).length
      if (request > ProbeBytes || answer > reply) budget()
      if (count == PrefixTables * SnapshotTable.MaxPrefixes || requestBytes + request > ProbeBytes || answerBytes + answer > reply) emit()
      current = key :: current; count += 1; requestBytes += request; answerBytes += answer
    }
    if (current.nonEmpty) emit()
    val planned = batches.result()
    if (planned.size > MaxProbes) budget()
    planned.flatMap { keys =>
      val tables = keys.grouped(SnapshotTable.MaxPrefixes).zipWithIndex.map((batch, index) => SnapshotTable.under(s"queue_probe_$index", SrcBy.name, batch)).toList
      // A prefix is already a full, canonical key. The length check excludes any extension of it, so there is at
      // most one reply per prefix. SnapshotTable expands to primary-key conditions, not a filter after the scan.
      val select = tables.map(t => s"SELECT key, n1 FROM ${t.name} WHERE length(key) = position(key, '/') + $SourceIdBytes").mkString(" UNION ALL ")
      bounded(view, SnapshotQuery(s"SELECT /* JobQ heads */ key, n1 FROM ($select)", tables, Nil, within))(row => row.text("key") -> row.whole("n1"))
    }
  }

  private def proof(heads: Vector[(String, Long)]): Vector[String] = {
    val parameters = Vector.newBuilder[String]
    val word = new StringBuilder
    val base64 = Base64.getUrlEncoder
    var total = 0L
    var bytes = 0L
    heads.foreach { (key, revision) =>
      val encoded = s"${base64.encodeToString(key.getBytes(UTF_8))}:$revision"
      val cost = wireSize(encoded) + 3L // Reserve a URL-escaped separator even for the first entry.
      total += cost
      if (total > ProofBytes || cost > RequestLimits.server.valueBytes) budget()
      if (bytes + cost > RequestLimits.server.valueBytes) { parameters += word.toString; word.clear(); bytes = 0L }
      if (word.nonEmpty) word.append(',')
      word.append(encoded); bytes += cost
    }
    if (word.nonEmpty) parameters += word.toString
    parameters.result()
  }

  private def queue(view: ReadView, table: SnapshotTable, predicate: String, parameters: List[(String, Parameter)], within: Option[FiniteDuration]): Queue =
    new Queue(view, table, proof(probe(view, census(view, table, predicate, parameters, within), within)))

  /** A claim reads and repairs against one admitted relation, before making any changes to its overlay. A writer
    * captures it again at its own head. Generic queue consumers capture from the overlay of each statement. */
  def capture(view: ReadView, table: SnapshotTable, predicate: String, parameters: List[(String, Parameter)]): Queue = view match {
    case wrapped: Reading => queue(wrapped.inner, table, predicate, parameters, None)
    case raw => queue(raw, table, predicate, parameters, None)
  }

  final class Queue private[LiveSources] (inner: ReadView, val table: SnapshotTable, values: Vector[String]) {
    private[LiveSources] def guard(raw: SnapshotTable, index: Int): Guard = {
      val heads = s"ch_queue_heads_$index"
      val parameters = values.zipWithIndex.map((value, part) => s"ch_queue_proof_${index}_$part" -> Parameter.Text(value)).toList
      val rows = if (parameters.isEmpty) "SELECT '' AS head_key, toInt64(0) AS live_head WHERE 0" else {
        val words = parameters.map((name, _) => s"splitByChar(',', {$name:String})")
        val entries = if (words.size == 1) words.head else words.mkString("arrayConcat(", ", ", ")")
        s"SELECT base64URLDecode(fields[1]) AS head_key, toInt64(fields[2]) AS live_head FROM " +
          s"(SELECT splitByChar(':', arrayJoin($entries)) AS fields)"
      }
      val key = "concat(if(q.s1 = '', '%', replaceAll(replaceAll(q.s1, '%', '%25'), '/', '%2F')), '/', q.a1[1])"
      val expression = s"$heads AS ($rows), ${table.name} AS (SELECT q.*, h.live_head AS live_head FROM ${raw.name} AS q " +
        s"ALL INNER JOIN $heads AS h ON $key = h.head_key)"
      Guard(table.name, List(raw), expression, parameters)
    }
    def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = {
      require(query.tables.filter(_.kind == JobQ.name) == List(table), "a captured queue serves its own table")
      inner.select(admitted(inner, query, Some(this)))(decode)
    }
  }

  private def sourceColumn(table: SnapshotTable): Option[String] = table.kind match {
    case JobBy.name => Some("s2")
    case Pub.name | PubTag.name | Producer.name => Some("substring(key, -36)")
    case SGen.name => Some("s1")
    case Retire.name => Some("substring(key, 1, 36)")
    case _ => None
  }

  private final case class Guard(name: String, tables: List[SnapshotTable], expression: String, parameters: List[(String, Parameter)])

  private def admitted(inner: ReadView, query: SnapshotQuery, captured: Option[Queue]): SnapshotQuery = {
    val guarded = query.tables.zipWithIndex.flatMap { (table, index) =>
      val raw = s"ch_purge_index_$index"
      val rawTable = table.copy(name = raw)
      if (table.kind == JobQ.name) {
        val live = captured.filter(_.table == table).getOrElse(queue(inner, table, "1", Nil, query.within))
        Some(live.guard(rawTable, index))
      } else sourceColumn(table).map { source =>
        val heads = s"ch_purge_heads_$index"
        val prefixes = table.prefix :: table.also
        val (live, ids) = table.kind match {
          case SGen.name => SnapshotTable(heads, Src.name, "") -> "key"
          case Retire.name => SnapshotTable.under(heads, Src.name, prefixes.map(_.takeWhile(_ != '/')).distinct) -> "key"
          case _ =>
            val owners = prefixes.map(key => if (key.isEmpty) "" else key.takeWhile(_ != '/') + "/").distinct
            SnapshotTable.under(heads, SrcBy.name, if (owners.contains("")) List("") else owners) -> "substring(key, -36)"
        }
        val expression = s"${table.name} AS (SELECT * FROM $raw WHERE $source IN (SELECT $ids FROM $heads))"
        Guard(table.name, List(rawTable, live), expression, Nil)
      }
    }
    if (guarded.isEmpty) query else {
      val tables = query.tables.filterNot(table => guarded.exists(_.name == table.name)) ++ guarded.flatMap(_.tables)
      val bound = query.copy(text = s"SELECT * FROM (WITH ${guarded.map(_.expression).mkString(", ")} ${query.text})", tables = tables,
        parameters = query.parameters ++ guarded.flatMap(_.parameters))
      if (query.tables.exists(_.kind == JobQ.name)) admitRequest(bound)
      bound
    }
  }

  private class Reading(val inner: ReadView) extends ReadView {
    export inner.{get, getAll, head, maxAnswerBytes, range, staged, stamp}
    def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = inner.select(admitted(inner, query, None))(decode)
  }
  private final class Writing(inner: WriteView) extends Reading(inner) with WriteView {
    export inner.{attempt, delete, put, record, relyOnLease, staging, unitLimits}
  }
}
