package ponygirls.retrieval.clickhouse

import io.circe.Decoder
import ponygirls.clickhouse.{ClickHouseFailure, Columns, Parameter, ReadLimits, ReadView, Record, Row, SnapshotQuery, SnapshotTable}
import ponygirls.retrieval.*
import scala.util.control.NonFatal

/** Census and resume evidence over a caller's Manifest namespace and snapshot (including its own overlay).
  * The caller supplies the bound index and keeps the snapshot fixed across pages. No read establishes a fence,
  * authorizes a mutation, or makes a native cursor or stage token suitable for a transfer journal. */
object ClickHouseManifestReverse {
  import ManifestRows.*
  import ManifestWire.*
  import ManifestWire.given

  final class LifeCursor private[ClickHouseManifestReverse] (private[ClickHouseManifestReverse] val namespace: String,
    private[ClickHouseManifestReverse] val address: String)
  final case class LifeRow(source: String, incarnation: Incarnation)
  final case class LifePage(rows: Vector[LifeRow], next: Option[LifeCursor], nativeBytes: Long)
  final case class RangeTail(first: Int, count: Int)
  final case class OpenStage(token: StageToken, descriptionRevision: String)

  val MaxPageRows = 128
  val MaxPageBytes = 1024L * 1024
  // Per statement: a small reply does not cap the work of resolving the prefix, including granules and old versions.
  val MaxPhysicalRows = 65536
  val MaxPhysicalBytes = 32L * 1024 * 1024
  private val MaxMemoryBytes = 96L * 1024 * 1024
  private val ArrayItemFraming = 16L
  private val ReadLimitCodes = Set(158, 241, 307) // TOO_MANY_ROWS, MEMORY_LIMIT_EXCEEDED, TOO_MANY_BYTES
  private val ReadGuard = s"SETTINGS max_threads=1, max_rows_to_read=$MaxPhysicalRows, max_bytes_to_read=$MaxPhysicalBytes, " +
    s"max_memory_usage=$MaxMemoryBytes, read_overflow_mode='throw'"

  /** Strict seek in native key order, not source text order. `next` is present only if there is another row. */
  def pageLives(view: ReadView, index: ClickHouseRetrieval, after: Option[LifeCursor], rowLimit: Int, nativeBytes: Long): LifePage =
    new Reverse(index, view).lives(after, rowLimit, nativeBytes)

  /** `None` means no range starts at or beyond the actual count of this still-current pin. */
  def probeRangeEnd(view: ReadView, index: ClickHouseRetrieval, source: String, incarnation: Incarnation, named: ManifestPin): Option[RangeTail] =
    new Reverse(index, view).rangeEnd(source, incarnation, named)

  /** Resolve the exact logical version, not the last key under the source. A sealed attempt is still open until
    * installed. An installed or retired attempt is not resumable; a broken link is not evidence of absence. */
  def openStage(view: ReadView, index: ClickHouseRetrieval, source: String, incarnation: Incarnation, version: String): Option[OpenStage] =
    new Reverse(index, view).open(source, incarnation, version)

  private final case class RowsPage(rows: Vector[Row], more: Boolean, used: Long)

