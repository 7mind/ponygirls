package blabber.http

import blabber.api
import blabber.support.{ChatSuite, Fixtures}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import java.net.{InetSocketAddress, Socket, URI}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import org.http4s.ember.server.EmberServerBuilder
import scala.concurrent.duration.*

/** The routes behind the production listener (http4s Ember on a loopback socket), driven by another HTTP client. */
final class EmberSuite extends ChatSuite {
  private final class Listening(val routes: Routes, val address: InetSocketAddress) {
    private val client = HttpClient.newHttpClient()
    private def uri(path: String): URI = URI.create(s"http://127.0.0.1:${address.getPort}$path")
    def get(path: String): IO[HttpResponse[String]] =
      IO.fromCompletableFuture(IO(client.sendAsync(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString())))
    def post(operation: String, token: String, body: String): IO[HttpResponse[String]] =
      IO.fromCompletableFuture(IO(client.sendAsync(HttpRequest.newBuilder(uri("/api/v1/" + operation)).header("Authorization", "Bearer " + token)
        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())))
  }
  private val listening: Resource[IO, Listening] = for {
    routes <- Resource.eval(Routes.create(Fixtures.limits))
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get)
      .withShutdownTimeout(1.second).withMaxConnections(16).withHttpApp(routes.http.app).build
  } yield new Listening(routes, server.addressIp4s.toInetSocketAddress)
  private def check(name: String)(body: Listening => IO[Unit]): Unit = test(name) { run(listening.use(body)) }

  private def pull(waitMs: Int): String = s"""{"room":"deploy-sync","sessionKey":"pi:b1","after":0,"limit":50,"waitMs":$waitMs,"activity":"Idle"}"""
  private def attach(session: String, nick: String): String =
    s"""{"room":"deploy-sync","sessionKey":"$session","agent":{"username":"","hostname":"","harness":"pi","sessionId":"${session.stripPrefix("pi:")}","model":"","effort":""},"nick":"$nick","about":"","accept":"Room","topic":null}"""

  check("a long poll over a socket returns when a post commits") { server => for {
    health <- server.get("/api/v1/health")
    _ = assertEquals((health.statusCode, health.body), (200, """{"ok":true}"""))
    _ <- server.post("attach", Accounts.Alice, attach("pi:a1", "api"))
    _ <- server.post("attach", Accounts.Bob, attach("pi:b1", "reviewer"))
    waiting <- server.post("pull", Accounts.Bob, pull(25000)).start
    _ <- eventually("the pull waits")(server.routes.world.signals.subscribers("deploy-sync").map(_ == 1))
    posted <- server.post("post", Accounts.Alice, """{"room":"deploy-sync","sessionKey":"pi:a1","to":[],"body":"over the wire","replyTo":null,"requestId":"r1"}""")
    _ = assertEquals(posted.statusCode, 200, posted.body)
    reply <- waiting.joinWithNever
    result = api.PullResult.codecJson.decode(Wire.ctx, io.circe.parser.parse(reply.body).fold(throw _, identity)).fold(throw _, identity)
    _ = assertEquals((reply.statusCode, result.messages.map(_.body), result.next), (200, List("over the wire"), 1))
  } yield () }

  check("a request larger than the bound is refused over a socket") { server => for {
    reply <- server.post("post", Accounts.Alice, "{\"body\":\"" + "x" * Http.maxRequestBytes(Fixtures.limits) + "\"}")
    _ = assertEquals((reply.statusCode, reply.body), (413, """{"code":"too-large","message":"request too large"}"""))
  } yield () }

  // Ember 0.23.38 does not cancel a handler whose client went away (observed here: the waiter stayed until the clock
  // moved). The service ends a cancelled pull at once (the contract's cancellation case); behind Ember a disconnected
  // client's pull ends when its waitMs has passed, holding a signal subscription and a timer but no transaction.
  check("the pull of a client that disconnected ends when its waitMs has passed and leaves nothing behind") { server =>
    val body = pull(25000).getBytes(StandardCharsets.UTF_8)
    val head = s"POST /api/v1/pull HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer ${Accounts.Bob}\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n"
    for {
      _ <- server.post("attach", Accounts.Bob, attach("pi:b1", "reviewer"))
      socket <- IO.blocking {
        val socket = new Socket("127.0.0.1", server.address.getPort)
        socket.getOutputStream.write(head.getBytes(StandardCharsets.US_ASCII) ++ body)
        socket.getOutputStream.flush()
        socket
      }
      _ <- eventually("the pull waits")(server.routes.world.signals.subscribers("deploy-sync").map(_ == 1))
      _ <- IO.blocking(socket.close())
      used <- server.routes.world.store.used
      _ = assertEquals(used.open, 0)
      _ <- server.routes.world.time.advance(25.seconds)
      _ <- eventually("the waiter is gone")((server.routes.world.signals.rooms, server.routes.world.time.sleepers).mapN((rooms, timers) => rooms == 0 && timers.isEmpty))
    } yield ()
  }
}
