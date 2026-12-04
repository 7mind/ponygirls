package ponygirls.clickhouse

import ponygirls.runtime.{DatabaseWait, RuntimeFailure, StartFailure}
import scala.concurrent.duration.*

/** A start's wait for its ClickHouse server ended without the server accepting statements. `code` says what the last
  * attempt met ([[ClickHouseWait]] lists the codes). `timedOut`: the bound passed while the server was not there;
  * otherwise an answer ended the wait that waiting does not change. It holds no URL, no name and no text of the server.
  */
final case class ClickHouseWaitFailure(code: String, timedOut: Boolean) extends RuntimeException(code) {
  /** The fixed text of the failure for a start's line: the two texts a wait for PostgreSQL ends with, which mean the
    * same here. */
  def outcome: String = if (timedOut) ClickHouseWait.TimedOut else ClickHouseWait.Unavailable
}

/** A start waits, bounded, until the ClickHouse server at an endpoint accepts statements: `SELECT 1` in the endpoint's
  * database, as the endpoint's user with its password, sent as the engine sends every statement, is answered by the
  * server with its row. What `ponygirls.runtime.DatabaseWait` is for PostgreSQL, for a service whose store is an engine
  * of this module: the same bounds and pause, the same two report lines, one monotonic deadline for every attempt and
  * every pause. It creates nothing and reads no table: the engine's tables are `createTables`'.
  *
  * '''Waited out''', because it passes by itself:
  *  - `clickhouse-unreachable`: no complete answer. The connection was refused or reset, or the attempt's time
  *    passed (observed on 26.10.4.207: refused while the server starts, reset when it is killed);
  *  - `clickhouse-unreadable`: a 200 that is not the server's answer to the statement (it does not name the
  *    statement's query id, or holds something else than the row): an intermediary's own page;
  *  - the statuses 502, 503 and 504, by which an intermediary says that its server is away, and the server that it
  *    cannot answer now: `clickhouse-<exception code>` when the answer names one, else `clickhouse-http-<status>`.
  *
  * '''Ends the wait at once''', because waiting does not change it: every other answer, under the same two names. The
  * server's refusals of the endpoint are among them (observed: 516 for a user it does not know, 194 for a wrong
  * password, 81 for a database that does not exist, 115 for a setting its version does not know). And a password file
  * that cannot be read, `credential-file`, the runtime's failure for it.
  *
  * Report lines carry codes only: `database-wait code=<code>` for the first failure that is waited out,
  * `database-wait ready seconds=<n>` when the server answered after a wait.
  */
object ClickHouseWait {
  /** The bound of a start that configures none, and the accepted range: those of every start wait. */
  val defaultBound: FiniteDuration = DatabaseWait.defaultBound
  val minimumBound: FiniteDuration = DatabaseWait.minimumBound
  val maximumBound: FiniteDuration = DatabaseWait.maximumBound
  /** The pause between two attempts. */
  val interval: FiniteDuration = DatabaseWait.interval
  /** How long one attempt waits for its answer, at the most. */
  val attempt: FiniteDuration = 5.seconds
  /** An attempt starts only with this much time left; less is slept away. */
  val minimumAttempt: FiniteDuration = DatabaseWait.minimumAttempt

  val Unreachable = "clickhouse-unreachable"
  val Unreadable = "clickhouse-unreadable"
  private[clickhouse] val TimedOut = "database-wait-timeout"
  private[clickhouse] val Unavailable = "database-unavailable"
  private val CredentialFile = "credential-file"
  /** An intermediary without its server, or a server that cannot answer now. */
  private val Away = Set(502, 503, 504)
  private val Probe = Statement("SELECT 1 AS ready FORMAT JSONEachRow", Nil, List("max_threads" -> "1"), Payload.Alone)
  /** The probe's answer is one short row; an intermediary's page beyond this is no answer. */
  private val AnswerBytes = 64L * 1024

  /** A configured start wait in milliseconds, in the accepted range. */
  def startWait(milliseconds: Long): Option[FiniteDuration] = DatabaseWait.startWait(milliseconds)

