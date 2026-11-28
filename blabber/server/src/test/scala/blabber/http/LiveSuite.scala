package blabber.http

import blabber.api
import blabber.domain.{LiveLimits, Presence}
import blabber.support.*
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import fs2.io.net.Network
import java.net.Socket
import java.nio.charset.StandardCharsets
import org.http4s.{Header, Method}
import org.http4s.ember.server.EmberServerBuilder
import org.typelevel.ci.CIString
import scala.concurrent.duration.*

/** The live socket behind the production listener (http4s Ember with the watched connections, as `Main` builds it),
  * driven by a WebSocket client that does only what the test tells it. Browser sessions are the account layer's, signed in
  * with a password on the account plane. */
final class LiveSuite extends ChatSuite {
  private final class Listening(val routes: Routes, val port: Int) {
    /** An upgrade request to the service's host with `cookie` (none: without a credential) from the service's origin. */
    def upgrade(cookie: Option[String], headers: Vector[(String, String)] = Vector.empty): IO[Either[Refusal, RawWebSocket]] = {
      val key = RawWebSocket.key()
      RawWebSocket.open(port, Accounts.Host, "/api/v1/live", key, RawWebSocket.upgrade(key) ++ Vector("Origin" -> Accounts.Origin) ++
        cookie.map("Cookie" -> _).toVector ++ headers)
    }
    /** An upgrade request of the browser session of `account` (none: without a credential) from the service's origin. */
    def open(account: Option[String], headers: Vector[(String, String)] = Vector.empty): IO[Either[Refusal, RawWebSocket]] =
      account.traverse(routes.session).flatMap(session => upgrade(session.map(_.cookie), headers))
    /** A socket of `account`'s browser session, opened once every commit so far was offered to the sockets before it. */
    def socket(account: String): IO[RawWebSocket] =
      eventually("every commit was offered")(routes.world.commits.settled) *> open(Some(account)).map(_.fold(refusal => fail("refused: " + refusal), identity))
    /** A socket of `account`'s browser session, registered: a ping was answered (a barrier, no poll). */
    def registered(account: String): IO[RawWebSocket] = open(Some(account)).map(_.fold(refusal => fail("refused: " + refusal), identity)).flatTap { socket =>
      socket.text(ping("registered", "1", "null")) *> textOf(socket).map(pong => assertEquals(frame(pong).nonce, Some("registered")))
    }
  }
  private def listening(live: LiveLimits, told: Boolean): Resource[IO, Listening] = for {
    routes <- Routes.create(Fixtures.limits, new blabber.storage.MemoryChatStore(_ => true), live, AccountBackend.memory, told)
    server <- EmberServerBuilder.default[IO](using IO.asyncForIO, routes.connections.network(Network[IO])).withHost(Host.fromString("127.0.0.1").get)
      .withPort(Port.fromInt(0).get).withShutdownTimeout(1.second).withMaxConnections(64).withMaxWebSocketMessageSize(live.frameBytes)
      .withHttpWebSocketApp(routes.http.app).build
  } yield new Listening(routes, server.addressIp4s.port.value)
  private def check(name: String, live: LiveLimits = Fixtures.live, told: Boolean = true)(body: Listening => IO[Unit]): Unit =
    test(name) { run(listening(live, told).use(body)) }

  private def ping(nonce: String, clientTs: String, room: String): String =
    s"""{"kind":"ping","nonce":"$nonce","clientTs":$clientTs,"serverTs":null,"room":$room,"head":null}"""
  private def frame(text: String): api.LiveFrame = Wire.decode(api.LiveFrame.codecJson, io.circe.parser.parse(text).fold(throw _, identity))
  /** The next frame, which must be a close frame with `code`. */
  private def closesWith(socket: RawWebSocket, code: Int): IO[Unit] = socket.frame.map { received =>
    assertEquals((received.opcode, received.closeCode), (RawFrame.Close, code), received.text)
  }
  private def textOf(socket: RawWebSocket): IO[String] = socket.frame.map { received =>
    assertEquals(received.opcode, RawFrame.Text, received.text)
    received.text
  }

