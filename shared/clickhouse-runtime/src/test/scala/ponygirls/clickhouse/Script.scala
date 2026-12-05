package ponygirls.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import scala.collection.mutable
import scala.concurrent.duration.*

/** A statement of the engine as it reached the wire, told by its text. */
enum Sent {
  case Register(session: String)
  /** The head and the server's clock in one statement: the opening read of a unit, and the read of each round of the
    * close. */
  case Open
  case Headers(after: String, head: String, limit: String)
  case Commit(slot: Long, rows: Vector[Json], request: WireRequest)
  case Slot(key: String, within: FiniteDuration)
  case Point(kind: String, key: String)
  /** The read of the recorded floor as the store holds it now (a writer that found a break; `createTables`; a pass). */
  case Floor
  /** The recorded floor against a snapshot's head, by itself: what follows a staged read and an adapter's statement. */
  case Kept(head: String)
  /** The unit's slot read again with the recorded floor, in one statement and so in one reading of `control`: what
    * decides a slot that was read empty. */
  case Vacancy(key: String)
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
        else if (statement.startsWith("SELECT groupArray(commit_id) AS holders FROM control")) Slot(query("param_key"), request.within)
        else if (statement.startsWith("SELECT arrayMap(link -> link.1, links) AS slots")) Headers(query("param_after"), query("param_head"), query("param_limit"))
        else if (statement.startsWith("SELECT seq, key, deleted")) Point(query("param_kind"), query("param_key"))
        else if (statement.startsWith("SELECT groupArray(n1) AS floors")) Floor
        else if (statement.startsWith("SELECT (SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String})")) Kept(query("param_head"))
        else if (statement.startsWith("SELECT groupArrayIf(commit_id")) Vacancy(query("param_key"))
        else Other(request)
    }
  }
}

/** The answers of a scripted server, one step per statement, in order. A statement the next step does not expect, or
  * one after the last step, is recorded and fails the unit. A step's answer is made for the request it answers
  * ([[Script.Reply]]): the server's own answers name the request's query id. */
