package ponygirls.retrieval.clickhouse

import io.circe.Decoder
import ponygirls.clickhouse.{ClickHouseFailure, Columns, Parameter, ReadLimits, ReadView, Record, Row, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.*
import scala.util.control.NonFatal

/** The exact-token physical range pages of an installed Manifest stage, in strict physical order: evidence for a
  * caller that proves the stage's ranges form a partition, not a verdict of its own. The head seek
  * (`manifestRecords`) and [[ClickHouseManifestReverse.probeRangeEnd]] answer one head or the first range at or
  * beyond the declared count; neither enumerates the ranges, so a start strictly inside the count, a missing
  * interior range or a second row beyond the count was invisible to them.
  *
  * Pass a view of the caller's own unit (`ReadView`, with its overlay) and the Manifest index bound to the namespace.
  * Nothing here opens a store, takes a fence, writes or authorizes anything; a cursor is no lock and no snapshot.
  *
  * Pages. `after` is exclusive. A page lists every stored range key above it, up to the request's rows, as actually
  * stored: first slot, slot count and offset in the part, not clipped to the declared count, not resolved to slots
  * and with no row left out. The only proof of the end is a successful EMPTY page: follow the last range's position
  * even after a short page. A stage that declares no pieces has an empty first page, and a row at or beyond the count
  * is listed like any other. Ranges must be contiguous from slot 0 to the head's count with no overlap for the caller
  * to accept the stage; a gap, an overlap and a surplus are told by the first slots and counts it receives.
  *
  * Binding. Every call rebinds, an empty page and a resumed one too: the Manifest rule and layout of the namespace,
  * then the head of the source, the live incarnation, the whole current pin, the exact stage token, the installed
  * version record and the sealed stage with the head's count and digest. A position belongs to its exact token and
  * to the head it was read under.
  *
  * Refusals, by type and never by an empty page. `invalid`: a request that no store state changes (bounds, token,
  * a position of another token or namespace). `conflict`: the token is no longer the current installation of its
  * source, or the head changed since the position was read. `unavailable` with [[UnavailableReason.Incomplete]]: the
  * stored evidence is malformed or its rows disagree (a key that is not the canonical key of its first slot, a root,
  * count or offset that disagree with the key, a stage, version or head that do not name each other).
  * [[UnavailableReason.CapacityExceeded]]: more than the rows, reply bytes or scan work one call may use, refused
  * whole. [[UnavailableReason.DeadlineExceeded]]: the caller's deadline passed.
  *
  * Work. A call sends the rule binding (two more statements for a namespace that is not yet bound), one point read
  * each of the head, the life, the version and the stage, and one page statement. Each reads every version of its
  * kind under its key prefix, whatever its answer holds: the point reads under the exact key they name, the page under
  * the stage's range prefix ([[prefix]]). A position does NOT narrow the page statement: the key predicate above it
  * is applied to the rows the prefix read already produced, so every page of a stage reads the whole prefix. Each
  * statement is guarded at [[Bounds.physicalRows]] rows and [[Bounds.physicalBytes]] bytes read by the server and is
  * refused whole beyond: a stage whose range rows, with their older versions, are more than that is not enumerable
  * here. The replies of one call share the request's bytes, which also bound the rows kept. */
object ClickHouseManifestRangeEvidence {
  import ManifestRows.*
  import ManifestWire.*
  import ManifestWire.given

  /** `rows` at most [[MaxPageRows]], `bytes` at most [[MaxPageBytes]] for every reply of the call together (a
    * row costs the engine's measure: 512 bytes and its text). */
  final case class PageRequest(rows: Int, bytes: Long, deadline: ReadDeadline = ReadDeadline.StoreDefault)
  /** Where a page ended. It belongs to its exact stage token and to the head it was read under. */
  final class RangePosition private[ClickHouseManifestRangeEvidence] (
      private[ClickHouseManifestRangeEvidence] val token: StageToken,
      private[ClickHouseManifestRangeEvidence] val head: ManifestHead,
      private[ClickHouseManifestRangeEvidence] val key: String)
  /** A stored range row: its first slot (also its key), its slot count and the offset of its first piece in its
    * part, as stored. */
  final case class StoredRange(first: Int, count: Int, offset: Int, position: RangePosition) {
    /** The first slot not held by this range. */
    def end: Int = first + count
  }
  final case class RangePage(head: ManifestHead, ranges: Vector[StoredRange]) {
    /** An empty page is the only end. */
    def end: Boolean = ranges.isEmpty
    def next: Option[RangePosition] = ranges.lastOption.map(_.position)
  }
  /** The work one statement may do at the server and the replies one call may take. */
  final case class Bounds(physicalRows: Int, physicalBytes: Long)

  val MaxPageRows = 1024
  val MaxPageBytes = 2L * 1024 * 1024
  private[clickhouse] val Production = Bounds(65536, 32L * 1024 * 1024)
  private val MaxMemoryBytes = 96L * 1024 * 1024
  private val ArrayItemFraming = 16L
  private val ReadLimitCodes = Set(158, 241, 307) // TOO_MANY_ROWS, MEMORY_LIMIT_EXCEEDED, TOO_MANY_BYTES

  def ranges(view: ReadView, index: ClickHouseRetrieval, token: StageToken, after: Option[RangePosition], request: PageRequest): RangePage =
    ranges(view, index, token, after, request, Production)

  private[clickhouse] def ranges(view: ReadView, index: ClickHouseRetrieval, token: StageToken, after: Option[RangePosition],
      request: PageRequest, bounds: Bounds): RangePage = new Evidence(view, index, request, bounds).page(token, after)

  /** The key prefix every statement for the ranges of `token` reads under. */
  private[clickhouse] def prefix(view: ReadView, index: ClickHouseRetrieval, stageToken: StageToken): String =
    new Addresses(index, view).rangePrefix(stageToken)

  private final class Addresses(index: ClickHouseRetrieval, view: ReadView) extends ManifestState(index, view) {
    def rangePrefix(t: StageToken): String = idPrefix(t)
  }

  private final class Evidence(view: ReadView, index: ClickHouseRetrieval, request: PageRequest, bounds: Bounds)
      extends ManifestState(index, view) {
    check(index.manifest, "config", "range evidence requires a Manifest namespace")
    check(request.rows >= 1 && request.bytes > 0L, "invalid", "invalid Manifest range page bound")
    requireRoom(request.rows <= MaxPageRows && request.bytes <= MaxPageBytes)
    private val read = new RankRead(view, request.deadline, index.rankReadLimits)
    private val guard = s"SETTINGS max_threads=1, max_rows_to_read=${bounds.physicalRows}, max_bytes_to_read=${bounds.physicalBytes}, " +
      s"max_memory_usage=$MaxMemoryBytes, read_overflow_mode='throw'"
    requireRoom(view.maxAnswerBytes >= BlockRowOverhead)
    private var left = request.bytes.min(ReadLimits.of(view.maxAnswerBytes).answerBytes)

    private def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] =
      try read.select(query.copy(text = s"${query.text} $guard"))(decode)
      catch { case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes.contains) => capacity() }

    /** The rows of `kind` under `prefix` that satisfy `predicate`, in key order, at most `limit`. Rows beyond the
      * reply bytes that are left never send their variable columns and refuse the call. */
    private def rows(kind: String, address: String, predicate: String, params: List[(String, Parameter)], limit: Int): Vector[Row] = {
      val weight = s"$BlockRowOverhead + ${kind.length} + length(key) + length(body) + length(s1) + length(s2) + " +
        s"arraySum(arrayMap(x -> length(x) + $ArrayItemFraming, a1)) + arraySum(arrayMap(x -> length(x) + $ArrayItemFraming, a2))"
      val sql = s"""SELECT toUInt8(used <= {budget:UInt64}) AS included, used,
        |  if(included, key, '') AS address, if(included, body, '') AS document,
        |  if(included, s1, '') AS text1, if(included, s2, '') AS text2,
        |  n1, n2, t1, if(included, a1, []) AS texts1, if(included, a2, []) AS texts2
        |FROM (SELECT *, sum(weight) OVER (ORDER BY key ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS used
        |  FROM (SELECT *, $weight AS weight FROM facts $predicate ORDER BY key LIMIT $limit))
        |ORDER BY key""".stripMargin
      val query = SnapshotQuery(sql, List(SnapshotTable("facts", kind, address)), ("budget" -> Parameter.Whole(left)) :: params)
      val found = select(query) { r =>
        val row = Option.when(r.whole("included") == 1L)(Row(kind, r.text("address"), r.text("document"),
          Columns(r.text("text1"), r.text("text2"), r.whole("n1"), r.whole("n2"), r.whole("t1"), r.texts("texts1"), r.texts("texts2"))))
        row -> r.whole("used")
      }
      evidence(found.size <= limit)
      requireRoom(found.forall(_._1.nonEmpty))
      left -= found.lastOption.fold(0L)(_._2)
      found.flatMap(_._1)
    }

    private def evidence(ok: Boolean): Unit = if (!ok) incomplete()
    private def field[A: Decoder](row: Row, name: String): A = try get[A](row, name) catch { case NonFatal(_) => incomplete() }
    private def validRowIdentity(value: String): Boolean =
      value.nonEmpty && value.length <= IdentityBytes && bytes(value) <= IdentityBytes && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(value)
    private def point(kind: String, address: String): Option[Row] = {
      val found = rows(kind, address, "WHERE key = {address:String}", List("address" -> Parameter.Text(address)), 1)
      evidence(found.forall(_.key == address))
      found.headOption
    }
    private def lifeOf(row: Row): Incarnation = {
      val c = row.columns
      evidence(c.n1 >= 0L && (c.n2 == 0L || c.n2 == 1L) && row.body.isEmpty && c == Columns.empty.copy(n1 = c.n1, n2 = c.n2))
      Incarnation(c.n1, c.n2 == 1L)
    }

    private def bind(): Unit = {
      val statements = index.statements
      def absent(query: SnapshotQuery): Boolean = select(query)(_.whole("found")) match {
        case Vector(0L) => true
        case Vector(1L) => false
        case _ => incomplete()
      }
      select(statements.ruleBinding)(_.whole("compatible")) match {
        case Vector(1L) => ()
        case Vector(0L) => check(false, "config", "incompatible Manifest lexical rule or layout")
        case Vector() =>
          check(absent(statements.hasLayout), "config", ClickHouseRetrieval.OtherLayout)
          check(absent(statements.hasUnmarkedData), "config", "Manifest namespace has data without a lexical binding")
        case _ => incomplete()
      }
    }

    /** The head, the live fence, the installed version record and the sealed stage must name one installation. */
    private def installation(t: StageToken): ManifestHead = {
      def conflict(): Nothing = throw RetrievalError("conflict", "manifest pin is not current")
      val address = key(t.source)
      val held = point(Head, address).getOrElse(conflict())
      val current = field[ManifestHead](held, "head")
      val stored = field[StageToken](held, "token")
      val life = field[Incarnation](held, "incarnation")
      val count = field[Int](held, "count")
      val digest = field[String](held, "digest")
      evidence(field[String](held, "source") == t.source && life.live && life.epoch >= 0L && validRowIdentity(current.pin.version) &&
        validRowIdentity(current.metadataRevision) && stored.namespace == index.namespace && stored.source == t.source &&
        stored.incarnation == life && stored.version == current.pin.version && stored.id == current.pin.id && validRowIdentity(stored.id) &&
        field[String](held, "version") == stored.version && field[String](held, "id") == stored.id &&
        field[String](held, "generation") == stored.id && count >= 0 && count <= RetrievalUnit.MaxManifestPieces)
      evidence(point(Life, address).map(lifeOf).contains(life))
      if (stored != t) conflict()
      val version = point(Version, versionKey(t.source, life, t.version)).getOrElse(incomplete())
      evidence(field[StageToken](version, "latest") == t && field[Boolean](version, "installed"))
      val stage = point(Stage, stageKey(t)).getOrElse(incomplete())
      val spec = field[StageSpec](stage, "spec")
      evidence(!isRetired(stage) && field[StageToken](stage, "token") == t && field[Boolean](stage, "sealed") &&
        spec.source == t.source && spec.incarnation == life && spec.version == t.version && spec.chunkCount == count &&
        spec.contentDigest == digest && field[Option[StageProgress]](stage, "checked").contains(StageProgress(count, digest)))
      current
    }

    private def stored(row: Row, t: StageToken, previous: Option[String]): (Int, Int, Int) = {
      val c = row.columns
      evidence(c.n1 >= 0L && c.n1 <= Int.MaxValue && row.key == rangeKey(t, c.n1.toInt) && previous.forall(_ < row.key))
      evidence(c.n2 > 0L && c.n2 <= PartPieces && c.n1 + c.n2 <= Int.MaxValue && c.t1 == 0L && c.a1.isEmpty && c.a2.isEmpty && validRowIdentity(c.s1))
      evidence(field[String](row, "root") == t.id && field[String](row, "originSource").nonEmpty)
      val offset = field[Int](row, "partFirst")
      evidence(offset >= 0 && offset.toLong + c.n2 <= PartPieces)
      (c.n1.toInt, c.n2.toInt, offset)
    }

    def page(t: StageToken, after: Option[RangePosition]): RangePage = {
      token(t)
      check(after.forall(_.token == t), "invalid", "range position belongs to another stage token")
      read.run {
        bind()
        val head = installation(t)
        check(after.forall(_.head == head), "conflict", "manifest head changed since the range position was read")
        val seek = after.fold("")(_ => "WHERE key > {after:String}")
        var previous = after.map(_.key)
        val found = rows(Range, idPrefix(t), seek, after.toList.map(p => "after" -> Parameter.Text(p.key)), request.rows).map { row =>
          val (first, count, offset) = stored(row, t, previous)
          previous = Some(row.key)
          StoredRange(first, count, offset, new RangePosition(t, head, row.key))
        }
        RangePage(head, found)
      }
    }
  }
}