  test("the production heartbeat is 30 s") {
    assertEquals(LiveTiming.Production, LiveTiming(30.seconds))
  }

  check("a socket is upgraded through the watched listener while a pull on another connection still notices that its client went away") { server =>
    val world = server.routes.world
    for {
      _ <- server.routes.browser("join", "alice", api.JoinRequest.codecJson, api.JoinRequest("deploy-sync", "", None))
      _ <- server.routes.attach(Accounts.Bob, "pi:b1", "reviewer")
      socket <- server.socket("alice")
      _ <- eventually("the socket is registered")(server.routes.hub.open.map(_ == 1))
      // The upgraded connection is one the listener watches.
      watched <- server.routes.connections.count
      _ = assertEquals(watched, 1)
      pulling <- IO.blocking(new Socket("127.0.0.1", server.port))
      body = """{"room":"deploy-sync","sessionKey":"pi:b1","after":0,"limit":50,"waitMs":25000,"activity":"Idle"}""".getBytes(StandardCharsets.UTF_8)
      _ <- IO.blocking {
        pulling.getOutputStream.write((s"POST /api/v1/pull HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer ${Accounts.Bob}\r\nContent-Type: application/json\r\n" +
          s"Content-Length: ${body.length}\r\n\r\n").getBytes(StandardCharsets.US_ASCII) ++ body)
        pulling.getOutputStream.flush()
      }
      _ <- eventually("the pull waits")(world.signals.subscribers("deploy-sync").map(_ == 1))
      _ <- IO.blocking(pulling.close())
      _ <- eventually("the pull's waiter is gone")(world.signals.rooms.map(_ == 0))
      _ <- eventually("the pull is logged as closed by its client")(server.routes.lines.get.map(_.exists(line => line.contains("\"route\":\"pull\"") && line.contains("\"status\":499"))))
      // The socket still serves, and a commit reaches it.
      _ <- socket.text(ping("n1", "1", "null"))
      pong <- textOf(socket)
      _ = assertEquals(frame(pong).kind, "pong")
      _ <- server.routes.post(Accounts.Bob, "pi:b1", "after the pull")
      hint <- textOf(socket)
      _ = assertEquals(hint, """{"kind":"room","nonce":null,"clientTs":null,"serverTs":null,"room":"deploy-sync","head":1}""")
      _ <- socket.close
      _ <- eventually("the socket is forgotten")((server.routes.hub.open, server.routes.connections.count).mapN((open, connections) => open == 0 && connections == 0))
    } yield ()
  }

