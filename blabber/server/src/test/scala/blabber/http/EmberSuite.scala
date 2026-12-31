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
import ponygirls.wire.Ueba
import scala.concurrent.duration.*

/** The routes behind the production listener (http4s Ember on a loopback socket), driven by another HTTP client. */
final class EmberSuite extends ChatSuite {
  private final class Listening(val routes: Routes, val address: InetSocketAddress, client: HttpClient) {
    private def uri(path: String): URI = URI.create(s"http://127.0.0.1:${address.getPort}$path")
    private def send(request: HttpRequest): IO[HttpResponse[Array[Byte]]] =
      IO.fromCompletableFuture(IO(client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())))
    def get(path: String, accept: String = Ueba.MediaType): IO[HttpResponse[Array[Byte]]] =
      send(HttpRequest.newBuilder(uri(path)).header("Accept", accept).GET().build())
    def post(operation: String, token: String, body: Array[Byte], mediaType: String = Ueba.MediaType): IO[HttpResponse[Array[Byte]]] =
      send(HttpRequest.newBuilder(uri("/api/v1/" + operation)).header("Authorization", "Bearer " + token).header("Accept", Ueba.MediaType)
        .header("Content-Type", mediaType).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build())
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

  private def pull(waitMs: Int, after: Int = 0): Array[Byte] =
    Ueba.encode(api.PullRequest.codecUeba, api.PullRequest("deploy-sync", "pi:b1", after, 50, waitMs, api.Activity.Idle))
  private def attach(session: String, nick: String): Array[Byte] = Ueba.encode(api.AttachRequest.codecUeba,
    api.AttachRequest("deploy-sync", session, api.AgentInfo("", "", "pi", session.stripPrefix("pi:"), "", ""), nick, "", api.Accept.Room, None))
  private def rosterRequest: Array[Byte] = Ueba.encode(api.RosterRequest.codecUeba, api.RosterRequest("deploy-sync"))

  check("over the listener, old discovery and JSON posts are rejected without an effect or a typed receipt") { server => for {
    old <- server.get("/api/versions", "application/json")
    post <- server.post("attach", Accounts.Alice, "{}".getBytes(StandardCharsets.UTF_8), "application/json")
    _ = assertEquals((old.statusCode, post.statusCode), (406, 415))
    _ = List(old, post).foreach { reply =>
      assertEquals((reply.body.length, reply.headers.firstValue("Cache-Control").orElse("")), (0, "no-store"))
    }
    rooms <- server.routes.world.service.rooms(Fixtures.Root)
    _ = assertEquals(rooms, Vector.empty)
  } yield () }

  check("a long poll over a socket returns when a post commits") { server => for {
    health <- server.get("/api/v1/health")
    _ = assertEquals((health.statusCode, Ueba.decode(api.Ack.codecUeba, health.body).toOption), (200, Some(api.Ack(true))))
    _ <- server.post("attach", Accounts.Alice, attach("pi:a1", "api"))
    _ <- server.post("attach", Accounts.Bob, attach("pi:b1", "reviewer"))
    waiting <- server.post("pull", Accounts.Bob, pull(25000)).start
    _ <- eventually("the pull waits")(server.routes.world.signals.subscribers("deploy-sync").map(_ == 1))
    text = "over the wire 🐴" * 12
    posted <- server.post("post", Accounts.Alice, Ueba.encode(api.PostRequest.codecUeba, api.PostRequest("deploy-sync", "pi:a1", Nil, text, None, "r1")))
    _ = assertEquals(posted.statusCode, 200)
    reply <- waiting.joinWithNever
    _ = assertEquals(reply.headers.firstValue("Content-Type").orElse(""), Ueba.MediaType)
    _ = assertEquals(reply.headers.firstValueAsLong("Content-Length").orElse(-1L), reply.body.length.toLong)
    result = Ueba.decode(api.PullResult.codecUeba, reply.body).fold(throw _, identity)
    _ = assertEquals((reply.statusCode, result.messages.map(_.body.hashCode), result.next), (200, List(text.hashCode), 1))
  } yield () }

  check("a request larger than the bound is refused over a socket") { server => for {
    reply <- server.post("post", Accounts.Alice, new Array[Byte](Http.maxRequestBytes(Fixtures.limits) + 1))
    _ = assertEquals((reply.statusCode, Ueba.decode(api.Failure.codecUeba, reply.body).toOption), (413, Some(api.Failure("too-large", "request too large", None))))
  } yield () }

