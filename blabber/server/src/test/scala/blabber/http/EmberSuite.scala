package blabber.http

import blabber.api
import blabber.support.{ChatSuite, Fixtures}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import fs2.io.net.Network
import java.io.InputStream
import java.net.{InetSocketAddress, Socket, URI}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import org.http4s.ember.server.EmberServerBuilder
import scala.concurrent.duration.*

/** The routes behind the production listener (http4s Ember on a loopback socket), driven by another HTTP client. */
final class EmberSuite extends ChatSuite {
  private final class Listening(val routes: Routes, val address: InetSocketAddress, client: HttpClient) {
    private def uri(path: String): URI = URI.create(s"http://127.0.0.1:${address.getPort}$path")
    def get(path: String): IO[HttpResponse[String]] =
      IO.fromCompletableFuture(IO(client.sendAsync(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString())))
    def post(operation: String, token: String, body: String): IO[HttpResponse[String]] =
      IO.fromCompletableFuture(IO(client.sendAsync(HttpRequest.newBuilder(uri("/api/v1/" + operation)).header("Authorization", "Bearer " + token)
        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())))
  }
  private val listening: Resource[IO, Listening] = for {
    routes <- Routes.create(Fixtures.limits)
    // As Main builds it: the listener's connections are watched.
    server <- EmberServerBuilder.default[IO](using IO.asyncForIO, routes.connections.network(Network[IO])).withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get)
      .withShutdownTimeout(1.second).withMaxConnections(16).withHttpWebSocketApp(routes.http.app).build
    // The fixture's own client, closed before the server stops. `close` alone waits for the requests in flight, and a long
    // poll that a failing case left behind never ends: those are aborted first.
    client <- Resource.make(IO(HttpClient.newHttpClient()))(client => IO.blocking { client.shutdownNow(); client.close() })
  } yield new Listening(routes, server.addressIp4s.toInetSocketAddress, client)
  private def check(name: String)(body: Listening => IO[Unit]): Unit = test(name) { run(listening.use(body)) }

  private def pull(waitMs: Int): String = s"""{"room":"deploy-sync","sessionKey":"pi:b1","after":0,"limit":50,"waitMs":$waitMs,"activity":"Idle"}"""
  private def attach(session: String, nick: String): String =
    s"""{"room":"deploy-sync","sessionKey":"$session","agent":{"username":"","hostname":"","harness":"pi","sessionId":"${session.stripPrefix("pi:")}","model":"","effort":""},"nick":"$nick","about":"","accept":"Room","topic":null}"""

  check("a long poll over a socket returns when a post commits") { server => for {
    health <- server.get("/api/v1/health")
    _ = assertEquals((health.statusCode, health.body == """{"ok":true}"""), (200, true))
    _ <- server.post("attach", Accounts.Alice, attach("pi:a1", "api"))
    _ <- server.post("attach", Accounts.Bob, attach("pi:b1", "reviewer"))
    waiting <- server.post("pull", Accounts.Bob, pull(25000)).start
    _ <- eventually("the pull waits")(server.routes.world.signals.subscribers("deploy-sync").map(_ == 1))
    posted <- server.post("post", Accounts.Alice, """{"room":"deploy-sync","sessionKey":"pi:a1","to":[],"body":"over the wire","replyTo":null,"requestId":"r1"}""")
    _ = assertEquals(posted.statusCode, 200)
    reply <- waiting.joinWithNever
    result = api.PullResult.codecJson.decode(Wire.ctx, io.circe.parser.parse(reply.body).fold(throw _, identity)).fold(throw _, identity)
    _ = assertEquals((reply.statusCode, result.messages.map(_.body.hashCode), result.next), (200, List("over the wire".hashCode), 1))
  } yield () }

  check("a request larger than the bound is refused over a socket") { server => for {
    reply <- server.post("post", Accounts.Alice, "{\"body\":\"" + "x" * Http.maxRequestBytes(Fixtures.limits) + "\"}")
    _ = assertEquals((reply.statusCode, reply.body == """{"code":"too-large","message":"request too large","reason":null}"""), (413, true))
  } yield () }

  private def request(operation: String, token: String, body: String): Array[Byte] = {
    val bytes = body.getBytes(StandardCharsets.UTF_8)
    s"POST /api/v1/$operation HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer $token\r\nContent-Type: application/json\r\nContent-Length: ${bytes.length}\r\n\r\n"
      .getBytes(StandardCharsets.US_ASCII) ++ bytes
  }
  /** One response of a connection that stays open: its status line and body. */
  private def response(input: InputStream): (String, String) = {
    val head = new StringBuilder
    while (!head.endsWith("\r\n\r\n")) {
      val next = input.read()
      if (next < 0) fail("the connection ended inside a response head")
      head.append(next.toChar)
    }
    val lines = head.toString.linesIterator.toVector
    val length = lines.collectFirst { case line if line.toLowerCase.startsWith("content-length:") => line.drop(15).trim.toInt }.getOrElse(fail("no Content-Length"))
    (lines.head, new String(input.readNBytes(length), StandardCharsets.UTF_8))
  }
  private def connect(server: Listening): IO[Socket] = IO.blocking(new Socket("127.0.0.1", server.address.getPort))
  private def write(socket: Socket, bytes: Array[Byte]): IO[Unit] = IO.blocking { socket.getOutputStream.write(bytes); socket.getOutputStream.flush() }

  check("a client that disconnects from a long poll leaves no waiter behind, without the pull's time passing") { server => for {
    // Attached in process: the socket below is the listener's only connection.
    _ <- server.routes.attach(Accounts.Bob, "pi:b1", "reviewer")
    socket <- connect(server)
    _ <- write(socket, request("pull", Accounts.Bob, pull(25000)))
    _ <- eventually("the pull waits")((server.routes.world.signals.subscribers("deploy-sync"), server.routes.world.time.sleepers).mapN((subscribers, timers) => subscribers == 1 && timers.size == 1))
    _ <- IO.blocking(socket.close())
    _ <- eventually("the waiter is gone")((server.routes.world.signals.rooms, server.routes.world.time.sleepers, server.routes.world.store.used).mapN((rooms, timers, used) =>
      rooms == 0 && timers.isEmpty && used.open == 0))
    now <- server.routes.world.time.now
    _ = assertEquals(now, Fixtures.Start)
    _ <- eventually("the pull is logged as closed by its client")(server.routes.lines.get.map(_.exists(line => line.contains("\"route\":\"pull\"") && line.contains("\"status\":499"))))
    _ <- eventually("the connection is forgotten")(server.routes.connections.count.map(_ == 0))
  } yield () }

  check("a client that disconnects after its next request was read ahead leaves no waiter behind either") { server => for {
    // Attached in process: the socket below is the listener's only connection.
    _ <- server.routes.attach(Accounts.Bob, "pi:b1", "reviewer")
    socket <- connect(server)
    _ <- write(socket, request("pull", Accounts.Bob, pull(25000)))
    _ <- eventually("the pull waits")((server.routes.world.signals.subscribers("deploy-sync"), server.routes.world.time.sleepers).mapN((subscribers, timers) => subscribers == 1 && timers.size == 1))
    // Two pipelined requests, sent apart: the watch has read them and still reads.
    next = request("roster", Accounts.Bob, """{"room":"deploy-sync"}""")
    _ <- write(socket, next)
    _ <- eventually("the first request is read ahead")(server.routes.connections.readAhead.map(_ == next.length))
    _ <- write(socket, next)
    _ <- eventually("the second request is read ahead")(server.routes.connections.readAhead.map(_ == 2 * next.length))
    waiting <- (server.routes.world.signals.subscribers("deploy-sync"), server.routes.world.time.sleepers.map(_.size)).tupled
    _ = assertEquals(waiting, (1, 1))
    _ <- IO.blocking(socket.close())
    _ <- eventually("the waiter is gone")((server.routes.world.signals.rooms, server.routes.world.time.sleepers).mapN((rooms, timers) => rooms == 0 && timers.isEmpty))
    now <- server.routes.world.time.now
    _ = assertEquals(now, Fixtures.Start)
    _ <- eventually("the connection is forgotten")(server.routes.connections.count.map(_ == 0))
  } yield () }

  check("read-ahead is bounded: a client that keeps sending while its poll waits is not buffered beyond the bound") { server => for {
    _ <- server.post("attach", Accounts.Bob, attach("pi:b1", "reviewer"))
    socket <- connect(server)
    _ <- write(socket, request("pull", Accounts.Bob, pull(25000)))
    _ <- eventually("the pull waits")(server.routes.world.signals.subscribers("deploy-sync").map(_ == 1))
    // Twice the bound, sent from a thread of its own: the server stops reading at the bound and the rest waits in the socket.
    sender <- IO.blocking(try socket.getOutputStream.write(new Array[Byte](2 * Connections.ReadAheadBytes)) catch { case _: java.io.IOException => () }).start
    // At the bound the watch stops: nothing reads the socket any more, so nothing more can be held.
    _ <- eventually("the watch has stopped at the bound")((server.routes.connections.readAhead, server.routes.connections.watching).mapN((bytes, watches) =>
      bytes == Connections.ReadAheadBytes && watches == 0))
    _ <- IO.blocking(socket.close()) *> sender.joinWithNever
  } yield () }

  check("a connection whose long poll was answered serves its next requests, also one sent while the poll was waiting") { server => for {
    // Attached, and posted below, in process: the socket is the listener's only connection.
    _ <- server.routes.attach(Accounts.Alice, "pi:a1", "api")
    _ <- server.routes.attach(Accounts.Bob, "pi:b1", "reviewer")
    socket <- connect(server)
    // The second request arrives while the server waits in the first: the watch reads it and hands it on.
    _ <- write(socket, request("pull", Accounts.Bob, pull(25000)))
    _ <- eventually("the pull waits")(server.routes.world.signals.subscribers("deploy-sync").map(_ == 1))
    _ <- write(socket, request("roster", Accounts.Bob, """{"room":"deploy-sync"}"""))
    _ <- server.routes.post(Accounts.Alice, "pi:a1", "first")
    pulled <- IO.blocking(response(socket.getInputStream))
    _ = assert(pulled._1.startsWith("HTTP/1.1 200") && pulled._2.contains("\"body\":\"first\""), pulled.toString)
    roster <- IO.blocking(response(socket.getInputStream))
    _ = assert(roster._1.startsWith("HTTP/1.1 200") && roster._2.contains("\"handle\":\"bob/reviewer\""), roster.toString)
    // And a request sent after the answers, on the same connection, after a second poll that timed out.
    _ <- write(socket, request("pull", Accounts.Bob, pull(25000).replace("\"after\":0", "\"after\":1")))
    _ <- eventually("the second pull waits")(server.routes.world.time.sleepers.map(_.size == 1))
    _ <- server.routes.world.time.advance(25.seconds)
    empty <- IO.blocking(response(socket.getInputStream))
    _ = assert(empty._1.startsWith("HTTP/1.1 200") && empty._2.contains("\"messages\":[]"), empty.toString)
    _ <- write(socket, request("roster", Accounts.Bob, """{"room":"deploy-sync"}"""))
    again <- IO.blocking(response(socket.getInputStream))
    _ = assert(again._1.startsWith("HTTP/1.1 200"), again.toString)
    _ <- IO.blocking(socket.close())
    _ <- eventually("the connection is forgotten")(server.routes.connections.count.map(_ == 0))
  } yield () }
}
