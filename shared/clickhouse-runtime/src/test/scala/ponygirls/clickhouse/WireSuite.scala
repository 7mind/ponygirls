package ponygirls.clickhouse

import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import scala.concurrent.duration.*

/** The HTTP wire against a scripted server, no ClickHouse: what it sends, that it sends it once, and its deadline. */
final class WireSuite extends munit.FunSuite {
  private val Body = "SELECT 1".getBytes(StandardCharsets.UTF_8)
  private def request(within: FiniteDuration): WireRequest = WireRequest(List("database" -> "d"), Body, None, within)
  private def lost(send: => WireAnswer): Option[WireLost.Reason] = try { send; None } catch { case lost: WireLost => Some(lost.reason) }
  private def wire(server: FakeServer): HttpWire = HttpWire(Endpoint(server.uri, "d", "someone", None), 5.seconds, 1024)

  test("the wire's rule for the characters of a password is the JDK client's rule for the value of a header, and a user it could not carry is no endpoint") {
    val characters = (0 to 0x2FF).map(_.toChar)
    val builder = HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:1/"))
    val refused = characters.filter(c => try { builder.header("X-Probe", s"a${c}b"); false } catch { case _: IllegalArgumentException => true })
    assertEquals(characters.filterNot(HttpWire.headerCharacter).map(_.toInt), refused.map(_.toInt))
    def user(name: String): Endpoint = Endpoint(java.net.URI.create("http://127.0.0.1:8123"), "d", name, None)
    user("someone").validate()
    Vector("пользователь", "some\u0001one", "some\tone", "some\u007fone").foreach(name => intercept[IllegalArgumentException](user(name).validate()))
  }

  test("a password that cannot be the value of an HTTP header is a credential that cannot be used: the statement is not sent, no connection is opened, and no text of the failure holds the password") {
    Vector("synthetic-пароль-not-a-secret", "synthetic\u0001control-not-a-secret", "synthetic\u007fdelete-not-a-secret").foreach { password =>
      val file = Files.createTempFile("clickhouse-wire-password", ".txt")
      try {
        Files.writeString(file, password)
        val server = new FakeServer((_, _) => FakeServer.Reply.Close)
        val http = HttpWire(Endpoint(server.uri, "d", "someone", Some(file)), 5.seconds, 1024)
        val failure = try { http.send(request(5.seconds)); None } catch { case error: Throwable => Some(error) }
        http.close()
        server.close()
        assertEquals(failure.collect { case lost: WireLost => lost.reason }, Some(WireLost.Reason.Credential))
        val texts = Iterator.iterate(failure.get)(_.getCause).takeWhile(_ != null).take(16).flatMap(error => List(String.valueOf(error.getMessage), error.toString)).toList
        assert(!texts.exists(_.contains(password)))
        assertEquals((server.connections.get, server.calls.size), (0, 0))
      } finally Files.delete(file)
    }
  }

  test("a statement whose connection closes without an answer is lost and was sent once") {
    val server = new FakeServer((_, _) => FakeServer.Reply.Close)
    val http = wire(server)
    assertEquals(lost(http.send(request(5.seconds))), Some(WireLost.Reason.Connection))
    http.close()
    server.close()
    assertEquals((server.connections.get, server.calls.map(_.method), server.incomplete.get), (1, List("POST"), 0))
  }

  // The case in which the JDK client repeats a request on its own: a kept connection that the server closes after the
  // request was written to it and before any answer.
  private def expiredConnection(second: (HttpWire, WireRequest) => WireAnswer): (Option[WireLost.Reason], FakeServer) = {
    val server = new FakeServer((index, _) => if (index == 2) FakeServer.Reply.Close else FakeServer.ok)
    val http = wire(server)
    assertEquals(http.send(request(5.seconds)).status, 200)
    val outcome = lost(second(http, request(5.seconds)))
    http.close()
    server.close()
    (outcome, server)
  }

  test("a statement written to a kept connection that then closes is lost and is not sent again") {
    val (outcome, server) = expiredConnection(_.send(_))
    assertEquals(outcome, Some(WireLost.Reason.Connection))
    assertEquals((server.connections.get, server.calls.size, server.incomplete.get), (1, 2, 0))
  }

