package blabber.http

import blabber.api
import blabber.domain.{Limits, Message}
import blabber.storage.{ChatStore, ChatTransaction, MemoryChatStore}
import blabber.support.{ChatSuite, Fixtures, ForwardingTransaction}
import cats.effect.IO
import cats.syntax.all.*
import fs2.Stream
import io.circe.Json
import org.http4s.{Header, Method}
import org.typelevel.ci.CIString
import scala.concurrent.duration.*

final class HttpSuite extends ChatSuite {
  private def check(name: String, limits: Limits = Fixtures.limits)(body: Routes => IO[Unit]): Unit = test(name) { run(Routes.create(limits).flatMap(body)) }
  private def assertFailure(reply: Reply, status: Int, code: String): api.Failure = {
    assertEquals((reply.status, reply.failure.code), (status, code), reply.body)
    assertEquals(reply.header("Content-Type"), Some("application/json"))
    assertEquals(reply.json.asObject.map(_.keys.toSet), Some(Set("code", "message")))
    reply.failure
  }

  check("versions and health answer without credentials") { routes => for {
    versions <- routes.get("/api/versions", None)
    _ = assertEquals((versions.status, versions.body), (200, """{"current":"0.1.0","minimum":"0.1.0","supported":["0.1.0"]}"""))
    _ = assertEquals((versions.header("Content-Type"), versions.header("Cache-Control")), (Some("application/json"), Some("no-store")))
    health <- routes.get("/api/v1/health", None)
    _ = assertEquals((health.status, health.body), (200, """{"ok":true}"""))
    withBadToken <- routes.get("/api/v1/health", Some(Accounts.Unknown))
    _ = assertEquals(withBadToken.status, 200)
  } yield () }

  check("whoami describes the account of the token") { routes => for {
    alice <- routes.get("/api/v1/whoami", Some(Accounts.Alice))
    _ = assertEquals(alice.status, 200)
    _ = assertEquals(alice.as(api.Identity.codecJson), api.Identity("alice", "human", "Alice", false, api.VersionInfo("0.1.0", "0.1.0", List("0.1.0"))))
    bob <- routes.get("/api/v1/whoami", Some(Accounts.Bob))
    root <- routes.get("/api/v1/whoami", Some(Accounts.Root))
    _ = assertEquals((bob.as(api.Identity.codecJson).userType, root.as(api.Identity.codecJson).admin), ("agent", true))
  } yield () }

  check("every other route refuses a missing, unknown or disabled token as unauthorized, before it reads the body") { routes =>
    val posts = List("attach", "detach", "post", "pull", "history", "roster")
    val unreadable = Stream.raiseError[IO](new AssertionError("the body was read")).covary[IO]
    for {
      replies <- List(None, Some(Accounts.Unknown), Some(Accounts.Mallory), Some("not-a-token")).flatTraverse { token =>
        List("whoami", "rooms").traverse(route => routes.get("/api/v1/" + route, token)) product
          posts.traverse(route => routes.send(routes.request(Method.POST, "/api/v1/" + route, token, Some("{}")).withBodyStream(unreadable))) map { case (gets, sent) => gets ++ sent }
      }
      _ = assertEquals(replies.size, 32)
      _ = replies.foreach(reply => assertEquals(assertFailure(reply, 401, "unauthorized").message, "invalid credentials"))
      twice <- routes.send(routes.request(Method.GET, "/api/v1/whoami", Some(Accounts.Alice), None).putHeaders(Header.Raw(CIString("Authorization"), "Bearer " + Accounts.Alice)))
      _ = assertEquals(twice.status, 200)
      two <- routes.send(routes.request(Method.GET, "/api/v1/whoami", None, None).withHeaders(
        Header.Raw(CIString("Authorization"), "Bearer " + Accounts.Alice), Header.Raw(CIString("Authorization"), "Bearer " + Accounts.Bob)))
      _ = assertFailure(two, 401, "unauthorized")
      rooms <- routes.world.service.rooms(Fixtures.Root)
      _ = assertEquals(rooms, Vector.empty)
    } yield ()
  }