  // The live route's refusals carry no reason (ruling R27 lists none for them): the member is present and null.
  check("without a credential the upgrade is switched and closed with 4401; a bearer caller, another origin and an invalid handshake are refused before it") { server =>
    val routes = server.routes
    for {
      signedOut <- server.open(None).map(_.fold(refusal => fail("refused: " + refusal), identity))
      _ <- closesWith(signedOut, LiveHub.SignedOut)
      unknown <- server.upgrade(Some(s"${Routes.Cookie}=${Accounts.Unknown}")).map(_.fold(refusal => fail("refused: " + refusal), identity))
      _ <- closesWith(unknown, LiveHub.SignedOut)
      // A signed-out upgrade sets no cookie; an authenticated one renews its session's cookie on the 101 answer.
      _ = assertEquals((signedOut.renewed, unknown.renewed), (false, false))
      authenticated <- server.open(Some("bob")).map(_.fold(refusal => fail("refused: " + refusal), identity))
      _ = assert(authenticated.renewed, "the 101 answer of an authenticated upgrade renews the session's cookie")
      _ <- authenticated.close
      bearer <- server.open(None, Vector("Authorization" -> s"Bearer ${Accounts.Alice}"))
      _ = assertEquals(bearer.left.map(r => (r.status, r.code)), Left((403, Some(("forbidden", None)))))
      // R49: the scheme in any case is a bearer token, refused alike; R50: a token beside a session is no credential (4401).
      lower <- server.open(None, Vector("Authorization" -> s"bEARER ${Accounts.Alice}"))
      _ = assertEquals(lower.left.map(r => (r.status, r.code)), Left((403, Some(("forbidden", None)))))
      bobSession <- routes.session("bob")
      both <- server.open(None, Vector("Authorization" -> s"Bearer ${Accounts.Alice}", "Cookie" -> bobSession.cookie)).map(_.fold(r => fail(s"refused: $r"), identity))
      _ <- closesWith(both, LiveHub.SignedOut)
      _ = assertEquals(both.renewed, false)
      tokenOnly <- routes.send(routes.request(Method.GET, "/api/v1/live", Some(Accounts.Root), None))
      _ = assertEquals((tokenOnly.status, tokenOnly.failure.code), (403, "forbidden"))
      foreignOrigin = """{"code":"forbidden","message":"the live socket needs the service's own origin","reason":null}"""
      disallowedOrigin = """{"code":"forbidden","message":"disallowed origin","reason":null}"""
      alice <- routes.session("alice")
      key = RawWebSocket.key()
      withoutOrigin <- RawWebSocket.open(server.port, Accounts.Host, "/api/v1/live", key, RawWebSocket.upgrade(key) :+ ("Cookie" -> alice.cookie))
      _ = assertEquals(withoutOrigin.left.map(_.body == foreignOrigin), Left(true))
      // Another origin, or two, are refused by the transport rule before the credential is looked up, with its message.
      foreign <- RawWebSocket.open(server.port, Accounts.Host, "/api/v1/live", key, RawWebSocket.upgrade(key) ++ Vector("Origin" -> "http://other.test", "Cookie" -> alice.cookie))
      twice <- server.open(Some("alice"), Vector("Origin" -> Accounts.Origin))
      signedOutForeign <- RawWebSocket.open(server.port, Accounts.Host, "/api/v1/live", key, RawWebSocket.upgrade(key) :+ ("Origin" -> "http://other.test"))
      _ = List(foreign, twice, signedOutForeign).foreach(reply => assertEquals(reply.left.map(r => (r.status, r.body == disallowedOrigin)), Left((403, true))))
      browser = (request: org.http4s.Request[IO]) => routes.asBrowser(request, alice)
      plain <- routes.send(browser(routes.request(Method.GET, "/api/v1/live", None, None)))
      _ = assert(plain.status == 400 && plain.body == """{"code":"invalid","message":"websocket upgrade required","reason":null}""", "no upgrade: invalid")
      _ = assert(plain.all("Set-Cookie").isEmpty, "a refused upgrade sets no cookie")
      upgrade = (key: String, version: String) => browser(routes.request(Method.GET, "/api/v1/live", None, None)).putHeaders(
        Header.Raw(CIString("Upgrade"), "websocket"), Header.Raw(CIString("Connection"), "keep-alive, Upgrade"), Header.Raw(CIString("Sec-WebSocket-Key"), key),
        Header.Raw(CIString("Sec-WebSocket-Version"), version))
      badKey <- routes.send(upgrade("not-a-key", "13"))
      badVersion <- routes.send(upgrade(RawWebSocket.key(), "8"))
      _ = List(badKey, badVersion).foreach(reply => assert(reply.status == 400 && reply.body == """{"code":"invalid","message":"invalid websocket handshake","reason":null}""",
        "an invalid handshake: invalid"))
      mismatch <- routes.send(upgrade(RawWebSocket.key(), "13").putHeaders(Header.Raw(CIString(Http.VersionHeader), "0.1.0")))
      _ = assertEquals((mismatch.status, mismatch.failure.code), (400, "version-mismatch"))
      posted <- routes.send(browser(routes.request(Method.POST, "/api/v1/live", None, Some("{}"))))
      _ = assertEquals((posted.status, posted.failure.code), (404, "not-found"))
      opened <- routes.hub.open
      _ = assertEquals(opened, 0)
      logged <- routes.lines.get.map(_.filter(_.contains("\"route\":\"live\"")).map(io.circe.parser.parse(_).fold(throw _, identity)))
      _ = assertEquals(logged.flatMap(_.hcursor.get[Int]("status").toOption).take(7), Vector(101, 101, 101, 403, 403, 101, 403))
      // Only the authenticated upgrade names its account.
      _ = assertEquals(logged.flatMap(_.hcursor.get[String]("userId").toOption), Vector("bob"))
    } yield ()
  }

