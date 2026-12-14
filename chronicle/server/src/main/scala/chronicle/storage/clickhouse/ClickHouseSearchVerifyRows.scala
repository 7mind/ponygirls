package chronicle.storage.clickhouse

import chronicle.{SearchFill, SearchVerify}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import ponygirls.clickhouse.{ClickHouseFailure, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.{AdmissionEdge, AdmissionPage, RetrievalChecks, RetrievalError, UnavailableReason}

private[clickhouse] object ClickHouseSearchVerifyRows {
  import ChronicleKinds.*

  // The verifier inspects each source in the same borrow as its page, not in 128 further snapshots.
  private val SourcesPerRead = SearchVerify.SourcePage.min(8)
  // Match the native publication reader's physical scan envelope. Sorting encoded admission keys
  // cannot use the native key order, so even a one-fact seek is subject to this bound.
  private val ScanRows = ClickHousePublicationPiecesRows.ScanRows
  private val ScanBytes = 32L * 1024 * 1024
  private val ScanMemory = 64L * 1024 * 1024
  private val LimitCodes = Set(158, 241, 307)
  private val AdmissionSettings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$ScanMemory, read_overflow_mode='throw'"

  def source(view: ReadView, id: UUID): Option[SearchFill.Source] = {
    val key = Src.key(id)
    val live = view.get(Src.name, key).map(fromSource)
    val ended = view.get(Tombstone.name, Tombstone.key(id)).map(fromTombstone)
    if (live.nonEmpty && ended.nonEmpty) Stored.broken(Tombstone)
    live.orElse(ended)
  }

  def sources(view: ReadView, after: Option[UUID]): List[SearchFill.Source] = {
    val seek = after.map(Src.key(_))
    val live = view.range(Src.page()(seek, SourcesPerRead))
    val ended = view.range(Tombstone.page()(seek, SourcesPerRead))
    // Canonical UUID strings order the same as the native keys, including across UUID's sign bit.
    val selected = (live ++ ended).sortBy(_.key).take(SourcesPerRead)
    val duplicate = live.iterator.map(_.key).toSet.intersect(ended.iterator.map(_.key).toSet)
    selected.map { row =>
      if (duplicate(row.key)) Stored.broken(Tombstone)
      if (row.kind == Src.name) fromSource(row) else fromTombstone(row)
    }.toList
  }

  private def fromSource(row: Row): SearchFill.Source = {
    val src = SrcRow.value(row)
    SearchFill.Source(src.id, src.owner, src.key, src.head, src.tombstone, src.published.map(_.generation))
  }

  private def fromTombstone(row: Row): SearchFill.Source =
    SearchFill.Source(Stored.id(Tombstone, row.key), row.body, "", 0, true, None)

  private def encode(s: String): String = Base64.getUrlEncoder.withoutPadding().encodeToString(s.getBytes(UTF_8))
  private def decode(kind: Kind, key: String): String = {
    val raw = try new String(Base64.getUrlDecoder.decode(key), UTF_8) catch { case _: IllegalArgumentException => Stored.broken(kind) }
    if (encode(raw) != key || raw.isEmpty) Stored.broken(kind)
    if (!RetrievalChecks.idWithinBound(raw)) capacity()
    raw
  }

  private def edgeKey(edge: AdmissionEdge): String = s"${encode(edge.account)}/${encode(edge.group)}"
  val accountOrder: Ordering[String] = Ordering.String.on(encode)
  // Tuple ordering would put a shorter account first even when its '/' sorts after the next base64url byte.
  val edgeOrder: Ordering[AdmissionEdge] = Ordering.String.on(edgeKey)

  private def unescape(expr: String): String =
    s"if($expr = '%', '', replaceAll(replaceAll($expr, '%2F', '/'), '%25', '%'))"

  private def portComponent(expr: String): String = s"replaceAll(base64URLEncode($expr), '=', '')"

  private def canonical(key: String, raw: String): String =
    s"isValidUTF8($raw) AND $raw != '' AND $key = replaceAll(replaceAll($raw, '%', '%25'), '/', '%2F')"

  def enabled(view: ReadView, after: Option[String], limit: Int): Vector[String] = {
    val owner = unescape("key")
    val enabled = "JSONExtractRaw(body, 'enabled')"
    admission(view, User, portComponent(owner), s"$enabled = 'true'", s"$enabled IN ('true', 'false') AND ${canonical("key", owner)}",
      after.map(encode), limit)(decode(User, _))
  }

  def memberships(view: ReadView, after: Option[AdmissionEdge], limit: Int): Vector[AdmissionEdge] = {
    val parts = "splitByChar('/', key)"
    val ownerKey = s"$parts[2]"
    val owner = unescape(ownerKey)
    val group = s"$parts[1]"
    val valid = s"length($parts) = 2 AND ${canonical(ownerKey, owner)}"
    admission(view, Member, s"concat(${portComponent(owner)}, '/', ${portComponent(group)})", "1", valid, after.map(edgeKey), limit) { key =>
      val slash = key.indexOf('/')
      if (slash < 0) Stored.broken(Member)
      val a = decode(Member, key.take(slash))
      val g = decode(Member, key.drop(slash + 1))
      Stored.id(Member, g)
      AdmissionEdge(a, g)
    }
  }

  private def capacity(): Nothing = throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)

  // JSONEachRow framing includes the newline and reserves one escape byte for the edge separator.
  private val FactFramingBytes = """{"fact":"","clipped":0,"valid":1}""".length + 2L
  private def admission[A](view: ReadView, kind: Kind, fact: String, included: String, valid: String, after: Option[String], limit: Int)(
    read: String => A): Vector[A] = {
    RetrievalChecks(limit >= 1 && limit <= AdmissionPage.MaxLimit, "invalid", "invalid verification admission page limit")
    val seek = after.fold("")(_ => " AND fact > {after:String}")
    // Reading can't express a short authority page with continuation. Refuse the whole page rather
    // than clip it, which would let the merge certify a boundary it has not actually covered.
    val sql = s"""SELECT if(clipped, '', fact) AS fact, clipped, valid FROM
      (SELECT fact, valid, toUInt8(sum(length(fact) + $FactFramingBytes) OVER () > {room:UInt64}) AS clipped,
        row_number() OVER () AS place
        FROM (SELECT fact, valid FROM (SELECT $fact AS fact, ($included) AS included, toUInt8($valid) AS valid FROM authority)
          WHERE NOT valid OR (included$seek) ORDER BY valid, fact LIMIT {size:UInt64}))
      WHERE clipped = 0 OR place = 1 ORDER BY valid, fact$AdmissionSettings"""
    val args = List("room" -> Parameter.Whole(view.maxAnswerBytes), "size" -> Parameter.Whole(limit.toLong)) ++ after.toList.map("after" -> Parameter.Text(_))
    try view.select(SnapshotQuery(sql, List(SnapshotTable("authority", kind.name, "")), args)) { row =>
      if (row.whole("clipped") != 0L) capacity()
      if (row.whole("valid") != 1L) Stored.broken(kind)
      read(row.text("fact"))
    } catch { case e: ClickHouseFailure if e.exception.exists(LimitCodes) => capacity() }
  }
}