  check("a conversation over the wire: attach, post, pull, history, roster, rooms, detach") { routes => for {
    attached <- routes.attach(Accounts.Alice, "pi:a1", "api", topic = Some("release 12")).map(_.as(api.AttachResult.codecJson))
    _ = assertEquals(attached.room, api.RoomInfo("deploy-sync", "release 12", 30, 1, "alice", "2026-11-26T18:40:00Z"))
    _ = assertEquals(attached.participant, api.Participant("alice/api", "alice", "api", api.ParticipantKind.Human, Routes.agent("pi:a1"), "", api.Presence.Online, api.Activity.Unknown,
      api.Accept.Room, Some("2026-11-26T18:40:00Z"), 1))
    _ = assertEquals((attached.cursor, attached.roster), (1, List(attached.participant)))
    joined <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", accept = api.Accept.Own).map(_.as(api.AttachResult.codecJson))
    _ = assertEquals((joined.cursor, joined.roster.map(_.handle), joined.participant.kind, joined.participant.accept), (1, List("alice/api", "bob/reviewer"), api.ParticipantKind.Agent, api.Accept.Own))
    _ <- routes.world.time.advance(1500.millis)
    posted <- routes.post(Accounts.Alice, "pi:a1", "Review a2eae616.", to = List("bob/reviewer"), requestId = "toolu_01").map(_.as(api.PostResult.codecJson))
    _ = assertEquals(posted, api.PostResult(2, "2026-11-26T18:40:01.500Z", List(api.RecipientOutlook("bob/reviewer", api.Outlook.NotAccepting)), false))
    replayed <- routes.post(Accounts.Alice, "pi:a1", "Review a2eae616.", to = List("bob/reviewer"), requestId = "toolu_01").map(_.as(api.PostResult.codecJson))
    _ = assertEquals(replayed, posted.copy(replayed = true))
    reply <- routes.call("post", Accounts.Bob, api.PostRequest.codecJson, api.PostRequest("deploy-sync", "pi:b1", Nil, "On it.", Some(2), "toolu_02")).map(_.as(api.PostResult.codecJson))
    _ = assertEquals(reply, api.PostResult(3, "2026-11-26T18:40:01.500Z", List(api.RecipientOutlook("alice/api", api.Outlook.IdleNoWake)), false))
    pulled <- routes.pull(Accounts.Alice, "pi:a1", after = attached.cursor).map(_.as(api.PullResult.codecJson))
    _ = assertEquals(pulled, api.PullResult(List(api.Message("deploy-sync", 3, api.MessageKind.Chat, "bob/reviewer", Routes.agent("pi:b1"), Nil, "On it.", Some(2), "2026-11-26T18:40:01.500Z")), 0, 3))
    history <- routes.call("history", Accounts.Bob, api.HistoryRequest.codecJson, api.HistoryRequest("deploy-sync", None, 100)).map(_.as(api.HistoryResult.codecJson))
    _ = assertEquals(history.messages.map(_.agent), List(Routes.agent("pi:a1"), Routes.agent("pi:a1"), Routes.agent("pi:b1")))
    _ = assertEquals(history.messages.map(m => (m.seq, m.kind, m.sender, m.to, m.body)), List(
      (1, api.MessageKind.System, "alice/api", Nil, "topic: release 12"),
      (2, api.MessageKind.Chat, "alice/api", List("bob/reviewer"), "Review a2eae616."),
      (3, api.MessageKind.Chat, "bob/reviewer", Nil, "On it.")))
    page <- routes.call("history", Accounts.Root, api.HistoryRequest.codecJson, api.HistoryRequest("deploy-sync", Some(3), 1)).map(_.as(api.HistoryResult.codecJson))
    _ = assertEquals(page.messages.map(_.seq), List(2))
    rooms <- routes.get("/api/v1/rooms", Some(Accounts.Bob)).map(_.as(api.RoomsResult.codecJson))
    _ = assertEquals(rooms.rooms, List(api.RoomInfo("deploy-sync", "release 12", 30, 3, "alice", "2026-11-26T18:40:00Z")))
    detached <- routes.call("detach", Accounts.Root, api.DetachRequest.codecJson, api.DetachRequest("deploy-sync", None, Some("bob/reviewer")))
    _ = assertEquals((detached.status, detached.body), (200, """{"ok":true}"""))
    roster <- routes.call("roster", Accounts.Alice, api.RosterRequest.codecJson, api.RosterRequest("deploy-sync")).map(_.as(api.RosterResult.codecJson))
    _ = assertEquals(roster.participants.map(p => (p.handle, p.presence, p.ackedSeq)), List(("alice/api", api.Presence.Online, 1), ("bob/reviewer", api.Presence.Left, 1)))
    _ = assertEquals(roster.room.lastSeq, 3)
  } yield () }