  private def select[A](view: ReadView, query: SnapshotQuery)(decode: Record => A): Vector[A] = bounded {
    requireRoom(view.maxAnswerBytes >= BlockRowOverhead)
    try view.select(query.copy(text = s"${query.text} $ReadGuard"))(decode)
    catch { case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes.contains) => capacity() }
  }

  private def readRows(view: ReadView, kind: String, prefix: String, predicate: String, params: List[(String, Parameter)],
    limit: Int, nativeBytes: Long): RowsPage = {
    // Leave room for one small continuation marker. Rows beyond either cut never send their variable columns.
    val budget = nativeBytes.min(ReadLimits.of(view.maxAnswerBytes).answerBytes)
    val weight = s"$BlockRowOverhead + ${kind.length} + length(key) + length(body) + length(s1) + length(s2) + " +
      s"arraySum(arrayMap(x -> length(x) + $ArrayItemFraming, a1)) + arraySum(arrayMap(x -> length(x) + $ArrayItemFraming, a2))"
    val fits = s"pos <= $limit AND used <= {budget:UInt64}"
    val sql = s"""SELECT toUInt8($fits) AS included, used,
      |  if(included, key, '') AS address, if(included, body, '') AS document,
      |  if(included, s1, '') AS text1, if(included, s2, '') AS text2,
      |  n1, n2, t1, if(included, a1, []) AS texts1, if(included, a2, []) AS texts2
      |FROM (SELECT *, row_number() OVER (ORDER BY key) AS pos, sum(weight) OVER (ORDER BY key ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS used
      |  FROM (SELECT *, $weight AS weight FROM facts $predicate ORDER BY key LIMIT ${limit + 1}))
      |WHERE pos = 1 OR used - weight <= {budget:UInt64} ORDER BY pos""".stripMargin
    val query = SnapshotQuery(sql, List(SnapshotTable("facts", kind, prefix)), ("budget" -> Parameter.Whole(budget)) :: params)
    val found = select(view, query) { r =>
      val row = Option.when(r.whole("included") == 1L)(Row(kind, r.text("address"), r.text("document"),
        Columns(r.text("text1"), r.text("text2"), r.whole("n1"), r.whole("n2"), r.whole("t1"), r.texts("texts1"), r.texts("texts2"))))
      row -> r.whole("used")
    }
    val rows = found.collect { case (Some(row), used) => row -> used }
    requireRoom(found.isEmpty || rows.nonEmpty)
    RowsPage(rows.map(_._1), found.size > rows.size, rows.lastOption.fold(0L)(_._2))
  }

  private def evidence(ok: Boolean): Unit = if (!ok) incomplete()
  private def field[A: Decoder](row: Row, name: String): A = try get[A](row, name) catch {
    case NonFatal(_) => incomplete()
  }
  private def validRowIdentity(value: String): Boolean =
    value.nonEmpty && value.length <= IdentityBytes && bytes(value) <= IdentityBytes && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(value)

  private final class Reverse(index: ClickHouseRetrieval, view: ReadView) extends ManifestState(index, view) {
    check(index.manifest, "config", "reverse evidence requires a Manifest namespace")
    checkBinding()

    private def checkBinding(): Unit = {
      val statements = index.statements
      def absent(query: SnapshotQuery): Boolean = select(view, query)(_.whole("found")) match {
        case Vector(0L) => true
        case Vector(1L) => false
        case _ => incomplete()
      }
      select(view, statements.ruleBinding)(_.whole("compatible")) match {
        case Vector(1L) => ()
        case Vector(0L) => check(false, "config", "incompatible Manifest lexical rule or layout")
        case Vector() =>
          // Like the serving view, allow an unbound empty namespace, not one with old layout or unmarked data.
          check(absent(statements.hasLayout), "config", ClickHouseRetrieval.OtherLayout)
          check(absent(statements.hasUnmarkedData), "config", "Manifest namespace has data without a lexical binding")
        case _ => incomplete()
      }
    }

    private def point(kind: String, address: String): Option[Row] =
      readRows(view, kind, address, "WHERE key = {address:String}", List("address" -> Parameter.Text(address)), 1, ControlBytes).rows.headOption

    private def lifeOf(row: Row): Incarnation = {
      val c = row.columns
      evidence(c.n1 >= 0L && (c.n2 == 0L || c.n2 == 1L))
      evidence(row.body.isEmpty && c == Columns.empty.copy(n1 = c.n1, n2 = c.n2))
      Incarnation(c.n1, c.n2 == 1L)
    }

    def lives(after: Option[LifeCursor], limit: Int, budget: Long): LifePage = {
      check(limit >= 1 && budget > 0L, "invalid", "invalid Manifest life page bound")
      check(after.forall(_.namespace == ns), "invalid", "Manifest life cursor belongs to another namespace")
      requireRoom(limit <= MaxPageRows && budget <= MaxPageBytes)
      val prior = after.map(_.address)
      val seek = prior.fold("")(_ => "WHERE key > {after:String}")
      val found = readRows(view, Life, ns, seek, prior.toList.map("after" -> Parameter.Text(_)), limit, budget)
      var previous = prior
      val rows = found.rows.map { row =>
        evidence(row.key.startsWith(ns) && previous.forall(_ < row.key))
        val source = try Names.text(row.key.substring(ns.length)) catch { case _: IllegalArgumentException => incomplete() }
        evidence(RetrievalChecks.nonemptyKey(source) && key(source) == row.key)
        previous = Some(row.key)
        LifeRow(source, lifeOf(row))
      }
      LifePage(rows, Option.when(found.more)(new LifeCursor(ns, found.rows.last.key)), found.used)
    }

    private def requested(source: String, life: Incarnation): Unit = {
      SourceAdmission.checkKey(source)
      check(life.live && life.epoch >= 0L, "invalid", "reverse evidence requires a live incarnation")
    }

    private def matches(t: StageToken, source: String, life: Incarnation, version: String): Boolean =
      t.namespace == index.namespace && t.source == source && t.incarnation == life && t.version == version && validRowIdentity(t.id)

    def rangeEnd(source: String, life: Incarnation, named: ManifestPin): Option[RangeTail] = {
      requested(source, life); pin(named)
      def conflict(): Nothing = throw RetrievalError("conflict", "manifest pin is not current")
      val address = key(source)
      val held = point(Head, address).getOrElse(conflict())
      val current = field[ManifestHead](held, "head")
      val t = field[StageToken](held, "token")
      val storedLife = field[Incarnation](held, "incarnation")
      val count = field[Int](held, "count")
      evidence(field[String](held, "source") == source && point(Life, address).map(lifeOf).contains(storedLife) && storedLife.live &&
        validRowIdentity(current.pin.version) && validRowIdentity(current.metadataRevision) &&
        matches(t, source, storedLife, current.pin.version) && current.pin.id == t.id &&
        field[String](held, "version") == t.version && field[String](held, "id") == t.id && field[String](held, "generation") == t.id &&
        count >= 0 && count <= RetrievalUnit.MaxManifestPieces)
      if (current.pin != named || storedLife != life) conflict()
      val prefix = idPrefix(t)
      val where = "WHERE key >= {at:String} OR n1 >= {count:Int64}"
      val params = List("at" -> Parameter.Text(rangeKey(t, count)), "count" -> Parameter.Whole(count.toLong))
      readRows(view, Range, prefix, where, params, 1, ControlBytes).rows.headOption.map { row =>
        val c = row.columns
        evidence(c.n1 >= count && c.n1 <= Int.MaxValue && row.key == rangeKey(t, c.n1.toInt) &&
          c.n2 > 0L && c.n2 <= PartPieces && field[String](row, "root") == t.id && validRowIdentity(c.s1))
        val offset = field[Int](row, "partFirst")
        evidence(offset >= 0 && offset.toLong + c.n2 <= PartPieces)
        RangeTail(c.n1.toInt, c.n2.toInt)
      }
    }

    def open(source: String, life: Incarnation, version: String): Option[OpenStage] = {
      requested(source, life); identity(version)
      stale(point(Life, key(source)).map(lifeOf).contains(life))
      point(Version, versionKey(source, life, version)).flatMap { named =>
        val t = field[StageToken](named, "latest")
        evidence(matches(t, source, life, version))
        val markedInstalled = field[Boolean](named, "installed")
        val current = point(Head, key(source)).map(r => r -> field[ManifestHead](r, "head")).filter(_._2.pin.version == version)
        current.foreach { (row, head) =>
          evidence(markedInstalled && head.pin.id == t.id && field[StageToken](row, "token") == t)
        }
        val attempt = point(Stage, stageKey(t))
        val active = attempt.filter { stage =>
          evidence(field[StageToken](stage, "token") == t && (stage.columns.n1 == 0L || isRetired(stage)))
          !isRetired(stage)
        }
        if (markedInstalled) {
          // A superseded install can be retired or collected. A live attempt needs the matching installed head.
          evidence(active.nonEmpty == current.nonEmpty && active.forall(field[Boolean](_, "sealed")))
          None
        } else {
          // Collection can remove an abandoned attempt but leave Version.latest. A dangling link cannot prove why.
          evidence(attempt.nonEmpty)
          active.map { stage =>
            val spec = field[StageSpec](stage, "spec")
            val d = spec.description
            evidence(spec.source == source && spec.incarnation == life && spec.version == version &&
              d.namespace == index.namespace && d.source == source && d.incarnation == life && validRowIdentity(d.request))
            val description = point(Description, descriptionKey(d)).getOrElse(incomplete())
            val bound = field[DescriptionSpec](description, "spec")
            val revision = field[String](description, "revision")
            evidence(description.columns.n1 == 0L && field[Option[StageToken]](description, "assigned").contains(t) &&
              bound.source == source && bound.incarnation == life && bound.request == d.request &&
              bound.target == DescriptionTarget.Install(version, spec.expected, spec.owners) && validRowIdentity(revision))
            OpenStage(t, revision)
          }
        }
      }
    }
  }
}
