package ponygirls.clickhouse

import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.runtime.{RuntimeFailure, StartFailure}
import scala.collection.mutable
import scala.concurrent.duration.*

/** A start's wait for its ClickHouse server ([[ClickHouseWait]]). The rule, which answers are waited out and which end
  * the wait, runs against a wire that answers as a case says and a clock the wait itself moves: no case sleeps. The
  * cases under `store.test` run the same wait against the owned server, its real answers and real time. */
final class ClickHouseWaitSuite extends ServerSuite {
  private val Ready = """{"ready":1}""" + "\n"
  /** A wire that answers each attempt by the next step, and the last step for every attempt after it. */
  private final class Answers(steps: (WireRequest => WireAnswer)*) extends Wire {
    val requests = mutable.ListBuffer.empty[WireRequest]
    def send(request: WireRequest): WireAnswer = {
      requests += request
      steps(math.min(requests.size, steps.size) - 1)(request)
    }
  }
  private val lost: WireRequest => WireAnswer = _ => throw WireLost(WireLost.Reason.Connection)
  private val ready: WireRequest => WireAnswer = Engines.answered(_, Ready)
  private def failed(status: Int, exception: Option[Int]): WireRequest => WireAnswer =
    request => WireAnswer(status, exception.map(_.toString), None, Engines.asked(request), "Code: text of the server".getBytes(UTF_8))
  /** One wait over `wire`: its outcome, its report lines and how far it moved the clock. */
  private def waited(wire: Wire, bound: FiniteDuration): (Either[Throwable, Unit], List[String], FiniteDuration) = {
    val (pace, lines) = (new ManualPace, mutable.ListBuffer.empty[String])
    val outcome = try Right(ClickHouseWait.await(wire, "service", ServerSuite.Statements, bound, lines += _, pace, ServerSuite.queryIds)) catch { case error: Exception => Left(error) }
    (outcome, lines.toList, pace.nanos().nanos)
  }

  test("the bound of a start that configures none is 120 seconds, a configured one is taken from one second to one hour, and the pause between two attempts is one second") {
    assertEquals((ClickHouseWait.defaultBound, ClickHouseWait.interval, ClickHouseWait.attempt), (120.seconds, 1.second, 5.seconds))
    assertEquals(Vector(999L, 1000L, 3600000L, 3600001L).map(ClickHouseWait.startWait), Vector(None, Some(1.second), Some(1.hour), None))
  }

  test("a server that answers is found by one statement, sent in the endpoint's database as the engine sends its statements, and nothing is reported") {
    val wire = new Answers(ready)
    assertEquals(waited(wire, 10.seconds), (Right(()), Nil, Duration.Zero))
    val sent = wire.requests.toList
    assertEquals(sent.map(request => new String(request.body, UTF_8)), List("SELECT 1 AS ready FORMAT JSONEachRow"))
    val settings = sent.head.query.toMap
    assertEquals((settings.get("database"), settings.get("wait_end_of_query"), settings.get("use_query_cache"), settings.contains("query_id")), (Some("service"), Some("1"), Some("0"), true))
  }

  test("a server that is not there is asked again after each pause until the bound, the wait ends at the bound and not after it, and only its first failure is reported") {
    val wire = new Answers(lost)
    val (outcome, lines, moved) = waited(wire, 10.seconds)
    assertEquals(outcome, Left(ClickHouseWaitFailure("clickhouse-unreachable", timedOut = true)))
    assertEquals((lines, moved), (List("database-wait code=clickhouse-unreachable"), 10.seconds))
    // An attempt each second, none awaited beyond the bound: five seconds at the most, and what is left of the bound.
    assertEquals(wire.requests.toList.map(_.within), List(5, 5, 5, 5, 5, 5, 4, 3, 2, 1).map(_.seconds))
  }

  test("a server that comes back is found by the next attempt, and the wait says how many seconds it took") {
    val wire = new Answers(lost, lost, lost, ready)
    assertEquals(waited(wire, 60.seconds), (Right(()), List("database-wait code=clickhouse-unreachable", "database-wait ready seconds=3"), 3.seconds))
    assertEquals(wire.requests.size, 4)
  }

