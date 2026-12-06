package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.clickhouse.{Engines, RecordingWire, ServerSuite, TestDatabase, WireRequest}
import ponygirls.retrieval.RetrievalStore

/** What a unit of the index sends, read on the engine's wire: for the cases that count this store's statements. */
private[clickhouse] trait SentStatements { this: ServerSuite =>
  /** The index as a store over an engine whose statements are recorded. */
  protected def recorded(db: TestDatabase, index: ClickHouseRetrieval): Resource[IO, (RetrievalStore, RecordingWire)] = {
    val wire = new RecordingWire(db.wire())
    Engines.over(db, Engines.Units, wire).evalTap(_.createTables(index.tables)).map(engine => index.units(engine) -> wire)
  }
  /** The statement of a request, whether it travels as the request's body or beside rows. */
  protected def statement(request: WireRequest): String = request.query.toMap.getOrElse("query", new String(request.body, UTF_8))
  /** What a statement is: a unit's opening read, a read of rows of `control` (one key, a range of keys with its limit,
    * a statement over declared tables), the engine's read of the recorded floor after a statement over declared
    * tables or a read of staged rows, a staged `INSERT`, a unit's block and its read-back. */
  protected def named(request: WireRequest): String = {
    val parameters = request.query.toMap
    val text = statement(request)
    val kinds = request.query.collect { case (name, kind) if name == "param_kind" || name.startsWith("param_snapshot_kind_") => kind }.mkString(",")
    if (text.startsWith("SELECT ifNull((SELECT seq FROM control")) "opening read"
    else if (text == "INSERT INTO control FORMAT JSONEachRow") "block"
    else if (text.startsWith("SELECT groupArray(commit_id)")) "read-back"
    else if (text.startsWith("INSERT INTO retrieval_")) "staged INSERT"
    else if (text.startsWith("SELECT (SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String})")) Floor
    else if (text.startsWith("SELECT weight, ")) "keys of " + request.query.collect { case (name, kind) if name.matches("param_k[0-9]+") => kind }.sorted.mkString(",")
    else if (parameters.keysIterator.exists(_.startsWith("param_snapshot_kind_"))) s"statement over $kinds"
    else parameters.get("param_limit").fold(s"key of $kinds")(limit => s"range of $kinds, $limit")
  }
  /** The engine's statement after a statement over declared tables and after a read of staged rows. */
  protected val Floor = "floor"
  protected def range(kind: String, limit: Int): String = s"range of $kind, $limit"
  protected def key(kind: String): String = s"key of $kind"
  /** The requests `work` sends, in their order. */
  protected def requests[A](wire: RecordingWire)(work: IO[A]): IO[List[WireRequest]] = IO(wire.requests.size).flatMap(before => work *> IO(wire.requests.drop(before)))
  /** The statements `work` sends, in their order. */
  protected def sent[A](wire: RecordingWire)(work: IO[A]): IO[List[String]] = requests(wire)(work).map(_.map(named))
}
