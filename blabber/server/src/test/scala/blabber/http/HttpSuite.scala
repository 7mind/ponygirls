package blabber.http

import blabber.api
import blabber.domain.{CallerStanding, FaultReason, Limits, Message, Syntax}
import blabber.storage.{ChatReads, ChatStore, ChatTransaction, MemoryChatStore, Pending, SessionPull}
import blabber.support.{ChatSuite, Fixtures, ForwardingTransaction}
import cats.effect.IO
import cats.syntax.all.*
import fs2.Stream
import io.circe.Json
import org.http4s.{Header, Method}
import org.typelevel.ci.CIString
import ponygirls.wire.Ueba
import scala.concurrent.duration.*

/** The routes over a chat store on a leg's storage, the in-memory one where none is given: `store` builds it from the
  * storage's chat store. */
abstract class HttpContract(store: ChatStore => ChatStore, leg: StorageLeg = MemoryLeg) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = leg.bound
  private val SearchMaxUnits = blabber.application.SearchService.MaxQueryUnits
  private def check(name: String, limits: Limits = Fixtures.limits)(body: Routes => IO[Unit]): Unit =
    test(name) { run(leg.backend.flatMap(Routes.create(limits, store, Fixtures.live, _, told = true)).use(body)) }
  /** A refusal without a reason: the option is explicitly absent. */
  private def assertFailure(reply: Reply, status: Int, code: String): api.Failure = refusal(reply, status, code, None)
  private def assertRefusal(reply: Reply, status: Int, code: String, reason: FaultReason): api.Failure = refusal(reply, status, code, Some(reason.wire))
  private def refusal(reply: Reply, status: Int, code: String, reason: Option[String]): api.Failure = {
    val failure = reply.failure
    assertEquals((reply.status, failure.code, failure.reason), (status, code, reason))
    assertEquals(reply.all("Content-Type"), List(Ueba.MediaType))
    assertEquals(reply.header("Content-Length"), Some(reply.bytes.length.toString))
    assert(reply.bytes.sameElements(Ueba.encode(api.Failure.codecUeba, api.Failure(code, failure.message, reason))))
    failure
  }

  check("versions and health answer without credentials") { routes => for {
    versions <- routes.get("/api/versions", None)
    _ = assertEquals((versions.status, versions.as(api.VersionInfo.codecUeba)), (200, Wire.versions))
    _ = assert(versions.header("Content-Type").contains(Ueba.MediaType) && versions.header("Cache-Control").contains("no-store"), "Content-Type and Cache-Control")
    health <- routes.get("/api/v1/health", None)
    _ = assertEquals((health.status, health.as(api.Ack.codecUeba)), (200, api.Ack(true)))
    withBadToken <- routes.get("/api/v1/health", Some(Accounts.Unknown))
    _ = assertEquals(withBadToken.status, 200)
  } yield () }

  check("structured requests require a single UEBA accept and body type before reading or writing") { routes =>
    val accept = CIString("Accept")
    val content = CIString("Content-Type")
    val attach = api.AttachRequest("deploy-sync", "pi:a1", Routes.agent("pi:a1"), "api", "", api.Accept.Room, None)
    val request = routes.request(Method.POST, "/api/v1/attach", Some(Accounts.Alice), Some(Ueba.encode(api.AttachRequest.codecUeba, attach)))
    val legacy = request.withEntity(api.AttachRequest.codecJson.encode(baboon.runtime.shared.BaboonCodecContext.Default, attach).noSpaces)
      .putHeaders(Header.Raw(content, "application/json"))
    def twice(name: CIString) = request.withHeaders(org.http4s.Headers(request.headers.headers :+ Header.Raw(name, Ueba.MediaType)))
    def rejected(reply: Reply, status: Int): Unit = {
      assertEquals((reply.status, reply.bytes.length, reply.all("Cache-Control")), (status, 0, List("no-store")))
      assertEquals(reply.all("Set-Cookie"), Nil)
    }
    for {
      reads <- List("/api/versions", "/api/v1/health", "/api/v1/whoami", "/api/v1/rooms", "/api/v1/capabilities").traverse { path =>
        routes.send(routes.request(Method.GET, path, Some(Accounts.Alice), None).removeHeader(accept))
      }
      _ = reads.foreach(rejected(_, 406))
      old <- List(legacy.removeHeader(accept), request.removeHeader(accept), twice(accept), request.putHeaders(Header.Raw(accept, "*/*")),
        request.putHeaders(Header.Raw(accept, "application/json")), request.putHeaders(Header.Raw(accept, Ueba.MediaType + ", application/json"))).traverse(routes.send)
      _ = old.foreach(rejected(_, 406))
      unsupported <- List(legacy, request.removeHeader(content), twice(content), request.putHeaders(Header.Raw(content, "text/plain")),
        request.putHeaders(Header.Raw(content, Ueba.MediaType + "; charset=utf-8"))).traverse(routes.send)
      _ = unsupported.foreach(rejected(_, 415))
      unread <- routes.send(legacy.withBodyStream(Stream.raiseError[IO](new AssertionError("the body was read"))))
      _ = rejected(unread, 415)
      disguised <- routes.send(legacy.putHeaders(Header.Raw(content, Ueba.MediaType)))
      _ = assertFailure(disguised, 400, "invalid")
      untouched <- routes.world.service.rooms(Fixtures.Root)
      _ = assertEquals(untouched, Vector.empty)
      admitted <- routes.send(request)
      _ = assertEquals((admitted.status, admitted.as(api.AttachResult.codecUeba).room.id), (200, attach.room))
    } yield ()
  }

  check("whoami describes the account and the credential of the token; a token of an administrator's account is no administrator") { routes => for {
    alice <- routes.get("/api/v1/whoami", Some(Accounts.Alice))
    _ = assertEquals(alice.status, 200)
    _ = assertEquals(alice.as(api.Identity.codecUeba), api.Identity("alice", "human", "Alice", "alice", false, ponygirls.auth.AccountJson.actor("alice"), false,
      api.VersionInfo("0.2.0", "0.2.0", List("0.2.0")), Wire.limits(Fixtures.limits)))
    ci <- routes.get("/api/v1/whoami", Some(Accounts.Ci))
    root <- routes.get("/api/v1/whoami", Some(Accounts.Root))
    _ = assertEquals((ci.as(api.Identity.codecUeba).userType, root.as(api.Identity.codecUeba).admin, root.as(api.Identity.codecUeba).browser), ("agent", false, false))
    // The rule of the shared account code: SHA-256 of "account-actor-v1:" and the id.
    _ = assertEquals(ponygirls.auth.AccountJson.actor("alice"), java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest("account-actor-v1:alice".getBytes("UTF-8"))))
  } yield () }

  /** Every member a distinct value, so that a member reported from another one cannot pass. */
  private val Distinct = Limits(bodyBytes = 1001, recipients = 7, participantsPerRoom = 9, postsPerMinute = 13, duplicateWindow = 17.seconds,
    pullMaxWait = 19.seconds, pullMaxLimit = 23, historyMaxLimit = 29)

  check("whoami reports the limits the service enforces: each configured one from its member, about and topic from the fixed rule", limits = Distinct) { routes => for {
    token <- routes.get("/api/v1/whoami", Some(Accounts.Bob)).map(_.as(api.Identity.codecUeba).limits)
    session <- routes.browserGet("/api/v1/whoami", "root").map(_.as(api.Identity.codecUeba).limits)
    _ = assertEquals(session, token)
    _ = assertEquals(token, api.Limits(bodyBytes = 1001, recipients = 7, postsPerMinute = 13, duplicateWindowMs = 17000, participantsPerRoom = 9,
      aboutChars = Syntax.MaxAboutChars, topicChars = Syntax.MaxTopicChars, pullLimit = 23, pullWaitMs = 19000, historyLimit = 29))
    // The fixed rules as the service enforces them: the reported number of code points is accepted, one more is not.
    attached <- routes.call("attach", Accounts.Bob, api.AttachRequest.codecUeba, api.AttachRequest("limits", "pi:b1", Routes.agent("pi:b1"), "reviewer",
      "\u00e9" * token.aboutChars, api.Accept.Room, Some("\ud83d\ude00" * token.topicChars)))
    _ = assertEquals(attached.status, 200)
    tooLong <- List(
      api.AttachRequest("limits", "pi:b1", Routes.agent("pi:b1"), "reviewer", "a" * (token.aboutChars + 1), api.Accept.Room, None),
      api.AttachRequest("limits", "pi:b1", Routes.agent("pi:b1"), "reviewer", "", api.Accept.Room, Some("a" * (token.topicChars + 1)))
    ).traverse(request => routes.call("attach", Accounts.Bob, api.AttachRequest.codecUeba, request))
    _ = tooLong.foreach(reply => assertFailure(reply, 400, "invalid"))
  } yield () }

  check("every other route refuses a missing, unknown or disabled token as unauthorized, before it reads the body") { routes =>
    val posts = List("attach", "detach", "post", "pull", "history", "roster", "join", "leave", "say", "read-mark", "archive")
    val unreadable = Stream.raiseError[IO](new AssertionError("the body was read")).covary[IO]
    for {
      replies <- List(None, Some(Accounts.Unknown), Some(Accounts.Mallory), Some("not-a-token")).flatTraverse { token =>
        List("whoami", "rooms").traverse(route => routes.get("/api/v1/" + route, token)) product
          posts.traverse(route => routes.send(routes.request(Method.POST, "/api/v1/" + route, token, Some(Array.emptyByteArray)).withBodyStream(unreadable))) map { case (gets, sent) => gets ++ sent }
      }
      _ = assertEquals(replies.size, 52)
      _ = replies.foreach(reply => assertEquals(assertFailure(reply, 401, "unauthorized").message, "invalid credentials"))
      twice <- routes.send(routes.request(Method.GET, "/api/v1/whoami", Some(Accounts.Alice), None).putHeaders(Header.Raw(CIString("Authorization"), "Bearer " + Accounts.Alice)))
      _ = assertEquals(twice.status, 200)
      two <- routes.send(routes.request(Method.GET, "/api/v1/whoami", None, None).withHeaders(Header.Raw(CIString("Host"), Accounts.Host), Header.Raw(CIString("Accept"), Ueba.MediaType),
        Header.Raw(CIString("Authorization"), "Bearer " + Accounts.Alice), Header.Raw(CIString("Authorization"), "Bearer " + Accounts.Bob)))
      _ = assertFailure(two, 401, "unauthorized")
      rooms <- routes.world.service.rooms(Fixtures.Root)
      _ = assertEquals(rooms, Vector.empty)
    } yield ()
  }

  check("a conversation over the wire: attach, post, pull, history, roster, rooms, detach") { routes => for {
    attached <- routes.attach(Accounts.Alice, "pi:a1", "api", topic = Some("release 12")).map(_.as(api.AttachResult.codecUeba))
    _ = assertEquals(attached.room, api.RoomInfo("deploy-sync", "release 12", 30, 1, "alice", "2026-11-26T18:40:00.000Z", None, None))
    _ = assertEquals(attached.participant, api.Participant("alice/api", "alice", "api", api.ParticipantKind.Agent, "", Some(Routes.agent("pi:a1")), "", api.Presence.Online,
      api.Activity.Unknown, api.Accept.Room, Some("2026-11-26T18:40:00.000Z"), Some(1)))
    _ = assertEquals((attached.cursor, attached.roster), (1, List(attached.participant)))
    joined <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", accept = api.Accept.Own).map(_.as(api.AttachResult.codecUeba))
    _ = assertEquals((joined.cursor, joined.roster.map(_.handle), joined.participant.kind, joined.participant.accept), (1, List("alice/api", "bob/reviewer"), api.ParticipantKind.Agent, api.Accept.Own))
    _ <- routes.world.time.advance(1500.millis)
    posted <- routes.post(Accounts.Alice, "pi:a1", "Review a2eae616.", to = List("bob/reviewer"), requestId = "toolu_01").map(_.as(api.PostResult.codecUeba))
    _ = assertEquals(posted, api.PostResult(2, "2026-11-26T18:40:01.500Z", List(api.RecipientOutlook("bob/reviewer", api.Outlook.NotAccepting)), false))
    replayed <- routes.post(Accounts.Alice, "pi:a1", "Review a2eae616.", to = List("bob/reviewer"), requestId = "toolu_01").map(_.as(api.PostResult.codecUeba))
    _ = assertEquals(replayed, posted.copy(replayed = true))
    reply <- routes.call("post", Accounts.Bob, api.PostRequest.codecUeba, api.PostRequest("deploy-sync", "pi:b1", List("alice/api"), "On it.", Some(2), "toolu_02")).map(_.as(api.PostResult.codecUeba))
    _ = assertEquals(reply, api.PostResult(3, "2026-11-26T18:40:01.500Z", List(api.RecipientOutlook("alice/api", api.Outlook.Unknown)), false))
    pulled <- routes.pull(Accounts.Alice, "pi:a1", after = attached.cursor).map(_.as(api.PullResult.codecUeba))
    _ = assertEquals(pulled, api.PullResult(List(api.Message("deploy-sync", 3, api.MessageKind.Chat, "bob", Some("bob/reviewer"), Some(api.ParticipantKind.Agent),
      Some(Routes.agent("pi:b1")), None, List("alice/api"), "On it.", Some(2), "2026-11-26T18:40:01.500Z")), 0, 3))
    history <- routes.call("history", Accounts.Bob, api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", None, None, 100, false)).map(_.as(api.HistoryResult.codecUeba))
    _ = assertEquals((history.head, history.next), (3, 3))
    _ = assertEquals(history.messages.map(_.agent), List(Some(Routes.agent("pi:a1")), Some(Routes.agent("pi:a1")), Some(Routes.agent("pi:b1"))))
    // The texts are compared by their hashes: a failure shows no message text.
    _ = assertEquals(history.messages.map(m => (m.seq, m.kind, m.event, m.actor, m.sender, m.to, m.body.hashCode)), List(
      (1, api.MessageKind.System, Some(api.SystemEvent.Topic), "alice", Some("alice/api"), Nil, "release 12".hashCode),
      (2, api.MessageKind.Chat, None, "alice", Some("alice/api"), List("bob/reviewer"), "Review a2eae616.".hashCode),
      (3, api.MessageKind.Chat, None, "bob", Some("bob/reviewer"), List("alice/api"), "On it.".hashCode)))
    forward <- routes.call("history", Accounts.Bob, api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", None, Some(1), 1, false)).map(_.as(api.HistoryResult.codecUeba))
    _ = assertEquals((forward.messages.map(_.seq), forward.head, forward.next), (List(2), 3, 2))
    page <- routes.call("history", Accounts.Bob, api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", Some(3), None, 1, false)).map(_.as(api.HistoryResult.codecUeba))
    _ = assertEquals((page.messages.map(_.seq), page.next), (List(2), 3))
    rooms <- routes.get("/api/v1/rooms", Some(Accounts.Bob)).map(_.as(api.RoomsResult.codecUeba))
    _ = assertEquals(rooms.rooms, List(api.RoomEntry(api.RoomInfo("deploy-sync", "release 12", 30, 3, "alice", "2026-11-26T18:40:00.000Z", None, None), true, false,
      0, 2, 0, 2, Some("2026-11-26T18:40:01.500Z"), None, None, None)))
    // The token of an administrator's account removes nobody else's participant; the owner's token does.
    refused <- routes.call("detach", Accounts.Root, api.DetachRequest.codecUeba, api.DetachRequest("deploy-sync", None, Some("bob/reviewer")))
    _ = assertEquals(refused.status, 403)
    detached <- routes.call("detach", Accounts.Bob, api.DetachRequest.codecUeba, api.DetachRequest("deploy-sync", None, Some("bob/reviewer")))
    _ = assertEquals((detached.status, detached.as(api.Ack.codecUeba)), (200, api.Ack(true)))
    roster <- routes.call("roster", Accounts.Alice, api.RosterRequest.codecUeba, api.RosterRequest("deploy-sync")).map(_.as(api.RosterResult.codecUeba))
    _ = assertEquals(roster.participants.map(p => (p.handle, p.presence, p.ackedSeq)), List(("alice/api", api.Presence.Online, Some(1)), ("bob/reviewer", api.Presence.Left, Some(1))))
    _ = assertEquals(roster.room.lastSeq, 3)
  } yield () }

  check("every timestamp on the wire has exactly three fraction digits, also at a whole second") { routes =>
    val whole = "2026-11-26T18:40:00.000Z"
    for {
      attached <- routes.attach(Accounts.Alice, "pi:a1", "api", topic = Some("plans")).map(_.as(api.AttachResult.codecUeba))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
      posted <- routes.post(Accounts.Alice, "pi:a1", "at a whole second").map(_.as(api.PostResult.codecUeba))
      pulled <- routes.pull(Accounts.Bob, "pi:b1", after = 0).map(_.as(api.PullResult.codecUeba))
      history <- routes.call("history", Accounts.Bob, api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", None, None, 10, false)).map(_.as(api.HistoryResult.codecUeba))
      roster <- routes.call("roster", Accounts.Bob, api.RosterRequest.codecUeba, api.RosterRequest("deploy-sync")).map(_.as(api.RosterResult.codecUeba))
      rooms <- routes.get("/api/v1/rooms", Some(Accounts.Bob)).map(_.as(api.RoomsResult.codecUeba))
      archived <- routes.browser("archive", "root", api.ArchiveRequest.codecUeba, api.ArchiveRequest("deploy-sync", true)).map(_.as(api.ArchiveResult.codecUeba))
      stamps = List(attached.room.createdAt, posted.createdAt) ++ attached.participant.lastSeenAt ++ pulled.messages.map(_.createdAt) ++
        history.messages.map(_.createdAt) ++ roster.participants.flatMap(_.lastSeenAt) ++ rooms.rooms.flatMap(entry => entry.lastVisibleAt.toList :+ entry.room.createdAt) ++
        archived.room.archivedAt :+ archived.room.createdAt
      _ = assertEquals(stamps.size, 13)
      _ = assertEquals(stamps.distinct, List(whole))
      _ <- routes.browser("archive", "root", api.ArchiveRequest.codecUeba, api.ArchiveRequest("deploy-sync", false))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
      _ <- routes.world.time.advance(10.millis)
      later <- routes.post(Accounts.Bob, "pi:b1", "ten milliseconds later").map(_.as(api.PostResult.codecUeba))
      _ = assertEquals((later.seq, later.createdAt), (5, "2026-11-26T18:40:00.010Z"))
    } yield ()
  }

  check("a request may name the version it speaks; another version, or the header twice, is version-mismatch before the credential is looked at") { routes =>
    def whoami(token: String, versions: List[String]): IO[Reply] = {
      val base = routes.request(Method.GET, "/api/v1/whoami", Some(token), None).removeHeader(CIString(Http.VersionHeader))
      val headers = base.headers.headers ++ versions.map(version => Header.Raw(CIString(Http.VersionHeader), version))
      routes.send(base.withHeaders(headers.map(header => header: Header.ToRaw)*))
    }
    for {
      without <- whoami(Accounts.Alice, Nil)
      current <- whoami(Accounts.Alice, List("0.2.0"))
      _ = assertEquals((without.status, current.status), (200, 200))
      refused <- List(whoami(Accounts.Alice, List("0.1.0")), whoami(Accounts.Alice, List("0.2.0", "0.2.0")), whoami(Accounts.Alice, List("0.2")),
        whoami(Accounts.Unknown, List("0.1.0"))).sequence
      _ = refused.foreach(reply => assertEquals(assertFailure(reply, 400, "version-mismatch").message, "unsupported API version"))
      post <- routes.send(routes.request(Method.POST, "/api/v1/attach", Some(Accounts.Alice), Some(Array.emptyByteArray)).putHeaders(Header.Raw(CIString(Http.VersionHeader), "0.1.0")))
      _ = assertFailure(post, 400, "version-mismatch")
      // The version check of a client reads /api/versions, which answers whatever the client speaks.
      open <- List("/api/versions", "/api/v1/health").traverse(path =>
        routes.send(routes.request(Method.GET, path, None, None).putHeaders(Header.Raw(CIString(Http.VersionHeader), "0.1.0"))))
      _ = assertEquals(open.map(_.status), List(200, 200))
    } yield ()
  }

  check("the routes of a person and of an administrator refuse a bearer token as forbidden, also an administrator's") { routes => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
    refused <- List(
      routes.call("join", Accounts.Alice, api.JoinRequest.codecUeba, api.JoinRequest("deploy-sync", "", None)),
      routes.call("leave", Accounts.Alice, api.LeaveRequest.codecUeba, api.LeaveRequest("deploy-sync")),
      routes.call("say", Accounts.Alice, api.SayRequest.codecUeba, api.SayRequest("deploy-sync", Nil, "hello", None, "r1")),
      routes.call("read-mark", Accounts.Alice, api.MarkReadRequest.codecUeba, api.MarkReadRequest("deploy-sync", 0)),
      routes.call("archive", Accounts.Root, api.ArchiveRequest.codecUeba, api.ArchiveRequest("deploy-sync", true)),
      routes.call("history", Accounts.Alice, api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", None, None, 10, true))).sequence
    _ = refused.foreach(reply => assertFailure(reply, 403, "forbidden"))
    stored <- routes.world.all()
    roster <- routes.world.service.roster(Fixtures.Root, "deploy-sync")
    _ = assertEquals((stored, roster.room.archived, roster.participants.map(_.participant.handle.text)), (Vector.empty, None, Vector("alice/api")))
  } yield () }

  check("a person over the wire: join, say, read-mark, rooms, roster and history; a person's read position is sent to nobody") { routes => for {
    me <- routes.browserGet("/api/v1/whoami", "alice").map(_.as(api.Identity.codecUeba))
    session <- routes.session("alice")
    _ = assert(session.credentialId.matches("session-[0-9a-f-]{36}"), session.credentialId)
    _ = assertEquals(me, api.Identity("alice", "human", "Alice", session.credentialId, true, ponygirls.auth.AccountJson.actor("alice"), false, Wire.versions, Wire.limits(Fixtures.limits)))
    root <- routes.browserGet("/api/v1/whoami", "root").map(_.as(api.Identity.codecUeba))
    _ = assertEquals((root.admin, root.browser), (true, true))
    joined <- routes.browser("join", "alice", api.JoinRequest.codecUeba, api.JoinRequest("deploy-sync", "in person", None)).map(_.as(api.JoinResult.codecUeba))
    person = api.Participant("alice/human", "alice", "human", api.ParticipantKind.Human, "Alice", None, "in person", api.Presence.Away, api.Activity.Unknown,
      api.Accept.Room, None, None)
    _ = assertEquals(joined, api.JoinResult(api.RoomInfo("deploy-sync", "", 30, 0, "alice", "2026-11-26T18:40:00.000Z", None, None), person, 0, List(person)))
    _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
    _ <- routes.post(Accounts.Bob, "pi:b1", "for alice in person", to = List("alice/human"))
    said <- routes.browser("say", "alice", api.SayRequest.codecUeba, api.SayRequest("deploy-sync", List("bob/reviewer"), "hello from a person", Some(1), "say-1")).map(_.as(api.PostResult.codecUeba))
    _ = assertEquals(said, api.PostResult(2, "2026-11-26T18:40:00.000Z", List(api.RecipientOutlook("bob/reviewer", api.Outlook.Unknown)), false))
    marked <- routes.browser("read-mark", "alice", api.MarkReadRequest.codecUeba, api.MarkReadRequest("deploy-sync", 1)).map(_.as(api.MarkReadResult.codecUeba))
    _ = assertEquals(marked, api.MarkReadResult("deploy-sync", 1))
    rooms <- routes.browserGet("/api/v1/rooms", "alice").map(_.as(api.RoomsResult.codecUeba))
    _ = assertEquals(rooms.rooms.map(e => (e.member, e.joined, e.people, e.agents, e.peopleOnline, e.agentsOnline, e.lastVisibleAt, e.readSeq, e.unread, e.unreadDirect)),
      List((true, true, 1, 1, 0, 1, Some("2026-11-26T18:40:00.000Z"), Some(1), Some(0), Some(0))))
    bobRooms <- routes.get("/api/v1/rooms", Some(Accounts.Bob)).map(_.as(api.RoomsResult.codecUeba))
    _ = assertEquals(bobRooms.rooms.map(e => (e.joined, e.readSeq, e.unread, e.unreadDirect)), List((false, None, None, None)))
    roster <- routes.call("roster", Accounts.Bob, api.RosterRequest.codecUeba, api.RosterRequest("deploy-sync")).map(_.as(api.RosterResult.codecUeba))
    _ = assertEquals(roster.participants.map(p => (p.handle, p.kind, p.displayName, p.agent.map(_.harness), p.ackedSeq)),
      List(("alice/human", api.ParticipantKind.Human, "Alice", None, None), ("bob/reviewer", api.ParticipantKind.Agent, "", Some("pi"), Some(0))))
    pulled <- routes.pull(Accounts.Bob, "pi:b1", after = 0).map(_.as(api.PullResult.codecUeba))
    _ = assertEquals(pulled.messages.map(m => (m.seq, m.actor, m.sender, m.senderKind, m.agent, m.replyTo)),
      List((2, "alice", Some("alice/human"), Some(api.ParticipantKind.Human), None, Some(1))))
    left <- routes.browser("leave", "alice", api.LeaveRequest.codecUeba, api.LeaveRequest("deploy-sync"))
    _ = assertEquals((left.status, left.as(api.Ack.codecUeba)), (200, api.Ack(true)))
  } yield () }

  check("an administrator over the wire: archive and unarchive, others' direct messages on request; a request against an archived room is conflict") { routes => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
    _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
    _ <- routes.post(Accounts.Alice, "pi:a1", "between alice and bob", to = List("bob/reviewer"))
    plain <- routes.browser("history", "root", api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", None, None, 10, false)).map(_.as(api.HistoryResult.codecUeba))
    asked <- routes.browser("history", "root", api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", None, None, 10, true)).map(_.as(api.HistoryResult.codecUeba))
    _ = assertEquals((plain.messages.map(_.seq), asked.messages.map(_.seq), plain.next, plain.head), (Nil, List(1), 1, 1))
    archived <- routes.browser("archive", "root", api.ArchiveRequest.codecUeba, api.ArchiveRequest("deploy-sync", true)).map(_.as(api.ArchiveResult.codecUeba))
    _ = assertEquals(archived.room, api.RoomInfo("deploy-sync", "", 30, 2, "alice", "2026-11-26T18:40:00.000Z", Some("2026-11-26T18:40:00.000Z"), Some("root")))
    conflict <- routes.attach(Accounts.Alice, "pi:a1", "api")
    _ = assertEquals(assertRefusal(conflict, 409, "conflict", FaultReason.RoomArchived).message, "room is archived")
    system <- routes.call("history", Accounts.Bob, api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", None, Some(1), 10, false)).map(_.as(api.HistoryResult.codecUeba))
    _ = assertEquals(system.messages, List(api.Message("deploy-sync", 2, api.MessageKind.System, "root", None, None, None, Some(api.SystemEvent.Archived), Nil, "", None,
      "2026-11-26T18:40:00.000Z")))
    reopened <- routes.browser("archive", "root", api.ArchiveRequest.codecUeba, api.ArchiveRequest("deploy-sync", false)).map(_.as(api.ArchiveResult.codecUeba))
    _ = assertEquals((reopened.room.archivedAt, reopened.room.archivedBy, reopened.room.lastSeq), (None, None, 3))
    notAdmin <- routes.browser("archive", "alice", api.ArchiveRequest.codecUeba, api.ArchiveRequest("deploy-sync", true))
    _ = assertFailure(notAdmin, 403, "forbidden")
    lines <- routes.lines.get
    root <- routes.session("root")
    _ = assert(lines.exists(line => line.contains("\"route\":\"archive\"") && line.contains(s"\"tokenId\":\"${root.credentialId}\"")), lines.mkString("\n"))
  } yield () }

  check("malformed and unknown input is invalid") { routes =>
    val dto = api.AttachRequest("deploy-sync", "pi:a1", Routes.agent("pi:a1"), "api", "", api.Accept.Room, None)
    val attach = Ueba.encode(api.AttachRequest.codecUeba, dto)
    val pull = Ueba.encode(api.PullRequest.codecUeba, api.PullRequest(dto.room, dto.sessionKey, Int.MaxValue, 50, 0, api.Activity.Idle))
    val archive = Ueba.encode(api.ArchiveRequest.codecUeba, api.ArchiveRequest(dto.room, false))
    // Compact strings have a length prefix. The final fields of attach are a one-byte enum and an option tag;
    // a pull ends with the activity enum. A post starts with the same room and sessionKey, followed by a list count.
    val counts = Ueba.encode(api.PostRequest.codecUeba, api.PostRequest(dto.room, dto.sessionKey, Nil, "hello", None, "r1"))
    val count = 1 + 1 + dto.room.length + 1 + dto.sessionKey.length
    for {
      malformed <- List(Array.emptyByteArray, attach.take(1), attach.dropRight(1), attach.take(attach.length / 2), attach ++ attach,
        attach :+ 0.toByte, attach.updated(0, 1.toByte), attach.updated(attach.length - 1, 2.toByte), attach.updated(attach.length - 2, 99.toByte),
        Array[Byte](0, -1, -1, -1, -1, 7), Array[Byte](0, -128, 0), Ueba.encode(api.AttachRequest.codecUeba, dto.copy(about = "\u0000")),
        attach.patch(attach.length - 3, Array[Byte](3, 0xed.toByte, 0xa0.toByte, 0x80.toByte), 1)
      ).traverse(body => routes.raw("attach", Accounts.Alice, body))
      _ = malformed.foreach(reply => assertFailure(reply, 400, "invalid"))
      untouched <- routes.world.service.rooms(Fixtures.Root)
      _ = assertEquals(untouched, Vector.empty)
      ok <- routes.raw("attach", Accounts.Alice, attach)
      _ = assertEquals(ok.status, 200)
      foreign <- List("pull" -> pull.updated(pull.length - 1, 99.toByte), "pull" -> pull.dropRight(2),
        "post" -> counts.patch(count, Array[Byte](-1, -1, -1, -1), 4), "post" -> counts.patch(count, Array[Byte](-1, -1, -1, 127), 4),
        "post" -> (counts :+ 0.toByte)).traverse((operation, body) => routes.raw(operation, Accounts.Alice, body))
      _ = foreign.foreach(reply => assert(assertFailure(reply, 400, "invalid").message.startsWith("request does not match the contract"), "the contract's refusal"))
      admin <- routes.session("root")
      badFlag <- routes.send(routes.asBrowser(routes.request(Method.POST, "/api/v1/archive", None, Some(archive.updated(archive.length - 1, 2.toByte))), admin))
      _ = assertFailure(badFlag, 400, "invalid")
      valid <- routes.raw("pull", Accounts.Alice, pull)
      _ = assertEquals(valid.status, 200)
      semantic <- routes.call("attach", Accounts.Alice, api.AttachRequest.codecUeba, dto.copy(nick = "Not A Nick"))
      _ = assertEquals(assertFailure(semantic, 400, "invalid").message, "invalid nick")
      mismatch <- routes.call("attach", Accounts.Alice, api.AttachRequest.codecUeba, dto.copy(agent = dto.agent.copy(sessionId = "a2")))
      _ = assertEquals(assertFailure(mismatch, 400, "invalid").message, "sessionKey must be agent.harness, a colon and agent.sessionId")
      query <- routes.send(routes.request(Method.POST, "/api/v1/attach?room=x", Some(Accounts.Alice), Some(attach)))
      _ = assertEquals(assertFailure(query, 400, "invalid").message, "query parameters are not supported")
      unknown <- List(routes.get("/api/v1/nothing", Some(Accounts.Alice)), routes.get("/api/v1/attach", Some(Accounts.Alice)), routes.raw("rooms", Accounts.Alice, attach),
        routes.get("/", None), routes.get("/api/v2/health", None), routes.raw("live", Accounts.Alice, attach),
        routes.get("/api/v1/search", Some(Accounts.Alice)), routes.raw("capabilities", Accounts.Alice, attach)).sequence
      _ = unknown.foreach(reply => assertEquals(assertFailure(reply, 404, "not-found").message, "unknown operation"))
      // The account plane answers its own paths in the account protocol's form, a path it does not know as not-found.
      account <- routes.account(Method.GET, "/nothing", None, None)
      _ = assertEquals((account.status, account.json), (404, Json.obj("error" -> Json.obj("code" -> Json.fromString("not-found"), "message" -> Json.fromString("not found")))))
    } yield ()
  }

  check("a server without model readings rejects an old probe and sends typed Models failures for both resources") { routes =>
    val path = "/api/models/v1"
    for {
      old <- routes.send(routes.request(Method.GET, path, None, None).removeHeader(CIString("Accept")))
      _ = assertEquals((old.status, old.bytes.length, old.all("Cache-Control")), (406, 0, List("no-store")))
      answers <- List(path, path + "/history/1h").traverse(target => routes.get(target, Some(Accounts.Alice)))
      _ = answers.foreach(reply => assertEquals((reply.status, reply.failure.code, reply.failure.reason), (404, "not-found", None)))
    } yield ()
  }

  check("each refusal has its status and stable code", limits = Fixtures.limits.copy(postsPerMinute = 1)) { routes => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
    _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
    forbidden <- routes.post(Accounts.Bob, "pi:a1", "not my session")
    _ = assertFailure(forbidden, 403, "forbidden")
    otherHandle <- routes.call("detach", Accounts.Bob, api.DetachRequest.codecUeba, api.DetachRequest("deploy-sync", None, Some("alice/api")))
    _ = assertFailure(otherHandle, 403, "forbidden")
    notFound <- routes.call("history", Accounts.Alice, api.HistoryRequest.codecUeba, api.HistoryRequest("nowhere", None, None, 10, false))
    _ = assertFailure(notFound, 404, "not-found")
    conflict <- routes.attach(Accounts.Alice, "pi:a2", "api")
    _ = assertRefusal(conflict, 409, "conflict", FaultReason.NickTaken)
    invalid <- routes.post(Accounts.Alice, "pi:a1", "to nobody", to = List("carol/worker"))
    _ = assertEquals(assertRefusal(invalid, 400, "invalid", FaultReason.RecipientNotActive).message, "no active participant carol/worker; active: alice/api, bob/reviewer")
    first <- routes.post(Accounts.Alice, "pi:a1", "one")
    _ = assertEquals(first.status, 200)
    _ <- routes.world.time.advance(12500.millis)
    limited <- routes.post(Accounts.Alice, "pi:a1", "two")
    _ = assertEquals(assertFailure(limited, 429, "rate-limited").message, "too many posts")
    _ = assert(limited.header("Retry-After").contains("48"), "Retry-After of 48 s")
    _ = assert(first.header("Retry-After").isEmpty, "no Retry-After")
    tooLong <- routes.post(Accounts.Bob, "pi:b1", "x" * 8193)
    _ = assertEquals(assertFailure(tooLong, 413, "too-large").message, "body exceeds 8192 bytes")
  } yield () }

  check("a request beyond the bound is too large, by its declared length and by what actually arrives", limits = Fixtures.limits.copy(bodyBytes = 64)) { routes =>
    val bound = Http.maxRequestBytes(Fixtures.limits.copy(bodyBytes = 64))
    // A compact message admits no padding. Repeat the same recipient (addressed once) and vary the request id.
    def padded(bytes: Int): Array[Byte] = {
      val dto = api.PostRequest("deploy-sync", "pi:a1", Nil, "hello", None, "r")
      val recipient = "bob/reviewer"
      val extra = bytes - Ueba.encode(api.PostRequest.codecUeba, dto).length
      val width = recipient.length + 1
      val encoded = Ueba.encode(api.PostRequest.codecUeba, dto.copy(to = List.fill(extra / width)(recipient), requestId = "r" * (1 + extra % width)))
      assertEquals(encoded.length, bytes)
      encoded
    }
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
      atBound <- routes.raw("post", Accounts.Alice, padded(bound))
      _ = assertEquals(atBound.status, 200)
      declared <- routes.raw("post", Accounts.Alice, padded(bound + 1))
      _ = assertEquals(assertFailure(declared, 413, "too-large").message, "request too large")
      chunked <- routes.send(routes.request(Method.POST, "/api/v1/post", Some(Accounts.Alice), Some(Array.emptyByteArray))
        .withBodyStream(Stream.emits(padded(bound + 1).toSeq).covary[IO]).removeHeader(CIString("Content-Length")))
      _ = assertEquals(assertFailure(chunked, 413, "too-large").message, "request too large")
      // Unbounded input is cut off after one byte beyond the bound, not collected.
      endless <- routes.send(routes.request(Method.POST, "/api/v1/post", Some(Accounts.Alice), Some(Array.emptyByteArray))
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
    _ = assertEquals(reply.as(api.PullResult.codecUeba).messages.map(m => (m.seq, m.sender, m.body.hashCode)), List((1, Some("alice/api"), "wake up".hashCode)))
    tooLong <- routes.pull(Accounts.Bob, "pi:b1", after = 1, waitMs = 25001)
    _ = assertEquals(assertFailure(tooLong, 400, "invalid").message, "waitMs must be 0 to 25000")
    empty <- routes.pull(Accounts.Bob, "pi:b1", after = 1, waitMs = 25000).start
    _ <- eventually("the second pull waits")(routes.world.time.sleepers.map(_.size == 1))
    _ <- routes.world.time.advance(25.seconds)
    timedOut <- empty.joinWithNever
    _ = assertEquals(timedOut.as(api.PullResult.codecUeba), api.PullResult(Nil, 0, 1))
  } yield () }

  check("search and capabilities admit a bearer token and a browser session alike; a hit carries the message as history shows it") { routes =>
    val request = api.SearchRequest("kestrel", api.SearchMode.Lexical, None, None, None, false, false, 0, 10)
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer")
      _ <- routes.post(Accounts.Bob, "pi:b1", "harbour kestrel", to = List("alice/api"))
      token <- routes.call("search", Accounts.Alice, api.SearchRequest.codecUeba, request)
      browser <- routes.browser("search", "alice", api.SearchRequest.codecUeba, request)
      _ = assertEquals((token.status, browser.status), (200, 200))
      _ = assert(token.bytes.sameElements(browser.bytes), "a token and a browser session get the same answer")
      _ = assert(token.header("Content-Type").contains(Ueba.MediaType) && token.header("Cache-Control").contains("no-store"), "Content-Type and Cache-Control")
      history <- routes.call("history", Accounts.Alice, api.HistoryRequest.codecUeba, api.HistoryRequest("deploy-sync", None, None, 10, false))
      result = token.as(api.SearchResult.codecUeba)
      _ = assertEquals(result.hits.map(hit => (hit.message, hit.chunkStart, hit.chunkEnd)), history.as(api.HistoryResult.codecUeba).messages.map(m => (m, 0, m.body.length)))
      _ = assertEquals((result.mode, result.countScope, result.total, result.rankingLimit, result.pending), (api.SearchMode.Lexical, "ExactMatches", 1L, None, 0L))
      _ = assertEquals(browser.as(api.SearchResult.codecUeba).rankingLimit, None)
      other <- routes.call("search", Accounts.Bob, api.SearchRequest.codecUeba, request.copy(room = Some("deploy-sync")))
      _ = assertEquals(other.as(api.SearchResult.codecUeba).total, 1L)
      root <- routes.call("search", Accounts.Root, api.SearchRequest.codecUeba, request.copy(room = Some("deploy-sync")))
      _ = assertFailure(root, 404, "not-found")
      capabilities <- List(routes.get("/api/v1/capabilities", Some(Accounts.Alice)), routes.browserGet("/api/v1/capabilities", "root")).sequence
      _ = capabilities.foreach(reply => assertEquals((reply.status, reply.as(api.SearchCapabilities.codecUeba)), (200, api.SearchCapabilities(List(api.SearchMode.Lexical), List(api.SearchMode.Lexical)))))
      semantic <- routes.call("search", Accounts.Alice, api.SearchRequest.codecUeba, request.copy(mode = api.SearchMode.Semantic))
      _ = assertEquals(assertFailure(semantic, 503, "unavailable").message, "semantic retrieval is not configured; lexical-only capability")
      // R51: every 503 carries Retry-After, the account protocol's wait for an outage.
      _ = assert(semantic.header("Retry-After").contains(Http.UnavailableRetryAfterSeconds.toString), "Retry-After of an unavailable mode")
      anonymous <- routes.get("/api/v1/capabilities", None)
      _ = assertFailure(anonymous, 401, "unauthorized")
      lines <- routes.lines.get
      _ = assert(lines.exists(line => line.contains("\"route\":\"search\"") && line.contains("\"status\":200")), lines.mkString("\n"))
      _ = assert(lines.exists(line => line.contains("\"route\":\"capabilities\"") && line.contains("\"status\":200")), lines.mkString("\n"))
      _ = assert(!lines.exists(_.contains("kestrel")), lines.mkString("\n"))
    } yield ()
  }

  check("search reads the page as the caller is after its body: an administrator demoted and a session ended while the body arrived decide it") { routes =>
    val request = api.SearchRequest("kestrel", api.SearchMode.Lexical, Some("deploy-sync"), None, None, false, true, 0, 10)
    /** The search of `session`, whose body arrives only after `meanwhile` ran: after the request was admitted. */
    def searched(session: Session, value: api.SearchRequest, meanwhile: IO[Unit]): IO[Reply] = {
      val bytes = Ueba.encode(api.SearchRequest.codecUeba, value)
      routes.send(routes.asBrowser(routes.request(Method.POST, "/api/v1/search", None, Some(bytes)), session)
        .withBodyStream(Stream.eval(meanwhile).drain ++ Stream.emits(bytes.toSeq)))
    }
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
      _ <- routes.post(Accounts.Alice, "pi:a1", "harbour kestrel")
      _ <- routes.browser("join", "alice", api.JoinRequest.codecUeba, api.JoinRequest("deploy-sync", "", None))
      root <- routes.session("root")
      alice <- routes.session("alice")
      served <- searched(root, request, IO.unit)
      _ = assertEquals((served.status, served.as(api.SearchResult.codecUeba).total), (200, 1L))
      demotion = routes.reload(Accounts.config(Accounts.users.map(user => if (user.id == "root") user.copy(admin = false) else user))).map(r => assert(r.isRight))
      demoted <- searched(root, request, demotion)
      _ = assertFailure(demoted, 404, "not-found")
      signOut = routes.account(Method.POST, "/logout", Some(alice.cookie), Some(Json.obj()), Routes.ActorHeader -> alice.actor).map(reply => assertEquals(reply.status, 200))
      revoked <- searched(alice, request.copy(othersDirect = false), signOut)
      _ = assertFailure(revoked, 401, "unauthorized")
    } yield ()
  }

  check("F11, F12: the search route admits its largest legal request whatever the posting limits; a NUL in the query is invalid",
    limits = Fixtures.limits.copy(bodyBytes = 1, recipients = 1)) { routes =>
    def request(query: String): Array[Byte] = Ueba.encode(api.SearchRequest.codecUeba,
      api.SearchRequest(query, api.SearchMode.Lexical, None, None, None, false, false, 0, 10))
    // Each UTF-16 unit takes three bytes. Even this request fits the posting bound now. Exercise the independent
    // search budget by its declared length too, and by actual bytes (a compact value admits no trailing padding).
    val longest = request("雪" * SearchMaxUnits)
    val search = routes.request(Method.POST, "/api/v1/search", Some(Accounts.Alice), Some(longest))
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api")
      largest <- routes.send(search)
      _ = assertEquals(largest.status, 200)
      atBound <- routes.send(search.putHeaders(Header.Raw(CIString("Content-Length"), Http.SearchRequestBytes.toString)))
      _ = assertEquals(atBound.status, 200)
      exact <- routes.raw("search", Accounts.Alice, longest.padTo(Http.SearchRequestBytes, 0.toByte))
      _ = assertFailure(exact, 400, "invalid")
      beyond <- routes.raw("search", Accounts.Alice, longest.padTo(Http.SearchRequestBytes + 1, 0.toByte))
      _ = assertFailure(beyond, 413, "too-large")
      nul <- routes.raw("search", Accounts.Alice, request("kestrel\u0000"))
      _ = assertFailure(nul, 400, "invalid")
    } yield ()
  }

  /** A store whose transactions fail with a text no caller may see. */
  private final class BrokenStore(text: String) extends ChatStore {
    def transaction[A](work: ChatTransaction => A): IO[A] = IO.raiseError(new IllegalStateException(text))
    def read[A](work: ChatReads => A): IO[A] = IO.raiseError(new IllegalStateException(text))
    def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = IO.raiseError(new IllegalStateException(text))
  }

  test("an unexpected failure is unavailable, with a fixed message and a log line that names only its class") {
    run(leg.backend.flatMap(Routes.create(Fixtures.limits, _ => new BrokenStore("relation \"messages\" does not exist; password=hunter2"), Fixtures.live, _, told = true)).use { routes => for {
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
        routes.raw("post", Accounts.Alice, Ueba.encode(api.PostRequest.codecUeba, api.PostRequest("deploy-sync", "pi:a1", Nil, body, None, "r")).dropRight(1)), routes.pull(Accounts.Bob, "pi:b1", 0),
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

final class HttpSuite extends HttpContract(identity)
/** On the store that reads a pull's answer in one state and writes its acknowledgement later, with others. */
final class BatchingHttpSuite extends HttpContract(blabber.support.BatchingPullStore.over(_))
/** On Blabber's storage on ClickHouse: the chat rows and the accounts in one owned database. */
final class ClickHouseHttpSuite extends HttpContract(identity, blabber.support.ClickHouseLeg)