  test("an answer that is not the server's is waited out: a 200 that does not name the statement, a 200 with another body, and the statuses by which an intermediary says its server is away") {
    val foreign: WireRequest => WireAnswer = _ => WireAnswer(200, None, None, None, Ready.getBytes(UTF_8))
    val other: WireRequest => WireAnswer = Engines.answered(_, "<html>a page</html>\n")
    assertEquals(waited(new Answers(foreign, ready), 60.seconds)._2, List("database-wait code=clickhouse-unreadable", "database-wait ready seconds=1"))
    assertEquals(waited(new Answers(other), 2.seconds)._1, Left(ClickHouseWaitFailure("clickhouse-unreadable", timedOut = true)))
    Vector(502, 503, 504).foreach { status =>
      assertEquals(waited(new Answers(failed(status, None), ready), 60.seconds), (Right(()), List(s"database-wait code=clickhouse-http-$status", "database-wait ready seconds=1"), 1.second))
    }
    // The server's own word that it cannot answer now names its exception code.
    assertEquals(waited(new Answers(failed(503, Some(202))), 2.seconds)._1, Left(ClickHouseWaitFailure("clickhouse-202", timedOut = true)))
  }

  test("an answer that waiting does not change ends the wait at once, with the server's exception code or the status, and without a pause or a report line") {
    val refusals = Vector((403, Some(516), "clickhouse-516"), (401, Some(194), "clickhouse-194"), (404, Some(81), "clickhouse-81"), (404, Some(115), "clickhouse-115"),
      (500, None, "clickhouse-http-500"), (404, None, "clickhouse-http-404"))
    refusals.foreach { (status, exception, code) =>
      val wire = new Answers(failed(status, exception), ready)
      assertEquals(waited(wire, 60.seconds), (Left(ClickHouseWaitFailure(code, timedOut = false)), Nil, Duration.Zero), code)
      assertEquals(wire.requests.size, 1, code)
    }
  }

  test("a password file that cannot be read ends the wait at once as the runtime's credential-file") {
    val wire = new Answers(_ => throw WireLost(WireLost.Reason.Credential), ready)
    assertEquals(waited(wire, 60.seconds), (Left(RuntimeFailure("credential-file")), Nil, Duration.Zero))
  }

  test("an interrupt ends the attempt in flight and the wait with it: nothing is reported and no further attempt is made") {
    // As the wire ends an exchange whose thread was interrupted: the attempt is lost and the interrupt is kept.
    val wire = new Answers(_ => { Thread.currentThread().interrupt(); throw WireLost(WireLost.Reason.Connection) }, ready)
    val (outcome, lines, moved) = waited(wire, 60.seconds)
    val interrupted = Thread.interrupted()
    assert(outcome.left.exists(_.isInstanceOf[InterruptedException]), outcome.toString)
    assertEquals((lines, moved, wire.requests.size, interrupted), (Nil, Duration.Zero, 1, false))
  }

  test("a password that cannot be the value of an HTTP header ends the wait at once as the runtime's credential-file: no attempt is sent, nothing is reported, and no text of the failure holds the password") {
    val password = "synthetic-пароль-not-a-secret"
    val file = java.nio.file.Files.createTempFile("clickhouse-wait-password", ".txt")
    try {
      java.nio.file.Files.writeString(file, password)
      val lines = mutable.ListBuffer.empty[String]
      // Nothing listens at the endpoint: a wait that sent an attempt would report it and go on for its bound.
      val endpoint = Endpoint(java.net.URI.create("http://127.0.0.1:1"), "service", "someone", Some(file))
      val failure = try { ClickHouseWait.await(endpoint, 60.seconds, lines += _); None } catch { case error: Exception => Some(error) }
      assertEquals((failure.collect { case RuntimeFailure(code) => code }, lines.toList), (Some("credential-file"), Nil))
      assert(failure.forall(error => !List(String.valueOf(error.getMessage), error.toString, String.valueOf(error.getCause)).exists(_.contains(password))))
    } finally java.nio.file.Files.delete(file)
  }