  test("where the JDK client repeats a request (a GET), the body that is sent once makes the repeat incomplete") {
    // The control: the same case with the JDK client alone. It sends the request again on a new connection.
    val control = new FakeServer((index, _) => if (index == 2) FakeServer.Reply.Close else FakeServer.ok)
    val jdk = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    def get(): Int = jdk.send(HttpRequest.newBuilder(control.uri).method("GET", HttpRequest.BodyPublishers.ofByteArray(Body)).build(),
      HttpResponse.BodyHandlers.discarding()).statusCode
    assertEquals((get(), get()), (200, 200))
    jdk.close()
    control.close()
    assertEquals((control.connections.get, control.calls.size), (2, 3), "the JDK client did not repeat the GET: the case no longer provokes a repeat")

    // The wire, made to send a GET: the client opens the second connection, and the statement does not arrive on it.
    val (outcome, server) = expiredConnection(_.exchange("GET", _))
    assertEquals(outcome, Some(WireLost.Reason.Connection))
    assertEquals((server.connections.get, server.calls.size, server.incomplete.get), (2, 2, 1))
  }

  test("a request with a bound of its own for its answer is held to that bound and not to the wire's: a body within it is read whole though it is beyond the wire's bound, a longer one is told with the status and the headers it came with and without its body, and a request without one fails beyond the wire's bound") {
    val long = "x" * 4000
    val server = new FakeServer((index, _) => if (index == 3) FakeServer.Reply.Status(500, Some("60"), Some("asked"), long) else FakeServer.Reply.Status(200, None, Some("asked"), long))
    // The wire's own bound is 1 024 bytes.
    val http = wire(server)
    def told(answer: WireAnswer): (Int, Option[String], Option[String], Int, Boolean) = (answer.status, answer.exceptionCode, answer.queryId, answer.body.length, answer.beyond)
    val within = told(http.send(request(5.seconds).copy(most = Some(4000))))
    val beyond = told(http.send(request(5.seconds).copy(most = Some(3999))))
    val refused = told(http.send(request(5.seconds).copy(most = Some(100))))
    val unbounded = lost(http.send(request(5.seconds)))
    val small = told(http.send(request(5.seconds).copy(most = Some(1))))
    http.close()
    server.close()
    // A refusal is told with its text whatever the request's bound for its rows: the text says what was refused.
    assertEquals((within, beyond, refused), ((200, None, Some("asked"), 4000, false), (200, None, Some("asked"), 0, true), (500, Some("60"), Some("asked"), 4000, false)))
    assertEquals((unbounded, small), (Some(WireLost.Reason.Connection), (200, None, Some("asked"), 0, true)))
    assertEquals(server.calls.size, 5, "each request was sent once")
  }

  test("the wait for an answer ends at the request's deadline and not before") {
    val server = new FakeServer((_, _) => FakeServer.Reply.Silence)
    val http = wire(server)
    val within = 300.millis
    val started = System.nanoTime()
    assertEquals(lost(http.send(request(within))), Some(WireLost.Reason.Deadline))
    val elapsed = (System.nanoTime() - started).nanos
    http.close()
    server.close()
    // Not before the deadline; that the deadline ended the wait is told by its reason, and the server never answers.
    assert(elapsed >= within, s"gave up after $elapsed, before the request's deadline")
    assertEquals(server.calls.size, 1)
  }

  test("the user and the password of the file travel as headers; an unreadable file loses the request before it is sent") {
    val file = Files.createTempFile("ponygirls-ch-password-", "")
    try {
      Files.writeString(file, "a secret\n")
      val server = new FakeServer((_, _) => FakeServer.ok)
      val http = HttpWire(Endpoint(server.uri, "d", "someone", Some(file)), 5.seconds, 1024)
      assertEquals(http.send(request(5.seconds)).status, 200)
      Files.delete(file)
      assertEquals(lost(http.send(request(5.seconds))), Some(WireLost.Reason.Credential))
      http.close()
      server.close()
      assertEquals(server.calls.map(call => (call.headers.get("x-clickhouse-user"), call.headers.get("x-clickhouse-key"), call.target, call.text)),
        List((Some("someone"), Some("a secret"), "/?database=d", "SELECT 1")))
    } finally { Files.deleteIfExists(file); () }
  }