  /** Returns once the server accepts statements. At the bound throws [[ClickHouseWaitFailure]] with the code of the
    * last attempt and `timedOut`; on an answer that waiting does not change, the same with that answer's code, at
    * once; on an unreadable password file `RuntimeFailure("credential-file")`, at once. An interrupt (cancellation)
    * ends the attempt in flight and the wait with `InterruptedException`. */
  def await(endpoint: Endpoint, bound: FiniteDuration, report: String => Unit): Unit = {
    val production = EngineConfig.production(endpoint)
    val wire = HttpWire(endpoint, production.connectTimeout, AnswerBytes)
    try await(wire, endpoint.database, production.statements, bound, report, sleeping, () => java.util.UUID.randomUUID().toString)
    finally wire.close()
  }

  /** The wait's own time: a pause sleeps the nanoseconds it is asked for, as `DatabaseWait`'s does. The engine's pace
    * cuts a pause to whole milliseconds, which would end a wait up to a millisecond before its bound. */
  private val sleeping: Pace = new Pace {
    def nanos(): Long = System.nanoTime()
    def pause(duration: FiniteDuration): Unit = java.util.concurrent.TimeUnit.NANOSECONDS.sleep(duration.toNanos)
  }

  private enum Met {
    case Ready
    case Waited(code: String)
    case Refused(code: String)
  }
  private def named(status: Int, exception: Option[Int]): String = exception.fold(s"clickhouse-http-$status")(code => s"clickhouse-$code")
  private def met(answer: Answer[Long]): Met = answer match {
    case Answer.Done(Vector(1L)) => Met.Ready
    case Answer.Done(_) | Answer.Unreadable | Answer.Beyond => Met.Waited(Unreadable)
    case Answer.Lost(WireLost.Reason.Credential) => throw RuntimeFailure(CredentialFile)
    case Answer.Lost(_) => Met.Waited(Unreachable)
    case Answer.Failed(status, exception) if Away(status) => Met.Waited(named(status, exception))
    case Answer.Failed(status, exception) => Met.Refused(named(status, exception))
    // The probe names no snapshot: it cannot be refused one. Told as the failure it would be.
    case Answer.Expired => Met.Refused(named(500, Some(Statements.Expired)))
    // A constraint refuses a block, never this statement: told as the failure it would be.
    case Answer.Refused(_) => Met.Refused(named(500, Some(Answer.ViolatedConstraint.toInt)))
  }

  /** The wait over a given wire and time. */
  private[clickhouse] def await(wire: Wire, database: String, statements: StatementLimits, bound: FiniteDuration, report: String => Unit, pace: Pace,
      ids: () => String): Unit = {
    require(bound >= minimumBound && bound <= maximumBound, "invalid database wait bound")
    val client = new ClickHouseClient(wire, database, statements, ids)
    val start = pace.nanos()
    val deadline = start + bound.toNanos
    def remaining: FiniteDuration = (deadline - pace.nanos()).nanos
    @annotation.tailrec def loop(last: Option[String]): Unit = {
      val left = remaining
      if (left < minimumAttempt) {
        // A timed-out wait never ends before its bound: what a pause left of it is slept again.
        var rest = left
        while (rest > Duration.Zero) { pace.pause(rest); rest = remaining }
        throw ClickHouseWaitFailure(last.getOrElse(Unreachable), timedOut = true)
      }
      val answer = client.rows(Probe, left.min(attempt))(_.whole("ready"))
      // The wire ends an interrupted attempt as a lost one and keeps the interrupt: the wait ends, nothing is reported.
      if (Thread.interrupted()) throw new InterruptedException("the wait was interrupted")
      met(answer) match {
        case Met.Ready => if (last.nonEmpty) report(s"database-wait ready seconds=${(pace.nanos() - start).nanos.toSeconds}")
        case Met.Refused(code) => throw ClickHouseWaitFailure(code, timedOut = false)
        case Met.Waited(code) =>
          if (last.isEmpty) report(s"database-wait code=$code")
          val pause = remaining.min(interval)
          if (pause > Duration.Zero) pace.pause(pause)
          loop(Some(code))
      }
    }
    loop(None)
  }
}

/** What the start of a service names of this module's failures (`StartFailure.classify`): the engine's own
  * ([[ClickHouseFailure]]: `store-unavailable`, `store-fault`, `lease-ended`) and a start wait's
  * ([[ClickHouseWaitFailure]]: what the last attempt met, with whether the bound passed). Without it a start that the
  * engine fails is logged as `internal`. The four classes every store shares and the failures of the queue and of the
  * admission are named by the runtime itself. */
object ClickHouseStart {
  val known: StartFailure.Known = {
    case failure: ClickHouseFailure => (failure.code, failure.code)
    case failure: ClickHouseWaitFailure => (failure.code, failure.outcome)
  }
}
