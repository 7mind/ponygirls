package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock, Instant}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, FaultProxy, OwnedServer, ReadView, RecordingWire, SnapshotQuery, TestDatabase, UnitLimits, Wire, WireAnswer, WireRequest}

/** A database of its own on the ClickHouse server the runner owns (`nix/tests/with-owned-clickhouse.py`, started by
  * `chronicle/scripts/test-clickhouse.sh`), for one case, with the engines the case opens over it; all are closed and the
  * database is removed when the case ends. Without the runner's server a case fails here: it never skips. */
final class ClickHouseFixture extends AutoCloseable {
  val db = new TestDatabase(OwnedServer.required)
  private val releases = new java.util.concurrent.ConcurrentLinkedDeque[cats.effect.IO[Unit]]
  private def opened[A](resource: cats.effect.Resource[cats.effect.IO, A]): A = {
    val (value, release) = resource.allocated.unsafeRunSync()
    releases.push(release)
    value
  }
  /** An engine over the database: a writer of its own, as a process is. It makes no table. */
  def engine(): ClickHouseEngine = engine(Engines.Units)
  /** The same with these bounds of a unit in the place of production's. */
  def engine(units: UnitLimits): ClickHouseEngine = opened(ClickHouseEngine.resource(Engines.config(db, units)))
  /** An engine whose statements are recorded; opening it makes the engine's two tables, which records two statements. */
  def recorded(): (ClickHouseEngine, RecordingWire) = {
    val wire = new RecordingWire(db.wire())
    opened(Engines.over(db, Engines.Units, wire)) -> wire
  }
  /** An engine whose statements pass through `wrap` of the database's wire, a wire of the case's own (one that changes
    * an answer); it makes the engine's two tables. */
  def over(wrap: Wire => Wire, units: UnitLimits = Engines.Units): ClickHouseEngine = opened(Engines.over(db, units, wrap(db.wire())))
  /** An engine whose statements are recorded with the bytes the server answered each. */
  def answered(): (ClickHouseEngine, AnsweredWire) = {
    val wire = new AnsweredWire(db.wire())
    opened(Engines.over(db, Engines.Units, wire)) -> wire
  }
  /** An engine opened with the suites' configuration as `change` made it, with the limits of a storage on that engine. */
  def configured(change: EngineConfig => EngineConfig): (ClickHouseEngine, StorageLimits) = {
    val config = change(Engines.config(db, Engines.Units))
    // The limits first: a configuration that a storage has no limits on opens no engine.
    val limits = StorageLimits.of(config)
    opened(ClickHouseEngine.resource(config)) -> limits
  }
  /** The limits of a storage on an engine of the suites' configuration, stated from that configuration as a wiring
    * states them: every engine this fixture opens has its answer bound and its bounds of a statement, which are
    * production's, but one that [[configured]] opened with others. */
  val limits: StorageLimits = StorageLimits.of(Engines.config(db, Engines.Units))
  /** A storage over `engine`, an engine of the suites' configuration, as a server configured with `config` has it. */
  def storage(engine: ClickHouseEngine, config: Config): ClickHouseStorage = storage(engine, config, limits)
  /** The same with these limits: another bound of the ports', or the limits of an engine of another configuration. */
  def storage(engine: ClickHouseEngine, config: Config, limits: StorageLimits): ClickHouseStorage = storage(engine, config, limits, UnitSeam.none)
  /** The same with a case's place around the units of a claimed job's operations. */
  def storage(engine: ClickHouseEngine, config: Config, limits: StorageLimits, seam: UnitSeam): ClickHouseStorage =
    new ClickHouseStorage(engine, config, IndexProfileCatalog.current(config), global, limits, seam)
  def storage(engine: ClickHouseEngine): ClickHouseStorage = storage(engine, ClickHouseFixture.config)
  /** A storage over an engine of its own. */
  def storage(): ClickHouseStorage = storage(engine())
  /** An engine whose statements pass through a proxy, which a case arms with the faults it wants; opening it makes the
    * engine's two tables. */
  def proxied(units: UnitLimits = Engines.Units): (ClickHouseEngine, FaultProxy) = {
    val proxy = new FaultProxy(db.server.uri)
    releases.push(cats.effect.IO(proxy.close()))
    opened(Engines.over(db, units, db.wire(proxy.uri))) -> proxy
  }
  def close(): Unit = try while (!releases.isEmpty) releases.pop().unsafeRunSync() finally db.close()
}
/** The real wire, with a record of what the server answered: each statement by its name ([[ClickHouseFixture.named]])
  * with the bytes of its answer's body, in the order of the answers. */
