package ponygirls.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import scala.collection.mutable
import scala.concurrent.duration.*

/** A statement of the engine as it reached the wire, told by its text. */
enum Sent {
  case Register(session: String)
  case Open
  case Stamp
  case Headers(after: String, head: String, limit: String)
  case Commit(slot: Long, rows: Vector[Json], request: WireRequest)
  case Slot(key: String, within: FiniteDuration)
  case Point(kind: String, key: String)
  case Other(request: WireRequest)
}
object Sent {
  private def text(request: WireRequest): String = new String(request.body, StandardCharsets.UTF_8)
  private def lines(request: WireRequest): Vector[Json] = text(request).linesIterator.map(line => io.circe.parser.parse(line).toOption.get).toVector
  def of(request: WireRequest): Sent = {
    val query = request.query.toMap
    query.get("query") match {
      case Some("INSERT INTO incarnation FORMAT JSONEachRow") => Register(lines(request).head.hcursor.get[String]("session").toOption.get)
      case Some("INSERT INTO control FORMAT JSONEachRow") => Commit(query("insert_deduplication_token").stripPrefix("slot-").toLong, lines(request), request)
      case Some(_) => Other(request)
      case None =>
        val statement = text(request)
        if (statement.startsWith("SELECT ifNull((SELECT seq FROM control")) Open
        else if (statement.startsWith("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp")) Stamp
        else if (statement.startsWith("SELECT groupArray(commit_id) AS holders FROM control")) Slot(query("param_key"), request.within)
        else if (statement.startsWith("SELECT arrayMap(link -> link.1, links) AS slots")) Headers(query("param_after"), query("param_head"), query("param_limit"))
        else if (statement.startsWith("SELECT seq, key, deleted")) Point(query("param_kind"), query("param_key"))
        else Other(request)
    }
  }
}

/** The answers of a scripted server, one step per statement, in order. A statement the next step does not expect, or
  * one after the last step, is recorded and fails the unit. */
final class Script extends Wire {
  private val steps = mutable.Queue.empty[PartialFunction[Sent, WireAnswer]]
  private val unexpected = mutable.ListBuffer.empty[String]
  private val seen = mutable.ListBuffer.empty[Sent]
  private val raw = mutable.ListBuffer.empty[WireRequest]
  def sent: List[Sent] = seen.toList
  def requests: List[WireRequest] = raw.toList
  def commits: List[Sent.Commit] = sent.collect { case commit: Sent.Commit => commit }
  def step(expect: PartialFunction[Sent, WireAnswer]): Script = { steps.enqueue(expect); this }
  /** Nothing unexpected was sent and every step was used. */
  def finished: Boolean = unexpected.isEmpty && steps.isEmpty
  def problems: String = (unexpected.toList ++ Option.when(steps.nonEmpty)(s"${steps.size} step(s) not reached")).mkString("; ")

  def send(request: WireRequest): WireAnswer = {
    val statement = Sent.of(request)
    seen += statement
    raw += request
    if (steps.isEmpty || !steps.head.isDefinedAt(statement)) {
      unexpected += s"unexpected statement ${seen.size}: $statement"
      throw new AssertionError(unexpected.last)
    }
    steps.dequeue()(statement)
  }
}
object Script {
  val Stamp0 = 1700000000000L
  private def answer(status: Int, code: Option[String], body: String): WireAnswer = WireAnswer(status, code, None, body.getBytes(StandardCharsets.UTF_8))
  val done: WireAnswer = answer(200, None, "")
  def rows(lines: String*): WireAnswer = answer(200, None, lines.map(_ + "\n").mkString)
  def opened(head: Long, stamp: Long): WireAnswer = rows(s"""{"head":$head,"stamp":$stamp}""")
  /** The slot's one row: the commit ids of its headers. */
  def holders(commitIds: String*): WireAnswer = rows(s"""{"holders":[${commitIds.map("\"" + _ + "\"").mkString(",")}]}""")
  def holder(commitId: String): WireAnswer = holders(commitId)
  /** A slot without a header. */
  val vacant: WireAnswer = holders()
  /** A 200 without any row. */
  val empty: WireAnswer = rows()
  /** A page of the chain: one row of two arrays. */
  def links(headers: (Long, Long)*): WireAnswer = rows(s"""{"slots":[${headers.map(_._1).mkString(",")}],"prevs":[${headers.map(_._2).mkString(",")}]}""")
  def refused(constraint: String): WireAnswer = answer(500, Some("469"),
    s"Code: 469. DB::Exception: Constraint `$constraint` for table db.control (41af67a0) is violated at row 1. (VIOLATED_CONSTRAINT)")
  def failed(status: Int, code: Int): WireAnswer = answer(status, Some(code.toString), s"Code: $code. DB::Exception: scripted")
  def lost: WireAnswer = throw WireLost(WireLost.Reason.Connection)
  /** A 200 that is not ClickHouse's: what a foreign intermediary answers. */
  val foreign: WireAnswer = answer(200, None, "<html><body>It works</body></html>")

  /** One writer over a script, with ids `id-1`, `id-2`, … in the order the writer asks for them and a clock the test
    * moves. */
  final class Bench(val limits: UnitLimits) {
    val script = new Script
    val pace = new ManualPace
    val statements: StatementLimits = StatementLimits(20, 25.seconds)
    var stopping = false
    private var issued = 0
    private val ids = () => { issued += 1; s"id-$issued" }
    private val client = new ClickHouseClient(script, "db", statements)
    private val fault = new FaultLatch
    private val staging = new Staging(client, ids)
    val writer = new Writer(client, statements, limits, pace, ids, staging, fault, () => stopping)
    val reader = new Reader(client, limits, pace, staging, fault)

    /** Runs one unit to its end: its answer, by code when it failed with the engine's failure. */
    def unit[A](work: WriteView => A): Either[String, A] = outcome(started(work))
    def started[A](work: WriteView => A): CompletableFuture[A] = {
      val answer = new CompletableFuture[A]
      writer.run(work, answer)
      answer
    }
  }
  def outcome[A](answer: CompletableFuture[A]): Either[String, A] = {
    assert(answer.isDone, "the unit ended without an answer")
    try Right(answer.get()) catch {
      case failed: java.util.concurrent.ExecutionException => failed.getCause match {
        case failure: ClickHouseFailure => Left(failure.code)
        case other => throw other
      }
    }
  }
  val Limits: UnitLimits = UnitLimits.production
}