  check("a ping is answered with a pong that echoes its nonce and client time and adds the server's; a ping naming a room is a sight of the person") { server =>
    val routes = server.routes
    for {
      _ <- routes.browser("join", "alice", api.JoinRequest.codecJson, api.JoinRequest("deploy-sync", "", None))
      socket <- server.socket("alice")
      before <- routes.world.participant(Fixtures.AlicePerson, "alice/human")
      _ = assertEquals(before.presence, Presence.Away)
      _ <- socket.text(ping("tab-1", "1764183600000", "\"deploy-sync\""))
      // The pong and, as the sight is a change of the roster, a hint to the room's members, the person's own sockets
      // included; in either order.
      reported <- (textOf(socket), textOf(socket)).tupled
      _ = assertEquals(Set(reported._1, reported._2).map(frame), Set(
        api.LiveFrame("pong", Some("tab-1"), Some(1764183600000.0), Some(Fixtures.Start.toEpochMilli.toDouble), None, None),
        api.LiveFrame("room", None, None, None, Some("deploy-sync"), Some(0))))
      after <- routes.world.participant(Fixtures.AlicePerson, "alice/human")
      _ = assertEquals(after.presence, Presence.Online)
      // A ping naming no room ends the report: the person is Away at once, which is a change of the roster too.
      _ <- socket.text(ping("tab-2", "12.5", "null"))
      withdrawn <- (textOf(socket), textOf(socket)).tupled.map((one, two) => Set(one, two).map(frame))
      _ = assertEquals(withdrawn.flatMap(_.clientTs), Set(12.5))
      _ = assert(withdrawn.exists(_.kind == "room"), withdrawn)
      away <- routes.world.participant(Fixtures.AlicePerson, "alice/human")
      _ = assertEquals(away.presence, Presence.Away)
      // A clock value is any JSON number whose value is finite.
      _ <- socket.text(ping("tab-e", "1e-10", "null"))
      exponent <- textOf(socket)
      _ = assertEquals(frame(exponent).clientTs, Some(1e-10))
      // A control ping is answered by one pong with its data.
      _ <- socket.send(RawFrame.Ping, Array[Byte](1, 2, 3), fin = true)
      control <- socket.frame
      _ = assertEquals((control.opcode, control.payload.toVector), (RawFrame.Pong, Vector[Byte](1, 2, 3)))
      _ <- socket.text(ping("tab-3", "1", "null"))
      next <- textOf(socket)
      _ = assertEquals(frame(next).nonce, Some("tab-3"))
    } yield ()
  }

  check("anything but a valid ping closes the socket: 1003 unsupported, 1007 invalid, 1009 a fragment at once; a close from the client ends it") { server =>
    def closing(send: RawWebSocket => IO[Unit], code: Int): IO[Unit] = server.socket("alice").flatMap(socket => send(socket) *> closesWith(socket, code) *> socket.close) *>
      eventually("the socket is forgotten")(server.routes.hub.open.map(_ == 0))
    for {
      _ <- closing(_.send(RawFrame.Binary, Array[Byte](1), fin = true), LiveHub.Unsupported)
      // A fragment is refused when it arrives, small as it is, without a final fragment; so is a lone continuation.
      _ <- closing(_.send(RawFrame.Text, "{".getBytes(StandardCharsets.UTF_8), fin = false), LiveHub.TooLarge)
      _ <- closing(_.send(RawFrame.Continuation, "{".getBytes(StandardCharsets.UTF_8), fin = true), LiveHub.TooLarge)
      _ <- List("{", "[]", """{"kind":"ping","nonce":"n","clientTs":1}""", ping("n", "1", "null").replace("ping", "pong"), ping("", "1", "null"),
        ping("n" * (LiveSocket.MaxNonceChars + 1), "1", "null"), ping("n", "null", "null"), ping("n", "1", "\"Not A Room\""),
        ping("n", "1", "null").replace("\"serverTs\":null", "\"serverTs\":1"), ping("n", "1", "null").replace("\"head\":null", "\"head\":1"),
        ping("n", "1", "null").replace("}", ",\"extra\":1}"), ping("n", "1e400", "null"), ping("n", "1", "null").replace("\"head\":null", "\"head\":null,\"head\":null"))
        .traverse_(text => closing(_.text(text), LiveHub.Invalid))
      socket <- server.socket("alice")
      _ <- eventually("the sockets before are forgotten")(server.routes.hub.open.map(_ == 1))
      _ <- socket.send(RawFrame.Close, Array[Byte](3, -24), fin = true)
      reply <- socket.frame
      _ = assertEquals(reply.opcode, RawFrame.Close)
      _ <- eventually("the socket is forgotten")(server.routes.hub.open.map(_ == 0))
    } yield ()
  }