  test("a sleeper that wakes early does not end a timed-out wait before its bound") {
    // Time as a sleeper gives it that cuts a pause to whole milliseconds, with attempts that take 0.4 ms each.
    val clock = new java.util.concurrent.atomic.AtomicLong(0)
    val early = new Pace {
      def nanos(): Long = clock.get
      def pause(duration: FiniteDuration): Unit = { clock.addAndGet(math.max(duration.toMillis.millis.toNanos, 1000L)); () }
    }
    val away: Wire = _ => { clock.addAndGet(400.micros.toNanos); throw WireLost(WireLost.Reason.Connection) }
    val outcome = try Right(ClickHouseWait.await(away, "service", ServerSuite.Statements, 1.second, _ => (), early, ServerSuite.queryIds)) catch { case error: Exception => Left(error) }
    assertEquals(outcome, Left(ClickHouseWaitFailure("clickhouse-unreachable", timedOut = true)))
    assert(clock.get >= 1.second.toNanos, s"the wait ended ${(1.second.toNanos - clock.get).nanos} before its bound")
  }

  test("a start names the wait's failure and the engine's own by their codes; without the module's names they are internal") {
    def line(error: Throwable, known: StartFailure.Known): String = StartFailure.line("service", "database-wait", StartFailure.classify(error, known), None)
    assertEquals(line(ClickHouseWaitFailure("clickhouse-unreachable", timedOut = true), ClickHouseStart.known),
      "service failure stage=database-wait code=clickhouse-unreachable error=ClickHouseWaitFailure message=\"database-wait-timeout\"")
    assertEquals(line(ClickHouseWaitFailure("clickhouse-516", timedOut = false), ClickHouseStart.known),
      "service failure stage=database-wait code=clickhouse-516 error=ClickHouseWaitFailure message=\"database-unavailable\"")
    assertEquals(ClickHouseFailure.Kind.values.toVector.map(kind => line(new IllegalStateException("wrapped", ClickHouseFailure(kind)), ClickHouseStart.known)),
      Vector("lease-ended", "store-unavailable", "store-fault", "store-layout").map(code => s"service failure stage=database-wait code=$code error=ClickHouseFailure message=\"$code\""))
    assertEquals(line(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable), PartialFunction.empty),
      "service failure stage=database-wait code=internal error=ClickHouseFailure message=\"unexpected failure\"")
  }

  store.test("the owned server answers the wait at once; a database it does not have and a user it does not know end the wait at once with the server's codes") { db =>
    val lines = mutable.ListBuffer.empty[String]
    ClickHouseWait.await(db.endpoint, 1.second, lines += _)
    val absent = intercept[ClickHouseWaitFailure](ClickHouseWait.await(db.server.endpoint(db.name + "_absent"), 60.seconds, lines += _))
    val stranger = intercept[ClickHouseWaitFailure](ClickHouseWait.await(db.endpoint.copy(user = "nobody"), 60.seconds, lines += _))
    assertEquals((absent, stranger, lines.toList), (ClickHouseWaitFailure("clickhouse-81", timedOut = false), ClickHouseWaitFailure("clickhouse-516", timedOut = false), Nil))
  }

  // Real time against the server's own start, which the fixture's control command ends when the server answers.
  store.test("while the owned server is away the wait lasts its bound and ends as timed out; started during a wait, the server is found and the wait says so") { db =>
    db.server.kill()
    // Started by the wait's first report line: the server is away when the wait first asks, whatever the host does.
    val starter = new Thread(() => db.server.start())
    try {
      val lines = mutable.ListBuffer.empty[String]
      val started = System.nanoTime()
      val timedOut = intercept[ClickHouseWaitFailure](ClickHouseWait.await(db.endpoint, 1.second, lines += _))
      val lasted = (System.nanoTime() - started).nanos
      assertEquals((timedOut, lines.toList), (ClickHouseWaitFailure("clickhouse-unreachable", timedOut = true), List("database-wait code=clickhouse-unreachable")))
      assert(lasted >= 1.second, s"the wait ended after $lasted")
      lines.clear()
      ClickHouseWait.await(db.endpoint, 60.seconds, line => { lines += line; if (lines.size == 1) starter.start() })
      assertEquals(lines.head, "database-wait code=clickhouse-unreachable")
      assert(lines.size == 2 && lines(1).matches("database-wait ready seconds=[0-9]+"), lines.toList.toString)
    } finally {
      // The fixture's database is removed on a running server, whatever the case met.
      starter.join(60.seconds.toMillis)
      if (!db.direct.execute(Statement("SELECT 1 FORMAT JSONEachRow", Nil, Nil, Payload.Alone)).isInstanceOf[Answer.Done[?]]) db.server.start()
    }
  }
}