  check("malformed and unknown input is invalid") { routes =>
    val attach = """{"room":"deploy-sync","sessionKey":"pi:a1","agent":{"username":"","hostname":"","harness":"pi","sessionId":"a1","model":"","effort":""},"nick":"api","about":"","accept":"Room","topic":null}"""
    def pull(after: String): String = s"""{"room":"deploy-sync","sessionKey":"pi:a1","after":$after,"limit":50,"waitMs":0,"activity":"Idle"}"""
    for {
      ok <- routes.raw("attach", Accounts.Alice, attach)
      _ = assertEquals(ok.status, 200, ok.body)
      malformed <- List("", "{", "[1,", attach + "{}", attach.replace("\"about\":\"\"", "\"about\":\"\",\"about\":\"twice\""),
        attach.replace("\"about\":\"\"", "\"about\":\"nul\\u0000\""), attach.replace("\"about\":\"\"", "\"about\":\"\\ud83d\""),
        attach.replace("\"about\":\"\"", "\"about\":{\"a\":{\"b\":{}}}")).traverse(body => routes.raw("attach", Accounts.Alice, body))
      _ = malformed.foreach(reply => assertEquals(assertFailure(reply, 400, "invalid").message, "malformed JSON"))
      foreign <- List(
        "attach" -> "[]", "attach" -> "null", "attach" -> "{}", "attach" -> attach.replace("\"topic\":null", "\"topic\":7"),
        "attach" -> attach.replace(",\"topic\":null", ""), "attach" -> attach.replace("\"Room\"", "\"Everyone\""), "attach" -> attach.replace("\"Room\"", "\" Room \""),
        "attach" -> attach.replace("\"topic\":null", "\"topic\":null,\"extra\":1"), "attach" -> attach.replace("\"effort\":\"\"", "\"effort\":\"\",\"extra\":1"),
        "attach" -> attach.replace(",\"effort\":\"\"", ""), "attach" -> attach.replace("\"model\":\"\"", "\"model\":null"), "attach" -> attach.replace("\"agent\":{", "\"harness\":\"pi\",\"agent\":{"),
        "pull" -> pull("4294967297"), "pull" -> pull("2147483648"), "pull" -> pull("-2147483649"), "pull" -> pull("1.5"), "pull" -> pull("\"1\""), "pull" -> pull("null"),
        "pull" -> pull("0").replace("\"Idle\"", "\"Sleeping\""),
        "post" -> """{"room":"deploy-sync","sessionKey":"pi:a1","to":"bob/reviewer","body":"x","replyTo":null,"requestId":"r"}""",
        "post" -> """{"room":"deploy-sync","sessionKey":"pi:a1","to":[],"body":7,"replyTo":null,"requestId":"r"}"""
      ).traverse((operation, body) => routes.raw(operation, Accounts.Alice, body))
      _ = foreign.foreach(reply => assert(assertFailure(reply, 400, "invalid").message.startsWith("request does not match the contract"), reply.body))
      valid <- routes.raw("pull", Accounts.Alice, pull("2147483647"))
      _ = assertEquals(valid.status, 200, valid.body)
      semantic <- routes.raw("attach", Accounts.Alice, attach.replace("\"nick\":\"api\"", "\"nick\":\"Not A Nick\""))
      _ = assertEquals(assertFailure(semantic, 400, "invalid").message, "invalid nick")
      mismatch <- routes.raw("attach", Accounts.Alice, attach.replace("\"sessionId\":\"a1\"", "\"sessionId\":\"a2\""))
      _ = assertEquals(assertFailure(mismatch, 400, "invalid").message, "sessionKey must be agent.harness, a colon and agent.sessionId")
      text <- routes.send(routes.request(Method.POST, "/api/v1/attach", Some(Accounts.Alice), Some(attach)).putHeaders(Header.Raw(CIString("Content-Type"), "text/plain")))
      _ = assertEquals(assertFailure(text, 400, "invalid").message, "application/json required")
      query <- routes.send(routes.request(Method.POST, "/api/v1/attach?room=x", Some(Accounts.Alice), Some(attach)))
      _ = assertEquals(assertFailure(query, 400, "invalid").message, "query parameters are not supported")
      unknown <- List(routes.get("/api/v1/nothing", Some(Accounts.Alice)), routes.get("/api/v1/attach", Some(Accounts.Alice)), routes.raw("rooms", Accounts.Alice, "{}"),
        routes.get("/", None), routes.get("/api/v2/health", None), routes.raw("live", Accounts.Alice, "{}")).sequence
      _ = unknown.foreach(reply => assertEquals(assertFailure(reply, 404, "not-found").message, "unknown operation"))
    } yield ()
  }