final class AnsweredWire(inner: Wire) extends Wire {
  private val record = new java.util.concurrent.CopyOnWriteArrayList[(String, Long)]
  def answers: List[(String, Long)] = { import scala.jdk.CollectionConverters.*; record.asScala.toList }
  def send(request: WireRequest): WireAnswer = {
    val answer = inner.send(request)
    record.add(ClickHouseFixture.named(request) -> answer.body.length.toLong)
    answer
  }
}
object ClickHouseFixture {
  def apply[A](work: ClickHouseFixture => A): A = { val fixture = new ClickHouseFixture; try work(fixture) finally fixture.close() }
  /** Waits for the other side of a case: a hook its product thread reaches, or the end of that thread. A thread that
    * ended without the hook fails the case at once, with its outcome; the only time bound is `within`, the case's own. */
  def arriving(reached: => Boolean, product: java.util.concurrent.Future[?], within: scala.concurrent.duration.Duration): Unit = {
    val deadline = System.nanoTime() + within.toNanos
    while (!reached && !product.isDone && System.nanoTime() < deadline) Thread.sleep(2)
    if (!reached) throw new AssertionError(
      if (product.isDone) s"the product thread ended before its hook: ${scala.util.Try(product.get())}" else s"the product thread did not reach its hook within $within")
  }
  def arriving(latch: java.util.concurrent.CountDownLatch, product: java.util.concurrent.Future[?], within: scala.concurrent.duration.Duration): Unit =
    arriving(latch.getCount == 0, product, within)
  /** What the product thread ended with, waited for as long as `within`, the case's own bound. */
  def ended[A](product: java.util.concurrent.Future[A], within: scala.concurrent.duration.Duration): A =
    try product.get(within.toNanos, java.util.concurrent.TimeUnit.NANOSECONDS) catch { case failed: java.util.concurrent.ExecutionException => throw failed.getCause }

  /** The suites' configuration, for a storage whose case gives none. */
  lazy val config: Config = Fixtures.config()