  check("the server pings every heartbeat and closes with 1001 when the previous ping is unanswered; only a matching pong answers it") { server =>
    val time = server.routes.world.time
    for {
      socket <- server.socket("bob")
      start <- time.now
      _ <- eventually("the heartbeat waits")(time.sleepers.map(_.contains(start.plusMillis(Routes.Heartbeat.toMillis))))
      _ <- time.advance(Routes.Heartbeat)
      first <- socket.frame
      _ = assertEquals((first.opcode, first.payload.length), (RawFrame.Ping, 8))
      _ <- socket.send(RawFrame.Pong, first.payload, fin = true)
      _ <- eventually("the next heartbeat waits")(time.sleepers.map(_.contains(start.plusMillis(2 * Routes.Heartbeat.toMillis))))
      // The pong is taken before the next beat: a ping that it answers is not unanswered.
      _ <- socket.text(ping("barrier", "1", "null"))
      _ <- textOf(socket)
      _ <- time.advance(Routes.Heartbeat)
      second <- socket.frame
      _ = assert(second.opcode == RawFrame.Ping && !second.payload.sameElements(first.payload))
      _ <- socket.send(RawFrame.Pong, first.payload, fin = true)
      _ <- socket.text(ping("barrier", "1", "null"))
      _ <- textOf(socket)
      _ <- eventually("the third heartbeat waits")(time.sleepers.map(_.contains(start.plusMillis(3 * Routes.Heartbeat.toMillis))))
      _ <- time.advance(Routes.Heartbeat)
      _ <- closesWith(socket, LiveHub.HeartbeatMissed)
    } yield ()
  }

  check("an ended session's sockets close with 4401 at once: a sign-out, a sign-in that replaces the session, a disabled account") { server =>
    val routes = server.routes
    for {
      alice <- server.registered("alice")
      bob <- server.registered("bob")
      root <- server.registered("root")
      _ <- routes.session("alice").flatMap(routes.signOut)
      _ <- closesWith(alice, LiveHub.SignedOut)
      held <- routes.session("bob")
      replaced <- routes.login("bob", Accounts.password("bob"), Some(held.cookie))
      _ = assertEquals(replaced._1.status, 200)
      _ <- closesWith(bob, LiveHub.SignedOut)
      disabled <- routes.reload(Accounts.config(Accounts.users.map(user => if (user.id == "root") user.copy(enabled = false) else user)))
      _ = assert(disabled.isRight)
      _ <- closesWith(root, LiveHub.SignedOut)
    } yield ()
  }

  check("without being told, a session that no longer authenticates is closed at its next frame or heartbeat", told = false) { server =>
    val routes = server.routes
    for {
      bob <- server.registered("bob")
      root <- server.registered("root")
      _ <- routes.session("bob").flatMap(routes.signOut)
      _ <- bob.text(ping("n", "1", "null"))
      _ <- closesWith(bob, LiveHub.SignedOut)
      _ <- routes.session("root").flatMap(routes.signOut)
      start <- routes.world.time.now
      _ <- routes.world.time.sleeping(_ == start.plusMillis(Routes.Heartbeat.toMillis))
      _ <- routes.world.time.advance(Routes.Heartbeat)
      _ <- closesWith(root, LiveHub.SignedOut)
    } yield ()
  }