  test("the line of a request as the wire sends it is the line the server's limits are held against: each name and value in its encoded form, joined as the request's target") {
    val server = new FakeServer((_, _) => FakeServer.ok)
    val http = wire(server)
    val odd = WireRequest(List("database" -> "d", "param_key" -> "a b\\n\t\u00e9\ud83d\ude00\u20ac/~*-._+&=%", "odd name \u00e9" -> "", "query" -> "SELECT {key:String}"), Body, None, 5.seconds)
    assertEquals(http.send(odd).status, 200)
    http.close()
    server.close()
    assertEquals(server.calls.map(_.target), List(odd.target))
    assertEquals(odd.target, "/?database=d&param_key=a+b%5Cn%09%C3%A9%F0%9F%98%80%E2%82%AC%2F%7E*-._%2B%26%3D%25&odd+name+%C3%A9=&query=SELECT+%7Bkey%3AString%7D")
  }

  test("the status, the exception code, the query id and the body of an answer are returned; a body above the bound is not accepted") {
    val server = new FakeServer((index, _) => index match {
      case 1 => FakeServer.Reply.Status(500, Some("469"), Some("asked-1"), "refused")
      case 2 => FakeServer.ok
      case _ => FakeServer.Reply.Status(200, None, None, "x" * 1025)
    })
    val http = wire(server)
    val answer = http.send(request(5.seconds))
    assertEquals((answer.status, answer.exceptionCode, answer.queryId, new String(answer.body, StandardCharsets.UTF_8)), (500, Some("469"), Some("asked-1"), "refused"))
    val bare = http.send(request(5.seconds))
    assertEquals((bare.status, bare.exceptionCode, bare.queryId, bare.body.length), (200, None, None, 0))
    assertEquals(lost(http.send(request(5.seconds))), Some(WireLost.Reason.Connection))
    http.close()
    server.close()
  }

  test("an endpoint with credentials or a path in its URI, or a database that is not a plain name, is refused") {
    def invalid(uri: String, database: String): Boolean =
      try { Endpoint(java.net.URI.create(uri), database, "someone", None).validate(); false } catch { case _: IllegalArgumentException => true }
    assert(!invalid("http://127.0.0.1:8123", "service_1"))
    assert(invalid("http://user:secret@127.0.0.1:8123", "service"))
    assert(invalid("http://127.0.0.1:8123/?password=secret", "service"))
    assert(invalid("http://127.0.0.1:8123/path", "service"))
    assert(invalid("ftp://127.0.0.1", "service"))
    assert(invalid("http://127.0.0.1:8123", "a.b"))
    assert(invalid("http://127.0.0.1:8123", "a'b"))
  }

  test("the wire's bound for an answer is not on a refusal: the server's status and its exception code are told whatever the length of its text, of which 4 096 bytes are kept; rows beyond the bound still fail the exchange") {
    val long = "x" * 5000
    val server = new FakeServer((index, _) => index match {
      case 1 => FakeServer.Reply.Status(500, Some("395"), Some("asked"), long)
      // An error that the server reports under status 200, as it does when progress travels in the headers.
      case 2 => FakeServer.Reply.Status(200, Some("469"), Some("asked"), long)
      case _ => FakeServer.Reply.Status(200, None, Some("asked"), long)
    })
    // The wire's own bound is 1 024 bytes.
    val http = wire(server)
    def told(answer: WireAnswer): (Int, Option[String], Option[String], Int, Boolean) = (answer.status, answer.exceptionCode, answer.queryId, answer.body.length, answer.beyond)
    val refused = told(http.send(request(5.seconds)))
    val reported = told(http.send(request(5.seconds)))
    val rows = lost(http.send(request(5.seconds)))
    http.close()
    server.close()
    assertEquals((refused, reported), ((500, Some("395"), Some("asked"), HttpWire.RefusalBytes, false), (200, Some("469"), Some("asked"), HttpWire.RefusalBytes, false)))
    assertEquals(rows, Some(WireLost.Reason.Connection))
  }
}