final class Script extends Wire {
  private val steps = mutable.Queue.empty[PartialFunction[Sent, Script.Reply]]
  private val unexpected = mutable.ListBuffer.empty[String]
  private val seen = mutable.ListBuffer.empty[Sent]
  private val raw = mutable.ListBuffer.empty[WireRequest]
  def sent: List[Sent] = seen.toList
  def requests: List[WireRequest] = raw.toList
  def commits: List[Sent.Commit] = sent.collect { case commit: Sent.Commit => commit }
  def step(expect: PartialFunction[Sent, Script.Reply]): Script = { steps.enqueue(expect); this }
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
    steps.dequeue()(statement)(request)
  }
}
object Script {
  val Stamp0 = 1700000000000L
  /** What a step answers to the request it met. */
  type Reply = WireRequest => WireAnswer
  /** The server's own answer: it names the query id of the request. */
  private def answer(status: Int, code: Option[String], body: String): Reply =
    request => WireAnswer(status, code, None, Engines.asked(request), body.getBytes(StandardCharsets.UTF_8))
  val done: Reply = answer(200, None, "")
  def rows(lines: String*): Reply = answer(200, None, lines.map(_ + "\n").mkString)
  def opened(head: Long, stamp: Long): Reply = rows(s"""{"head":$head,"stamp":$stamp}""")
  /** The slot's one row: the commit ids of its headers. */
  def holders(commitIds: String*): Reply = rows(s"""{"holders":[${commitIds.map("\"" + _ + "\"").mkString(",")}]}""")
  def holder(commitId: String): Reply = holders(commitId)
  /** A slot without a header. */
  val vacant: Reply = holders()
  /** The floor's one row for a store that no pass has collected. */
  val noFloor: Reply = rows("""{"floors":[],"horizons":[],"stagings":[],"layouts":[],"stages":[]}""")
  /** The floor's one row: the recorded floor, its horizons in milliseconds and the layout its writer keeps. */
  def floor(slot: Long, horizon: Long = 600000L, staging: Long = 3600000L, layout: String = Floor.Layout.toString, stages: String = ""): Reply =
    rows(s"""{"floors":[$slot],"horizons":[$horizon],"stagings":["$staging"],"layouts":["$layout"],"stages":["$stages"]}""")
  /** The one row of the floor's statement after a read: no floor is above the snapshot's head. */
  val kept: Reply = rows("""{"kept":1}""")
  /** The one row of the slot read with the floor: the slot's commit ids, and of the newest floor row, where there is
    * one, its slot and the layout it names. */
  def vacancy(holders: Seq[String], floor: Option[(Long, String)]): Reply =
    rows(s"""{"holders":[${holders.map("\"" + _ + "\"").mkString(",")}],"floors":${floor.size},"floor":${floor.fold(0L)(_._1)},"layout":"${floor.fold("")(_._2)}"}""")
  /** The slot is empty, and no pass has recorded a floor: nothing was ever removed from it. */
  val untouched: Reply = vacancy(Nil, None)
  /** The server's 200 to a statement that was sent with a bound of its own for its answer, with a body beyond it: as
    * the wire tells it, without the body. */
  val beyond: Reply = request => WireAnswer(200, None, None, Engines.asked(request), Array.emptyByteArray, beyond = true)
  /** A 200 of the server without any row. */
  val empty: Reply = rows()
  /** A page of the chain: one row of two arrays. */
  def links(headers: (Long, Long)*): Reply = rows(s"""{"slots":[${headers.map(_._1).mkString(",")}],"prevs":[${headers.map(_._2).mkString(",")}]}""")
  def refused(constraint: String): Reply = answer(500, Some("469"),
    s"Code: 469. DB::Exception: Constraint `$constraint` for table db.control (41af67a0) is violated at row 1. (VIOLATED_CONSTRAINT)")
  /** The message of a check of the engine's own as `request` carries it for its sending: the deadline's where the
    * statement has that check, else the floor's. A statement that carries neither has no such message: the bare
    * word stands for it, which the client takes for no refusal. */
  def refusal(request: WireRequest): String =
    Statements.Refusals.flatMap((name, _) => request.query.collectFirst { case (parameter, message) if parameter == "param_" + name => message }).headOption.getOrElse(Statements.Deadline)
  /** An error of the server under `code`. Code 395 is the engine's own refusal of a snapshot, with the text the server
    * gives it (the message that the request carries for the engine's `throwIf`: [[refusal]]); [[thrown]] is the same
    * code from a statement of an adapter's own. */
  def failed(status: Int, code: Int): Reply = request => answer(status, Some(code.toString),
    if (code == Statements.Expired) s"Code: 395. DB::Exception: ${refusal(request)}: while executing 'FUNCTION throwIf(...)'. (FUNCTION_THROW_IF_VALUE_IS_NON_ZERO)" else s"Code: $code. DB::Exception: scripted")(request)
  /** What an adapter's own `throwIf` is answered: the code of the engine's refusal, 395, with the adapter's message. */
  def thrown(message: String): Reply = answer(500, Some(Statements.Expired.toString), s"Code: 395. DB::Exception: $message: while executing 'FUNCTION throwIf(...)'. (FUNCTION_THROW_IF_VALUE_IS_NON_ZERO)")
  def lost: Reply = throw WireLost(WireLost.Reason.Connection)
  /** A 200 that is not ClickHouse's: what a foreign intermediary answers. No query id. */
  val foreign: Reply = _ => WireAnswer(200, None, None, None, "<html><body>It works</body></html>".getBytes(StandardCharsets.UTF_8))
  /** An empty 200 without the server's headers: what an intermediary answers that did not pass the statement on. */
  val unsent: Reply = _ => WireAnswer(200, None, None, None, Array.emptyByteArray)
  /** The server's answer to another statement: it names another query id. */
  def misdirected(reply: Reply): Reply = request => reply(request).copy(queryId = Some("of-another-statement"))
  /** An answer that names no query id: an intermediary's own, in the form of the server's. */
  def unnamed(reply: Reply): Reply = request => reply(request).copy(queryId = None)

  /** One writer over a script, with ids `id-1`, `id-2`, … in the order the writer asks for them and a clock the test
    * moves. */
  final class Bench(val limits: UnitLimits) {
    val script = new Script
    val pace = new ManualPace
    val statements: StatementLimits = StatementLimits(20, 25.seconds)
    var stopping = false
    private var issued = 0
    private val ids = () => { issued += 1; s"id-$issued" }
    private var asked = 0
    private var marked = 0
    private var building = Option.empty[() => Unit]
    /** `action` runs while the client builds its next request, where it draws that request's query id: the statement
      * and the wait for its answer are prepared by then, and the request has not been handed to the wire. */
    def whileNextRequestIsBuilt(action: () => Unit): Unit = building = Some(action)
    /** The statements' query ids, apart from the ids the writer asks for; and the marks of the sendings that carry a
      * check of the engine's own, `mark-1`, `mark-2`, … in their order. */
    private val client = new ClickHouseClient(script, "db", statements, () => { asked += 1; val id = s"query-$asked"; building.foreach { action => building = None; action() }; id },
      marks = () => { marked += 1; s"mark-$marked" })
    private val fault = new FaultLatch
    /** One reading of the server's clock for the writer, the reader and the stages, as in an engine. */
    private val clock = new ServerClock(client, fault)
    val staging = new Staging(client, ids, clock)
    val writer = new Writer(client, statements, limits, pace, ids, staging, fault, clock, () => stopping)
    val reader = new Reader(client, limits, pace, staging, fault, clock)
    /** Whether the engine's fault was raised. */
    def faulted: Boolean = fault.whenRaised.isDone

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
      case failed: java.util.concurrent.ExecutionException => Left(Engines.storeCode(failed.getCause).getOrElse(throw failed.getCause))
    }
  }
  val Limits: UnitLimits = UnitLimits.production
}