  check("each refusal has its status and stable code", limits = Fixtures.limits.copy(postsPerMinute = 1)) { routes => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
    _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
    forbidden <- routes.post(Accounts.Bob, "pi:a1", "not my session")
    _ = assertFailure(forbidden, 403, "forbidden")
    otherHandle <- routes.call("detach", Accounts.Bob, api.DetachRequest.codecJson, api.DetachRequest("deploy-sync", None, Some("alice/api")))
    _ = assertFailure(otherHandle, 403, "forbidden")
    notFound <- routes.call("history", Accounts.Alice, api.HistoryRequest.codecJson, api.HistoryRequest("nowhere", None, 10))
    _ = assertFailure(notFound, 404, "not-found")
    conflict <- routes.attach(Accounts.Alice, "pi:a2", "api")
    _ = assertFailure(conflict, 409, "conflict")
    invalid <- routes.post(Accounts.Alice, "pi:a1", "to nobody", to = List("carol/worker"))
    _ = assertEquals(assertFailure(invalid, 400, "invalid").message, "no active participant carol/worker; active: alice/api, bob/reviewer")
    first <- routes.post(Accounts.Alice, "pi:a1", "one")
    _ = assertEquals(first.status, 200)
    _ <- routes.world.time.advance(12500.millis)
    limited <- routes.post(Accounts.Alice, "pi:a1", "two")
    _ = assertEquals(assertFailure(limited, 429, "rate-limited").message, "too many posts")
    _ = assertEquals(limited.header("Retry-After"), Some("48"))
    _ = assertEquals(first.header("Retry-After"), None)
    tooLong <- routes.post(Accounts.Bob, "pi:b1", "x" * 8193)
    _ = assertEquals(assertFailure(tooLong, 413, "too-large").message, "body exceeds 8192 bytes")
  } yield () }

  check("a request beyond the bound is too large, by its declared length and by what actually arrives", limits = Fixtures.limits.copy(bodyBytes = 64)) { routes =>
    val bound = Http.maxRequestBytes(Fixtures.limits.copy(bodyBytes = 64))
    def padded(bytes: Int): String = {
      val envelope = """{"room":"deploy-sync","sessionKey":"pi:a1","to":[],"body":"hello","replyTo":null,"requestId":"r1"}"""
      envelope + " " * (bytes - envelope.length)
    }
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
      atBound <- routes.raw("post", Accounts.Alice, padded(bound))
      _ = assertEquals(atBound.status, 200, atBound.body)
      declared <- routes.raw("post", Accounts.Alice, padded(bound + 1))
      _ = assertEquals(assertFailure(declared, 413, "too-large").message, "request too large")
      chunked <- routes.send(routes.request(Method.POST, "/api/v1/post", Some(Accounts.Alice), Some("{}"))
        .withBodyStream(Stream.emits(padded(bound + 1).getBytes).covary[IO]).removeHeader(CIString("Content-Length")))
      _ = assertEquals(assertFailure(chunked, 413, "too-large").message, "request too large")
      // Unbounded input is cut off after one byte beyond the bound, not collected.
      endless <- routes.send(routes.request(Method.POST, "/api/v1/post", Some(Accounts.Alice), Some("{}"))
        .withBodyStream(Stream.constant[IO, Byte](' '.toByte)).removeHeader(CIString("Content-Length")))
      _ = assertFailure(endless, 413, "too-large")
    } yield ()
  }

  check("a pull through the routes waits for a post and returns it") { routes => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
    _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
    waiting <- routes.pull(Accounts.Bob, "pi:b1", after = 0, waitMs = 25000).start
    _ <- eventually("the pull waits")(routes.world.signals.subscribers("deploy-sync").map(_ == 1))
    _ <- routes.post(Accounts.Alice, "pi:a1", "wake up")
    reply <- waiting.joinWithNever
    _ = assertEquals(reply.as(api.PullResult.codecJson).messages.map(m => (m.seq, m.sender, m.body)), List((1, "alice/api", "wake up")))
    tooLong <- routes.pull(Accounts.Bob, "pi:b1", after = 1, waitMs = 25001)
    _ = assertEquals(assertFailure(tooLong, 400, "invalid").message, "waitMs must be 0 to 25000")
    empty <- routes.pull(Accounts.Bob, "pi:b1", after = 1, waitMs = 25000).start
    _ <- eventually("the second pull waits")(routes.world.time.sleepers.map(_.size == 1))
    _ <- routes.world.time.advance(25.seconds)
    timedOut <- empty.joinWithNever
    _ = assertEquals(timedOut.as(api.PullResult.codecJson), api.PullResult(Nil, 0, 1))
  } yield () }

  /** A store whose transactions fail with a text no caller may see. */
  private final class BrokenStore(text: String) extends ChatStore {
    def transaction[A](work: ChatTransaction => A): IO[A] = IO.raiseError(new IllegalStateException(text))
  }

  test("an unexpected failure is unavailable, with a fixed message and a log line that names only its class") {
    run(Routes.create(Fixtures.limits, new BrokenStore("relation \"messages\" does not exist; password=hunter2")).flatMap { routes => for {
      reply <- routes.attach(Accounts.Alice, "pi:a1", "api")
      _ = assertEquals(assertFailure(reply, 503, "unavailable").message, "service unavailable")
      lines <- routes.lines.get
      _ = assertEquals(lines.head, "blabber failure route=attach error=IllegalStateException")
      _ = assert(!(reply.body + lines.mkString).contains("hunter2"))
    } yield () })
  }

  check("log lines and failures carry no token, digest or message body") { routes =>
    val body = "the launch code is 0000-synthetic-body"
    for {
      replies <- List(
        routes.attach(Accounts.Alice, "pi:a1", "api", topic = Some("a topic nobody logs")), routes.attach(Accounts.Bob, "pi:b1", "reviewer"),
        routes.post(Accounts.Alice, "pi:a1", body), routes.post(Accounts.Alice, "pi:a1", body), routes.post(Accounts.Alice, "pi:a1", body, to = List("carol/x")),
        routes.post(Accounts.Bob, "pi:zz", body), routes.post(Accounts.Mallory, "pi:a1", body), routes.post(Accounts.Unknown, "pi:a1", body),
        routes.raw("post", Accounts.Alice, s"""{"room":"deploy-sync","body":"$body"}"""), routes.pull(Accounts.Bob, "pi:b1", 0),
        routes.get("/api/v1/whoami", Some(Accounts.Root)), routes.get("/api/v1/whoami", Some(Accounts.Mallory)), routes.get("/api/v1/nothing", Some(Accounts.Alice))).sequence
      _ = assertEquals(replies.map(_.status), List(200, 200, 200, 409, 400, 403, 401, 401, 400, 200, 200, 401, 404))
      lines <- routes.lines.get
      _ = assertEquals(lines.size, replies.size)
      failures = replies.filter(_.status != 200).map(_.body)
      _ = (lines ++ failures).foreach { text =>
        assert(!text.contains(body) && !text.contains("launch code") && !text.contains("a topic nobody logs"), text)
        Accounts.secrets.foreach(secret => assert(!text.contains(secret), text))
      }
      events = lines.map(line => io.circe.parser.parse(line).fold(throw _, identity))
      _ = events.foreach(event => assert(event.asObject.exists(_.keys.toSet.subsetOf(Set("requestId", "route", "status", "durationMs", "userId", "tokenId"))), event.noSpaces))
      _ = assertEquals(events.map(event => (event.hcursor.get[String]("route").toOption, event.hcursor.get[Int]("status").toOption, event.hcursor.get[String]("userId").toOption)).take(3),
        Vector((Some("attach"), Some(200), Some("alice")), (Some("attach"), Some(200), Some("bob")), (Some("post"), Some(200), Some("alice"))))
      _ = assertEquals(events.map(_.hcursor.get[String]("userId").toOption).drop(3), Vector(None, None, None, None, None, None, Some("bob"), Some("root"), None, None))
    } yield ()
  }
}