  check("a socket beyond the session's limit is switched and closed with 1013", live = Fixtures.live.copy(socketsPerSession = 1)) { server => for {
    first <- server.socket("alice")
    _ <- eventually("the first socket is registered")(server.routes.hub.open.map(_ == 1))
    second <- server.socket("alice")
    _ <- closesWith(second, LiveHub.TryLater)
    _ <- first.text(ping("n", "1", "null"))
    pong <- textOf(first)
    _ = assertEquals(frame(pong).nonce, Some("n"))
  } yield () }

  check("a frame whose declared length exceeds frameBytes ends the connection in the listener, before its payload is read and without a close frame") { server => for {
    socket <- server.socket("alice")
    _ <- eventually("the socket is registered")(server.routes.hub.open.map(_ == 1))
    // The header declares a mebibyte; ten bytes of it are sent, and the connection ends nevertheless.
    _ <- socket.declaring(RawFrame.Text, 1024L * 1024L, Array.fill[Byte](10)('x'.toByte), fin = true)
    ended <- socket.frame.attempt
    _ = assert(ended.left.exists(_.isInstanceOf[java.io.EOFException]), ended)
    _ <- eventually("the socket is forgotten")(server.routes.hub.open.map(_ == 0))
    // A frame of exactly frameBytes reaches the socket: it is no valid ping, and is refused as such.
    second <- server.socket("alice")
    _ <- second.text("x" * Fixtures.live.frameBytes)
    _ <- closesWith(second, LiveHub.Invalid)
  } yield () }

  check("a person's report ends with every way its socket ends: closed by the client or the connection, by the server with each close code, its session ended, its heartbeat missed") { server =>
    val routes = server.routes
    val world = routes.world
    def presence: IO[Presence] = world.participant(Fixtures.Root, "alice/human").map(_.presence)
    /** A socket of Alice's that reports the room, then `end`; Alice is Away once the socket is gone. */
    def ending(what: String)(end: RawWebSocket => IO[Unit]): IO[Unit] = for {
      socket <- server.socket("alice")
      _ <- socket.text(ping("report", "1", "\"deploy-sync\""))
      _ <- eventually("the report stands")(presence.map(_ == Presence.Online))
      _ <- end(socket)
      _ <- eventually(s"the report ends: $what")(presence.map(_ == Presence.Away))
      _ <- eventually("the socket is forgotten")(routes.hub.open.map(_ == 0))
      _ <- socket.close
    } yield ()
    for {
      _ <- routes.browser("join", "alice", api.JoinRequest.codecJson, api.JoinRequest("deploy-sync", "", None))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
      _ <- ending("a close from the client")(_.send(RawFrame.Close, Array[Byte](3, -24), fin = true))
      _ <- ending("the connection dropped")(_.close)
      _ <- ending("1003")(_.send(RawFrame.Binary, Array[Byte](1), fin = true))
      _ <- ending("1007")(_.text("{"))
      _ <- ending("1009")(_.send(RawFrame.Text, Array[Byte](123), fin = false))
      _ <- ending("4401, the session ended")(_ => routes.session("alice").flatMap(routes.signOut).void *> routes.forget("alice"))
      _ <- ending("4401, the account disabled")(_ => routes.reload(Accounts.config(Accounts.users.map(user => if (user.id == "alice") user.copy(enabled = false) else user)))
        .flatMap(result => IO(assert(result.isRight))))
      _ <- routes.reload(Accounts.config(Accounts.users)).flatMap(result => IO(assert(result.isRight))) *> routes.forget("alice")
      _ <- ending("1013, an outage")(_ => routes.readsFail.set(true) *> routes.post(Accounts.Bob, "pi:b1", "a hint that cannot be authorised").void)
      _ <- routes.readsFail.set(false)
      _ <- ending("1001, the heartbeat missed") { _ =>
        world.time.now.flatMap(now => eventually("the heartbeat waits")(world.time.sleepers.map(_.contains(now.plusMillis(Routes.Heartbeat.toMillis))))) *>
          world.time.advance(Routes.Heartbeat) *>
          world.time.now.flatMap(now => eventually("the next heartbeat waits")(world.time.sleepers.map(_.contains(now.plusMillis(Routes.Heartbeat.toMillis))))) *>
          world.time.advance(Routes.Heartbeat)
      }
    } yield ()
  }
}