  private def request(operation: String, token: String, bytes: Array[Byte]): Array[Byte] = {
    s"POST /api/v1/$operation HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer $token\r\nAccept: ${Ueba.MediaType}\r\nContent-Type: ${Ueba.MediaType}\r\nContent-Length: ${bytes.length}\r\n\r\n"
      .getBytes(StandardCharsets.US_ASCII) ++ bytes
  }
  /** One response, including the status line and headers. */
  private def response(input: InputStream): (String, Array[Byte]) = {
    val head = new StringBuilder
    while (!head.endsWith("\r\n\r\n")) {
      val next = input.read()
      if (next < 0) fail("the connection ended inside a response head")
      head.append(next.toChar)
    }
    val lines = head.toString.linesIterator.toVector
    val length = lines.collectFirst { case line if line.toLowerCase.startsWith("content-length:") => line.drop(15).trim.toInt }.getOrElse(fail("no Content-Length"))
    assert(lines.exists(_.equalsIgnoreCase(s"Content-Type: ${Ueba.MediaType}")))
    (head.toString, input.readNBytes(length))
  }
  private def connect(server: Listening): IO[Socket] = IO.blocking(new Socket("127.0.0.1", server.address.getPort))
  private def write(socket: Socket, bytes: Array[Byte]): IO[Unit] = IO.blocking { socket.getOutputStream.write(bytes); socket.getOutputStream.flush() }

  // Regression: a client reused a connection that advertised keep-alive after a partially read search, and was reset.
  check("a fully read chunked refusal permits reuse; an over-bound chunked body is answered with 413 and closes the connection") { server =>
    // Too large for search, but history must read all of it before refusing it as an invalid DTO.
    val bytes = new Array[Byte](24 * 1024)
    def chunked(operation: String): Array[Byte] =
      (s"POST /api/v1/$operation HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer ${Accounts.Alice}\r\n" +
        s"Accept: ${Ueba.MediaType}\r\nContent-Type: ${Ueba.MediaType}\r\nConnection: keep-alive\r\nTransfer-Encoding: chunked\r\n\r\n${bytes.length.toHexString}\r\n")
        .getBytes(StandardCharsets.US_ASCII) ++ bytes ++ "\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII)
    Resource.make(connect(server))(socket => IO.blocking(socket.close())).use { socket => for {
      _ <- write(socket, chunked("history"))
      invalid <- IO.blocking(response(socket.getInputStream))
      _ = assert(invalid._1.startsWith("HTTP/1.1 400") && Ueba.decode(api.Failure.codecUeba, invalid._2).exists(_.code == "invalid"))
      _ <- write(socket, chunked("search"))
      refused <- IO.blocking(response(socket.getInputStream))
      _ = assert(refused._1.startsWith("HTTP/1.1 413") && Ueba.decode(api.Failure.codecUeba, refused._2).exists(_.code == "too-large"))
      _ = assertEquals(refused._1.linesIterator.map(_.toLowerCase).filter(_.startsWith("connection:")).toList, List("connection: close"))
      _ <- eventually("the server closed the interrupted upload")(server.routes.connections.count.map(_ == 0))
    } yield () }
  }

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
    next = request("roster", Accounts.Bob, rosterRequest)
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
    _ <- write(socket, request("roster", Accounts.Bob, rosterRequest))
    _ <- server.routes.post(Accounts.Alice, "pi:a1", "first")
    pulled <- IO.blocking(response(socket.getInputStream))
    _ = assert(pulled._1.startsWith("HTTP/1.1 200") && Ueba.decode(api.PullResult.codecUeba, pulled._2).exists(_.messages.exists(_.body == "first")), pulled.toString)
    roster <- IO.blocking(response(socket.getInputStream))
    _ = assert(roster._1.startsWith("HTTP/1.1 200") && Ueba.decode(api.RosterResult.codecUeba, roster._2).exists(_.participants.exists(_.handle == "bob/reviewer")), roster.toString)
    // And a request sent after the answers, on the same connection, after a second poll that timed out.
    _ <- write(socket, request("pull", Accounts.Bob, pull(25000, after = 1)))
    _ <- eventually("the second pull waits")(server.routes.world.time.sleepers.map(_.size == 1))
    _ <- server.routes.world.time.advance(25.seconds)
    empty <- IO.blocking(response(socket.getInputStream))
    _ = assert(empty._1.startsWith("HTTP/1.1 200") && Ueba.decode(api.PullResult.codecUeba, empty._2).exists(_.messages.isEmpty), empty.toString)
    _ <- write(socket, request("roster", Accounts.Bob, rosterRequest))
    again <- IO.blocking(response(socket.getInputStream))
    _ = assert(again._1.startsWith("HTTP/1.1 200"), again.toString)
    _ <- IO.blocking(socket.close())
    _ <- eventually("the connection is forgotten")(server.routes.connections.count.map(_ == 0))
  } yield () }
}