  /** The engine's statement that follows each statement of the storage's own and each staged read. */
  val Floor = "floor"
  /** The engine's read of the server's clock for the stages of a staging call outside a unit, one for the call. */
  val Clock = "clock"
  /** What a statement of the engine is, by its text and its parameters: the names the cases of a unit's cost use. */
  /** The text of a statement as it was sent. */
  def text(request: WireRequest): String = request.query.toMap.getOrElse("query", new String(request.body, UTF_8))
  def named(request: WireRequest): String = {
    val parameters = request.query.toMap
    val text = this.text(request)
    def count(prefix: String): Int = parameters.keysIterator.count(_.startsWith(prefix))
    if (text.startsWith("CREATE TABLE IF NOT EXISTS ")) "create " + text.stripPrefix("CREATE TABLE IF NOT EXISTS ").takeWhile(char => char.isLetterOrDigit || char == '_')
    else if (text.startsWith("INSERT INTO incarnation")) "registration"
    else if (text.startsWith("SELECT ifNull((SELECT seq FROM control")) "opening read"
    else if (text == "INSERT INTO control FORMAT JSONEachRow") "block"
    else if (text.startsWith("SELECT groupArray(commit_id)")) "read-back"
    // The engine's statement after a staged read and after a statement of the storage's own: the recorded floor
    // of collection against the unit's head. And the server's clock, read once for the stages of a staging call outside a unit.
    else if (text.startsWith("SELECT (SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String})")) Floor
    else if (text.startsWith("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp")) Clock
    else if (text.startsWith("SELECT arrayMap(link -> link.1, links) AS slots")) "chain page"
    else if (parameters.contains("param_kind") && parameters.contains("param_key")) s"key of ${parameters("param_kind")}"
    else if (parameters.contains("param_kind") && parameters.contains("param_limit")) s"range of ${parameters("param_kind")}"
    else if (count("param_k") + count("param_r") > 0) "several reads"
    else if (text.startsWith("INSERT INTO ch_")) "staged " + text.stripPrefix("INSERT INTO ").takeWhile(char => char.isLetterOrDigit || char == '_')
    else if (text.startsWith("SELECT ordinal, ") && text.contains(" FROM ch_")) "stage of " + text.substring(text.indexOf(" FROM ch_") + 6).takeWhile(char => char.isLetterOrDigit || char == '_')
    else if (text.startsWith("WITH ")) statement(text)
    else text.take(60)
  }
  /** A statement of the storage's own: what it selects, and of which tables. */
  private def statement(text: String): String = {
    val select = text.indexOf(") SELECT ")
    val selected = if (select < 0) text else text.substring(select + 2)
    // What a generation holds (`Generations`): by the staged table and by what is selected of its rows.
    def held: Option[String] = Option.when(selected.contains(" AS r ALL INNER JOIN (SELECT p.s1 AS stage")) {
      val table = selected.substring(selected.indexOf(" FROM ch_") + 6).takeWhile(char => char.isLetterOrDigit || char == '_')
      if (table.startsWith("ch_vectors")) "vectors of pieces" else if (table == "ch_spans") "spans of a passage" else if (table == "ch_passages") (if (selected.contains("r.passage_id = ")) "a passage by its id" else "passages")
      else if (table == "ch_pieces") (if (selected.contains("toUInt64(r.cost)")) "costs of chunks" else if (selected.contains("r.link AS link")) "pieces" else "chunks") else table
    }
    // The statements of the search index (`SearchStatements`), and what a publication reads for it.
    def search: Option[String] =
      if (selected.contains("JSONExtract(r.value, 'tags', 'Array(String)') AS tags")) Some("tags of pieces")
      else if (selected.startsWith("SELECT p.s1 AS stage, p.s2 AS vectors, greatest(")) Some("runs of pieces")
      else if (selected.contains(" AS named, ") && selected.contains("SELECT named AS ids")) Some(if (selected.contains("FROM heads") || selected.contains("FROM producers")) "sessions of a scope" else "facts of the corpus")
      else if (selected.contains("{wanted:Array(Float32)}")) Some(if (selected.contains(" AS lexical")) "hybrid search" else if (selected.contains(" AS ordered")) "hybrid search without words" else "semantic search")
      else if (selected.contains(" AS matched,") && selected.contains(" AS page,")) Some("lexical search")
      else if (selected.contains("SELECT source, toUInt64(ordinal) AS ordinal, value FROM ch_pieces")) Some("chunks of hits")
      else if (selected.contains(" AS tagged")) Some("facets")
      else if (selected.contains(" AS listed")) Some("tag page")
      else if (selected.contains(" AS fitting")) Some("published tags")
      else None
    val what = if (search.nonEmpty) search.get else if (held.nonEmpty) held.get else if (selected.contains(" FROM segs WHERE n2 = ")) "open segments" else if (selected.contains(" FROM revs WHERE position(")) "extents of revisions"
      else if (selected.contains(" FROM vers WHERE ")) "runs of the lineage's versions" else if (selected.contains(" FROM parts WHERE s2 != ''")) "parts that name vectors"
      else if (selected.startsWith("SELECT count() AS collectors FROM c")) "collectors of an owner" else if (selected.contains("count() OVER () AS seen")) "a page of rows" else if (selected.contains("position(fold, {needle:String})")) "find" else if (selected.startsWith("SELECT ordinal, message_id FROM ch_messages WHERE")) "ids of a page"
      else if (selected.contains(" AS valid, ")) "the anchor's message" else if (selected.contains(" AS remaining ")) "messages beside the anchor"
      else if (selected.contains(" AS excerpt FROM ")) (if (selected.contains(" AS cost FROM (")) "costs of excerpts" else "excerpts")
      else if (selected.startsWith("SELECT body FROM jobs WHERE n1 IN")) "unfinished jobs" else if (selected.contains(" AS claim_choice")) "candidates" else if (selected.contains(" AS claim_repair")) "claim repairs" else if (selected.contains(" AS claim_window")) "claim windows"
      else if (selected.contains("base64Encode(substring(value")) "a window of a value"
      else if (selected.startsWith("SELECT ordinal, value ")) "values"
      else if (selected.contains("toUInt64(cost)")) "costs" else if (selected.contains("message_id = ")) "locate" else if (selected.contains("n2 AS described")) "cost of a description"
      else if (selected.contains("s2 AS segments")) "extent of a revision"
      else if (selected.contains("FROM jobs")) (if (selected.contains("key, body AS body")) "jobs" else "costs of jobs") else selected.take(40)
    s"statement: $what"
  }
}
