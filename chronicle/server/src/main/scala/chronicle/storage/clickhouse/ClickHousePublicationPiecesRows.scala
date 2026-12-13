package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, GenerationRows, PublicationPieces, Wire}
import chronicle.api.Chunk
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Columns, Parameter, ReadView, Record, RequestLimits, Row, SnapshotQuery, SnapshotTable}
import scala.util.control.NonFatal

private[clickhouse] object ClickHousePublicationPiecesRows {
  import ChronicleKinds.{Batch, GCount, LSeg, LTag, Rev}
  import PublicationPieces.*
  private val lane = GenerationRows.Kind.Piece
  val ScanRows = 65536L
  private val ScanBytes = 32L * 1024 * 1024
  private val MemoryBytes = 64L * 1024 * 1024
  private val ReplyBytes = 16L * 1024 * 1024
  private val WorkBytes = 32L * 1024 * 1024
  private val WorkStatements = 64
  val MaxPageRows = 8192
  private val LimitCodes = Set(158, 241, 307)
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$MemoryBytes, read_overflow_mode='throw'"

  def projection(): Nothing = throw DomainError("projection", "publication evidence is missing or inconsistent")
  def budget(): Nothing = throw DomainError("read-budget", "publication projection exceeds the native read envelope")
  def prove(ok: Boolean): Unit = if (!ok) projection()
  def decoded[A](read: => A): A = try read catch { case NonFatal(_) => projection() }
  def density(ok: Boolean): Unit = if (!ok) throw new NotDense
  def pageSize(n: Long): Unit = if (n > MaxPageRows) budget()
  def point[A](read: => A): A = try read catch { case _: AnswerTooLarge => budget() }

  /** A reservation, not the number of returned rows: every statement can read up to its physical guard, even for
    * one slot. Facts shares this meter across all its pages. Byte charges accumulate before each page is decoded. */
  final class Work {
    private var statements = WorkStatements
    private var bytes = WorkBytes
    def statement(): Unit = { if (statements == 0) budget(); statements -= 1 }
    def room(view: ReadView): Long = bytes.min(view.maxAnswerBytes).min(ReplyBytes)
    def retain(n: Long): Unit = { if (n < 0 || n > bytes) budget(); bytes -= n }
  }
  private def select[A](view: ReadView, work: Work, query: SnapshotQuery)(decode: Record => A): Vector[A] = {
    work.statement()
    point {
      try view.select(query.copy(text = query.text + Settings))(decode)
      catch { case e: ClickHouseFailure if e.exception.exists(LimitCodes) => budget() }
    }
  }

  // Price the entire answer before decoding any of it. Six bytes per String byte covers JSON escaping;
  // the caller includes fixed framing and the full representation of non-string arrays in weight.
  private def charged[A](view: ReadView, work: Work, q: SnapshotQuery, fields: String, order: String)(decode: Record => A): Vector[A] = {
    // A refusal is one sentinel, not a page of blank rows that could itself exhaust the wire budget.
    val query = q.copy(text = s"SELECT $fields, total, ok FROM " +
      s"(SELECT *, sum(weight) OVER () AS total, total <= {room:UInt64} AND count() OVER () <= $MaxPageRows AS ok, " +
      s"row_number() OVER () AS reply_row FROM (${q.text})) WHERE ok OR reply_row = 1 ORDER BY $order",
      parameters = q.parameters :+ ("room" -> Parameter.Whole(work.room(view))))
    var paid = false
    select(view, work, query) { r =>
      if (r.whole("ok") != 1L) budget()
      if (!paid) { work.retain(r.whole("total")); paid = true }
      decode(r)
    }
  }
  private def id(text: String): UUID = {
    val parsed = decoded(UUID.fromString(text))
    prove(parsed.toString == text); parsed
  }
  private def stage(text: String): Boolean = ClickHouseTransferSources.stageName(text)

  final case class Revision(epoch: UUID, messages: Int, binding: UUID)
  def revision(view: ReadView, work: Work, source: UUID, revision: Int): Option[Revision] = {
    val key = RevRow.key(source, revision)
    val q = SnapshotQuery("SELECT s1, n1, JSONExtractString(body,'binding') AS binding FROM held WHERE key={key:String}",
      List(SnapshotTable("held", Rev.name, key)), List("key" -> Parameter.Text(key)))
    select(view, work, q)(r => Revision(id(r.text("s1")), Math.toIntExact(r.whole("n1")), id(r.text("binding")))).headOption
  }

  final case class Interval(segment: Segment) {
    def end: Long = segment.hi._2
    def fill: FillSegment = FillSegment(segment.lo._2, Option.when(segment.hi != Points.Open)(end))
  }
  /** Select by the version's exclusive window, not by whether the old interval still happens to be open. The
    * caller's lookahead, ordered by upper bound, can observe equal ends on either side of a page boundary. */
  def intervals(view: ReadView, work: Work, gen: StoredGeneration, after: Option[Long], limit: Int): Vector[Interval] = {
    pageSize(limit.toLong)
    val version = gen.version.getOrElse(projection())
    val q = SnapshotQuery("SELECT key,s1,n1,n2,a1, 160+6*(length(key)+length(s1)+arraySum(arrayMap(x -> length(x)+8,a1))) AS weight " +
      "FROM segs WHERE n1 <= {version:Int64} AND n2 > {version:Int64}" +
      after.fold("")(_ => " AND (toInt64(a1[3]),toInt64(a1[4])) > (0,{after:Int64})") +
      " ORDER BY toInt64(a1[3]),toInt64(a1[4]),key LIMIT {size:UInt64}",
      List(SnapshotTable("segs", LSeg.name, LSeg.prefix(gen.lineage, lane.sql))),
      List("version" -> Parameter.Whole(version.toLong), "size" -> Parameter.Whole(limit.toLong)) ++ after.toList.map(a => "after" -> Parameter.Whole(a)))
    charged(view, work, q, "if(ok,key,'') AS pkey, if(ok,s1,'') AS ps1, n1,n2,if(ok,a1,[]) AS pa1", "toInt64(a1[3]),toInt64(a1[4]),key") { r =>
      val s = decoded(LSegRow.value(Row(LSeg.name, r.text("pkey"), "", Columns.empty.copy(s1 = r.text("ps1"), n1 = r.whole("n1"), n2 = r.whole("n2"), a1 = r.texts("pa1")))))
      density(s.lineage == gen.lineage && s.kind == lane && s.since <= version && s.until > version && s.lo._1 == 0 && s.lo._2 >= 0 &&
        (s.hi == Points.Open || s.hi._1 == 0 && s.hi._2 > s.lo._2) && (version != 0 || s.origin == gen.id))
      Interval(s)
    }
  }

  private final case class Member(ordinal: Int, origin: UUID, batch: String, pieceStage: String, vectorStage: String)
  private val Names = "r.ordinal AS slot, h.batch AS batch, h.origin AS origin, h.stage AS body_stage, h.second AS vector_stage"
  private val Frame = "192+6*(length(h.batch)+length(h.origin)+length(h.stage)+length(h.second))"
  private val Header = "slot, if(ok,batch,'') AS pbatch, if(ok,origin,'') AS porigin, if(ok,body_stage,'') AS pstage, if(ok,vector_stage,'') AS pvector"
  private def member(r: Record, held: Generations.Held): Member = {
    val origin = id(r.text("porigin")); val batch = r.text("pbatch")
    val prefix = BatchRow.of(held.lineage, lane, origin)
    val part = batch.stripPrefix(prefix).toIntOption.filter(_ >= 0).getOrElse(projection())
    val stageId = r.text("pstage"); val vectorId = r.text("pvector")
    prove(batch == Batch.key(held.lineage, lane.sql, origin, part) && held.origin.forall(_ == origin) && stage(stageId) && stage(vectorId))
    val n = r.whole("slot"); density(n >= 0 && n.isValidInt)
    Member(n.toInt, origin, batch, stageId, vectorId)
  }

  def pastEnd(view: ReadView, work: Work, held: Generations.Held, count: Int): Unit = {
    val q = held.query("r.ordinal AS slot", (0, count.toLong), Points.Open, 1L, "slot")
    density(select(view, work, q)(_.whole("slot")).isEmpty)
  }

  /** Authenticate the flat directory separately from the owner/source filter on its staged rows: two batches
    * cannot claim one slot even if one of them points to a different source's stage and joins to no row. */
  def flatDirectory(view: ReadView, work: Work, held: Generations.Held, count: Int): Unit = {
    val prefix = BatchRow.of(held.lineage, lane, held.origin.getOrElse(projection()))
    val q = SnapshotQuery("SELECT key,body,s1,s2,a1,a2, 192+6*(length(key)+length(body)+length(s1)+length(s2)+" +
      "arraySum(arrayMap(x -> length(x)+8,a1))+arraySum(arrayMap(x -> length(x)+8,a2))) AS weight FROM parts " +
      s"ORDER BY key LIMIT ${MaxPageRows + 1}", List(SnapshotTable("parts", Batch.name, prefix)), Nil)
    val rows = charged(view, work, q, "if(ok,key,'') AS pkey,if(ok,body,'') AS pbody,if(ok,s1,'') AS ps1,if(ok,s2,'') AS ps2," +
      "if(ok,a1,[]) AS pa1,if(ok,a2,[]) AS pa2", "key") { r =>
      val entry = Row(Batch.name, r.text("pkey"), r.text("pbody"), Columns.empty.copy(s1 = r.text("ps1"), s2 = r.text("ps2"), a1 = r.texts("pa1"), a2 = r.texts("pa2")))
      val b = decoded(BatchRow.value(entry))
      prove(BatchRow.row(b) == entry && b.lineage == held.lineage && held.origin.contains(b.origin) && b.kind == lane && stage(b.stage) && stage(b.second))
      b
    }
    density(rows.map(_.stage).distinct.size == rows.size && rows.map(_.second).distinct.size == rows.size)
    var next = 0L
    rows.sortBy(_.lo._2).foreach { b =>
      density(b.lo == ((0, next)) && b.hi._1 == 0 && b.hi._2 > next && b.hi._2 <= count && b.rows == b.hi._2 - next)
      next = b.hi._2
    }
    density(next == count)
  }
  def flatDensity(view: ReadView, work: Work, held: Generations.Held, count: Int): Unit = {
    flatDirectory(view, work, held, count)
    val q = held.query("r.ordinal AS slot", (0, 0L), Points.Open, count.toLong + 1L, "slot")
    val proof = q.copy(text = s"SELECT count() AS n, uniqExact(slot) AS distinct_slots, max(slot) AS tail FROM (${q.text})")
    density(select(view, work, proof) { r =>
      r.whole("n") == count.toLong && r.whole("distinct_slots") == count.toLong && (count == 0 || r.whole("tail") == count - 1L)
    } == Vector(true))
  }

  /** Prove coverage in the directory, even if a stage named there won't match this owner/source. Each claim
    * is clipped to its batch, its active segment, and the requested window on major zero. After sorting, every
    * lower bound must equal the preceding upper bound (or the window start for the first claim). */
  private def claimProof(held: Generations.Held): String = {
    val clipped = "SELECT greatest({fo:Int64}, if(pm1 < 0,{fo:Int64},po1), if(sm1 < 0,{fo:Int64},so1)) AS lo, " +
      "least({uo:Int64}, if(pm2 > 0,{uo:Int64},po2), if(sm2 > 0,{uo:Int64},so2)) AS hi " +
      s"FROM (${held.projectionEntries}) WHERE pm1 <= 0 AND sm1 <= 0 AND pm2 >= 0 AND sm2 >= 0"
    "SELECT toUInt8(countIf(lo != prior_end) = 0 AND max(hi) = {uo:Int64}) AS membership_ok FROM " +
      "(SELECT lo,hi,lagInFrame(hi,1,{fo:Int64}) OVER (ORDER BY lo,hi ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS prior_end " +
      s"FROM ($clipped) WHERE lo < hi)"
  }

  /** Keep duplicate evidence until the ordered density checks. A flat batch alone doesn't prove a historical
    * search row; a native published run names both stages and the logical ordinal used by legacy ranking. */
  def pieces(view: ReadView, work: Work, held: Generations.Held, width: Int, range: Range, staged: Boolean, runs: Vector[PieceRun]): Vector[Piece] = {
    val from = (0, range.first.toLong); val until = (0, range.end.toLong); val rows = range.count.toLong + 1L
    pageSize(rows)
    val q = held.query(s"$Names, r.value AS payload, $Frame+6*length(r.value) AS weight", from, until, rows, "slot")
    val checked = q.copy(text = s"SELECT projected.*, admission.membership_ok AS membership_ok FROM (${q.text}) AS projected " +
      s"CROSS JOIN (${claimProof(held)}) AS admission")
    val chunks = charged(view, work, checked, s"$Header, membership_ok, if(ok,payload,'') AS ppayload", "slot") { r =>
      density(r.whole("membership_ok") == 1L)
      val m = member(r, held); val chunk = decoded(Wire.decode(Chunk.codecJson, Wire.parse(r.text("ppayload"))))
      prove(chunk.sessionId == held.source)
      m -> chunk
    }
    density(chunks.iterator.map(_._1.ordinal).sameElements(range.first until range.end))
    val vectors = held.query(s"$Names, arrayMap(x -> reinterpretAsUInt32(x),r.embedding) AS bits, $Frame+11*length(r.embedding) AS weight",
      from, until, rows, "slot", vectors = Some(ChronicleTables.vectors(width)))
    val embedded = charged(view, work, vectors, s"$Header, if(ok,bits,[]) AS pbits", "slot") { r =>
      val bits = r.wholes("pbits")
      prove(bits.size == width && bits.forall(n => n >= 0L && n <= 0xffffffffL))
      member(r, held) -> VectorBits.Piece(bits.map(_.toInt))
    }.iterator.buffered
    val ranking = runs.iterator.buffered
    val result = chunks.map { (m, chunk) =>
      val vector = if (embedded.hasNext && embedded.head._1.ordinal <= m.ordinal) {
        val (expected, bits) = embedded.next(); density(expected == m); bits
      } else VectorBits.Absent
      while (ranking.hasNext && ranking.head.hi <= m.ordinal) ranking.next()
      val rank = staged || ranking.hasNext && { val r = ranking.head; r.stage == m.pieceStage && r.vectors == m.vectorStage && r.lo <= m.ordinal && m.ordinal < r.hi }
      piece(m.ordinal, m.origin, m.ordinal, Option.when(rank)(m.ordinal), chunk, vector)
    }
    density(!embedded.hasNext && result.map(_.id).distinct.size == result.size)
    result
  }

  /** Counts are digest-keyed; each call pays for the prefix, not merely the number of tags that happen to leave it.
    * Byte ordering of well-formed UTF-8 is Unicode scalar ordering. Keeping the signed delta in the union, even
    * when the sum is zero, preserves the continuation through a page containing only removals. */
  def tags(view: ReadView, work: Work, lineage: Option[(UUID, Int)], delta: Option[(UUID, Int)], count: Int,
    after: Option[String], limit: Int): TagPage = {
    // The extra row lets charged distinguish an oversized answer from an exhausted page at the ceiling.
    val look = (limit.toLong + 1L).min(MaxPageRows.toLong + 1L)
    def cursor(tag: String): Unit = {
      Check(UTF_8.newEncoder().canEncode(tag), "invalid", "invalid publication tag cursor")
      // Each UTF-8 byte is at most two escaped bytes, and those at most three URI bytes each.
      if (6L * tag.getBytes(UTF_8).length > RequestLimits.server.valueBytes) budget()
    }
    after.foreach(cursor)
    val tables = lineage.toList.map((id, _) => SnapshotTable("parent_tags", LTag.name, LTag.prefix(id))) ++
      delta.toList.map((id, _) => SnapshotTable("delta_tags", GCount.name, GCount.prefix(id)))
    prove(tables.nonEmpty)
    def input(table: SnapshotTable, id: UUID, parent: Boolean, bound: Int): String = {
      val sign = if (parent) s"n1 > 0 AND n1 <= $bound" else s"n1 != 0 AND n1 >= -$bound AND n1 <= $count"
      s"SELECT s1 AS tag, n1 AS n, toUInt8(${if (parent) 1 else 0}) AS base, " +
        s"toUInt8(($sign) AND isValidUTF8(s1) AND key = concat('$id/',lower(hex(SHA256(s1))))) AS input_valid FROM ${table.name}"
    }
    val inputs = (lineage.toList.map((id, n) => input(tables.head, id, true, n)) ++ delta.toList.map((id, n) => input(tables.last, id, false, n))).mkString(" UNION ALL ")
    val seek = after.fold("")(_ => " AND tag > {after:String}")
    val q = SnapshotQuery("SELECT tag, living, valid, 96+6*length(tag) AS weight FROM (" +
      s"SELECT tag, sum(toInt128(n)) AS living, min(input_valid)=1 AND count()<=2 AND sum(base)<=1 AND count()-sum(base)<=1 " +
      s"AND living >= 0 AND living <= $count AS valid FROM ($inputs) GROUP BY tag) " +
      s"WHERE (1=1$seek) OR NOT valid ORDER BY valid ASC,tag ASC LIMIT $look", tables,
      after.toList.map(a => "after" -> Parameter.Text(a)))
    val keys = charged(view, work, q, "if(ok,tag,'') AS ptag, living,valid", "valid ASC,tag ASC") { r =>
      prove(r.whole("valid") == 1L)
      r.text("ptag") -> (r.whole("living") > 0L)
    }
    val page = tagPage(keys, limit)
    page.next.foreach(cursor)
    page
  }
}
