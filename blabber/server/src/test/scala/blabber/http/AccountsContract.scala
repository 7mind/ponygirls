package blabber.http

import blabber.api
import blabber.auth.{BlabberAuth, ChatIdentityHistory, DeclaredIds}
import blabber.domain.{Caller, LiveLimits}
import blabber.storage.MemoryChatStore
import blabber.support.{ChatSuite, Fixtures, PostgresAdapter}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import io.circe.Json
import org.http4s.{Header, Method, Request}
import org.http4s.websocket.WebSocketFrame
import org.typelevel.ci.CIString
import ponygirls.auth.{ConnectionTransactions, SharedAccountStorage, Totp}
import ponygirls.auth.boundary.{DeclaredTokenConfig, DeclaredUserConfig}
import scala.concurrent.duration.*

/** Where the routes keep their chat and their accounts: the in-memory store and the shared module's in-memory account
  * store, or one owned PostgreSQL database for both (the shared tables, Blabber's installation of declared ids). */
trait AccountsWorld {
  def label: String
  def routes(live: LiveLimits, told: Boolean): Resource[IO, Routes]
}
object MemoryAccountsWorld extends AccountsWorld {
  val label = "memory"
  def routes(live: LiveLimits, told: Boolean): Resource[IO, Routes] =
    Routes.create(Fixtures.limits, new MemoryChatStore(_ => true), live, AccountBackend.memory, told)
}
object PostgresAccountsWorld extends AccountsWorld {
  val label = "postgres"
  def routes(live: LiveLimits, told: Boolean): Resource[IO, Routes] = PostgresAdapter.database(PostgresAdapter.config).flatMap { database =>
    val storage = new SharedAccountStorage(ConnectionTransactions.jdbc(database), (c, fingerprints) => new ChatIdentityHistory(c, fingerprints))
    Routes.create(Fixtures.limits, PostgresAdapter.chatStore(database), live, _ => AccountBackend(storage, new DeclaredIds(_ => IO.unit).installation(storage)), told)
  }
}

/** Accounts in the server (unit U8) over HTTP, written once and run on both account stores: every route against every
  * kind of caller, the administrator's power on a browser session only, bearer secrets refused as passwords, the login
  * guard's `Retry-After`, and what a revocation, a sign-out, a replacing sign-in, a disabled account, a demotion and a
  * reload end or change, for waiting pulls and for live sockets, on the controlled clock. */
abstract class AccountsContract(world: AccountsWorld) extends ChatSuite {
  private def check(name: String, told: Boolean = true)(body: Routes => IO[Unit]): Unit =
    test(s"$name [${world.label}]") { run(world.routes(Fixtures.live, told).use(body)) }
  private def json(reply: Reply): Json = reply.json
  private def ok(reply: Reply): Reply = { assertEquals(reply.status, 200, reply.body); reply }

  /** A browser's request of the account plane with the session's cookie and actor. */
  private def acting(routes: Routes, session: Session, method: Method, path: String, body: Option[Json]): IO[Reply] =
    routes.account(method, path, Some(session.cookie), body, Routes.ActorHeader -> session.actor)
  /** A token issued in the dashboard to `session`'s account: its id and its secret. */
  private def issue(routes: Routes, session: Session): IO[(String, String)] =
    acting(routes, session, Method.POST, "/tokens", Some(Json.obj("name" -> Json.fromString("laptop"), "scopes" -> Json.arr(Json.fromString("api"))))).map { reply =>
      val issued = ok(reply).json.hcursor
      (issued.downField("token").get[String]("id").fold(throw _, identity), issued.get[String]("secret").fold(throw _, identity))
    }
  private def revoke(routes: Routes, session: Session, id: String): IO[Unit] =
    acting(routes, session, Method.POST, s"/tokens/$id/revoke", Some(Json.obj())).map(ok).void
  private def reloaded(routes: Routes, users: Vector[DeclaredUserConfig]): IO[Unit] =
    routes.reload(Accounts.config(users)).map(result => assert(result.isRight, result.left.toOption.map(_.getClass.getName)))
  private def changed(id: String)(change: DeclaredUserConfig => DeclaredUserConfig): Vector[DeclaredUserConfig] =
    Accounts.users.map(user => if (user.id == id) change(user) else user)

  // ---- every route against every kind of caller ----

  private final case class Route(name: String, method: Method, path: String, body: Option[String], served: Served, person: Boolean)
  private def post[A](name: String, codec: baboon.runtime.shared.BaboonJsonCodec[A], value: A, served: Served, person: Boolean = false): Route =
    Route(name, Method.POST, "/api/v1/" + name.takeWhile(_ != ' '), Some(Wire.encode(codec, value).noSpaces), served, person)
  private val Main = "r-main"
  /** In the order they are sent to each caller: a person joins before it says, marks and leaves. */
  private def table(tag: String): Vector[Route] = Vector(
    Route("whoami", Method.GET, "/api/v1/whoami", None, Served.Either, person = false),
    Route("rooms", Method.GET, "/api/v1/rooms", None, Served.Either, person = false),
    Route("capabilities", Method.GET, "/api/v1/capabilities", None, Served.Either, person = false),
    post("attach", api.AttachRequest.codecJson, api.AttachRequest("r-attach", "pi:a5", Routes.agent("pi:a5"), "five", "", api.Accept.Room, None), Served.Bearer),
    post("post", api.PostRequest.codecJson, api.PostRequest(Main, "pi:a1", Nil, s"posted by $tag", None, s"post-$tag"), Served.Bearer),
    post("pull", api.PullRequest.codecJson, api.PullRequest(Main, "pi:a1", 0, 10, 0, api.Activity.Idle), Served.Bearer),
    post("detach by session key", api.DetachRequest.codecJson, api.DetachRequest("r-detach", Some("pi:a3"), None), Served.Either),
    post("detach by handle", api.DetachRequest.codecJson, api.DetachRequest(Main, None, Some("alice/spare")), Served.Either),
    post("history", api.HistoryRequest.codecJson, api.HistoryRequest(Main, None, None, 10, false), Served.Either),
    post("roster", api.RosterRequest.codecJson, api.RosterRequest(Main), Served.Either),
    post("search", api.SearchRequest.codecJson, api.SearchRequest("kestrel", api.SearchMode.Lexical, Some(Main), None, None, false, false, 0, 10), Served.Either),
    post("join", api.JoinRequest.codecJson, api.JoinRequest(Main, "", None), Served.BrowserSession, person = true),
    post("say", api.SayRequest.codecJson, api.SayRequest(Main, Nil, s"said by $tag", None, s"say-$tag"), Served.BrowserSession, person = true),
    post("read-mark", api.MarkReadRequest.codecJson, api.MarkReadRequest(Main, 0), Served.BrowserSession, person = true),
    post("leave", api.LeaveRequest.codecJson, api.LeaveRequest(Main), Served.BrowserSession, person = true),
    post("archive", api.ArchiveRequest.codecJson, api.ArchiveRequest("r-archive", false), Served.BrowserSession, person = true))

  /** A status, and for a refusal its code and reason. */
  private final case class Expect(status: Int, code: Option[String], reason: Option[String])
  private val Served200 = Expect(200, None, None)
  private def refused(status: Int, code: String): Expect = Expect(status, Some(code), None)
  private val Unauthorized = refused(401, "unauthorized")
  private val Forbidden = refused(403, "forbidden")
  private val Invalid = refused(400, "invalid")
  private val Mismatch = Expect(409, Some("conflict"), Some("actor-mismatch"))

  /** A kind of caller: how it presents itself, and what each route answers it. */
  private final case class Kind(label: String, present: Request[IO] => Request[IO], answer: Route => Expect)
  private def header(name: String, value: String): Request[IO] => Request[IO] = _.putHeaders(Header.Raw(CIString(name), value))
  private def bearer(token: String): Request[IO] => Request[IO] = header("Authorization", "Bearer " + token)
  private def browser(session: Session, origin: Option[String], actor: Option[String]): Request[IO] => Request[IO] = request =>
    (header("Cookie", session.cookie) andThen origin.fold(identity[Request[IO]])(header("Origin", _)) andThen
      actor.fold(identity[Request[IO]])(header(Routes.ActorHeader, _)))(request)
  /** What a bearer token of an enabled account is answered; a person's session; an administrator's. */
  private def asToken(route: Route): Expect = if (route.served == Served.BrowserSession) Forbidden else Served200
  /** An administrator's account's token is an ordinary token of an account that is no member of the room: its session
    * key names no participant, the handle is another account's, the room answers as if absent. */
  private def asAdministratorToken(route: Route): Expect = route.name match {
    case "post" | "pull" | "detach by handle" => Forbidden
    case "detach by session key" | "history" | "roster" | "search" => refused(404, "not-found")
    case _ => asToken(route)
  }
  private def asPerson(route: Route): Expect =
    if (route.served == Served.Bearer || route.name == "detach by session key" || route.name == "archive") Forbidden else Served200
  private def asAdministrator(route: Route): Expect = if (route.served == Served.Bearer || route.name == "detach by session key") Forbidden else Served200
  /** The browser routes' actor rule follows the kind of credential: a bearer route refuses the browser first. */
  private def actorRule(route: Route, refusal: Expect): Expect =
    if (route.name == "whoami") Served200 else if (route.served == Served.Bearer) Forbidden else refusal

  /** Everything a caller could change: every room an administrator lists, with all its messages and its roster, and the
    * room list of Alice's person (her read marks). */
  private def snapshot(routes: Routes): IO[String] = {
    val service = routes.world.service
    val alice = Fixtures.AlicePerson
    service.rooms(Fixtures.Root).flatMap(_.traverse { room =>
      (routes.world.all(room.room.id, Fixtures.limits.historyMaxLimit), service.roster(Fixtures.Root, room.room.id)).tupled.map((messages, roster) =>
        s"${room.room} ${messages.map(m => (m.seq, m.body, m.to))} ${roster.participants.map(p => (p.participant.handle, p.participant.state, p.participant.about))}")
    }).flatMap(rooms => service.rooms(alice).map(own => rooms.mkString("\n") + own.map(e => (e.room.id, e.reading)).mkString))
  }

  check("every route against every kind of caller: the contract's status, code and reason; a refusal writes nothing") { routes =>
    for {
      // The rooms the table's requests address, with what each served request needs.
      _ <- List(routes.attach(Accounts.Alice, "pi:a1", "api", room = Main), routes.attach(Accounts.Alice, "pi:a2", "spare", room = Main),
        routes.attach(Accounts.Alice, "pi:a3", "three", room = "r-detach"), routes.attach(Accounts.Alice, "pi:a4", "four", room = "r-archive"),
        routes.post(Accounts.Alice, "pi:a1", "kestrel notes", room = Main)).traverse_(_.map(ok))
      alice <- routes.session("alice")
      root <- routes.session("root")
      ended <- routes.signIn("alice")
      _ <- routes.signOut(ended).map(ok)
      (revokedId, revokedSecret) <- issue(routes, alice)
      _ <- revoke(routes, alice, revokedId)
      bob <- routes.session("bob")
      kinds = Vector(
        Kind("no credential", identity, _ => Unauthorized),
        Kind("an unknown token", bearer(Accounts.Unknown), _ => Unauthorized),
        Kind("a bearer token", bearer(Accounts.Alice), asToken),
        Kind("an administrator's bearer token", bearer(Accounts.Root), asAdministratorToken),
        Kind("a person's browser session", browser(alice, Some(Accounts.Origin), Some(alice.actor)), asPerson),
        Kind("an administrator's browser session", browser(root, Some(Accounts.Origin), Some(root.actor)), asAdministrator),
        Kind("an ended browser session", browser(ended, Some(Accounts.Origin), Some(ended.actor)), _ => Unauthorized),
        Kind("a revoked token", bearer(revokedSecret), _ => Unauthorized),
        Kind("a disabled account's token", bearer(Accounts.Mallory), _ => Unauthorized),
        Kind("a token and a session at once", bearer(Accounts.Alice) andThen browser(alice, Some(Accounts.Origin), Some(alice.actor)), _ => Unauthorized),
        Kind("a token to another host", bearer(Accounts.Alice) andThen header("Host", "other.test"), _ => Forbidden),
        Kind("a session to another host", browser(alice, Some(Accounts.Origin), Some(alice.actor)) andThen header("Host", "other.test"), _ => Forbidden),
        Kind("a session from another origin", browser(alice, Some("http://evil.test"), Some(alice.actor)), _ => Forbidden),
        Kind("a session's request without an origin", browser(alice, None, Some(alice.actor)), route => if (route.method == Method.POST) Forbidden else asPerson(route)),
        Kind("a session without its actor", browser(alice, Some(Accounts.Origin), None), actorRule(_, Invalid)),
        Kind("a session with another account's actor", browser(alice, Some(Accounts.Origin), Some(bob.actor)), actorRule(_, Mismatch)))
      rows <- kinds.flatTraverse { kind =>
        table(kind.label.filter(_.isLetter).take(24)).traverse { route =>
          val request = kind.present(routes.request(route.method, route.path, None, route.body))
          for {
            before <- snapshot(routes)
            reply <- routes.send(request)
            after <- snapshot(routes)
          } yield (kind.label, route.name, kind.answer(route), reply, before == after)
        }
      }
      _ = assertEquals(rows.size, 16 * 16)
      failures = rows.collect { case (kind, route, expected, reply, unchanged)
        if expected != Expect(reply.status, Option.when(reply.status != 200)(reply.failure.code), Option.when(reply.status != 200)(reply.failure.reason).flatten) ||
          (expected.status != 200 && !unchanged) =>
        s"$kind, $route: expected $expected, got ${reply.status} ${reply.body.take(160)}${if (!unchanged) " (and it wrote)" else ""}"
      }
      _ = assert(failures.isEmpty, failures.mkString("\n"))
      // A refusal's body is Blabber's Failure, with a reason only for the actor of another account.
      _ = rows.filter(_._4.status != 200).foreach { (kind, route, _, reply, _) =>
        assertEquals(reply.json.asObject.map(_.keys.toSet), Some(Set("code", "message", "reason")), s"$kind, $route")
      }
    } yield ()
  }

  check("the administrator's power exists on a browser session only: the same account's bearer token reads and moderates as any member") { routes =>
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = "private").map(ok)
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "private").map(ok)
      _ <- routes.post(Accounts.Alice, "pi:a1", "kestrel between alice and bob", to = List("bob/reviewer"), room = "private").map(ok)
      token <- routes.get("/api/v1/whoami", Some(Accounts.Root)).map(_.as(api.Identity.codecJson))
      session <- routes.browserGet("/api/v1/whoami", "root").map(_.as(api.Identity.codecJson))
      _ = assertEquals((token.admin, token.browser, session.admin, session.browser), (false, false, true, true))
      tokenRooms <- routes.get("/api/v1/rooms", Some(Accounts.Root)).map(_.as(api.RoomsResult.codecJson).rooms.map(_.room.id))
      sessionRooms <- routes.browserGet("/api/v1/rooms", "root").map(_.as(api.RoomsResult.codecJson).rooms.map(_.room.id))
      _ = assertEquals((tokenRooms, sessionRooms), (Nil, List("private")))
      history = api.HistoryRequest("private", None, None, 10, true)
      byToken <- routes.call("history", Accounts.Root, api.HistoryRequest.codecJson, history)
      bySession <- routes.browser("history", "root", api.HistoryRequest.codecJson, history)
      _ = assertEquals((byToken.status, byToken.failure.code, bySession.status), (404, "not-found", 200))
      detach = api.DetachRequest("private", None, Some("bob/reviewer"))
      _ <- routes.call("attach", Accounts.Root, api.AttachRequest.codecJson, api.AttachRequest("private", "pi:r1", Routes.agent("pi:r1"), "ops", "", api.Accept.Room, None)).map(ok)
      tokenDetach <- routes.call("detach", Accounts.Root, api.DetachRequest.codecJson, detach)
      _ = assertEquals((tokenDetach.status, tokenDetach.failure.code), (403, "forbidden"))
      tokenSearch <- routes.call("search", Accounts.Root, api.SearchRequest.codecJson, api.SearchRequest("kestrel", api.SearchMode.Lexical, Some("private"), None, None, false, true, 0, 10))
      _ = assertEquals((tokenSearch.status, tokenSearch.failure.code), (403, "forbidden"))
      sessionDetach <- routes.browser("detach", "root", api.DetachRequest.codecJson, detach)
      _ = assertEquals(sessionDetach.status, 200, sessionDetach.body)
    } yield ()
  }

  // ---- passwords ----

  check("a bearer secret is refused as a password at sign-in as a wrong password is: a configured token, also a disabled account's, and a live issued token") { routes =>
    val token = Accounts.Alice
    val dora = DeclaredUserConfig("dora", "human", "Dora", Vector.empty, Some("dora"), Some(Accounts.passwordFile("dora", token)), enabled = true, admin = false)
    val fay = DeclaredUserConfig("fay", "human", "Fay", Vector.empty, Some("fay"), Some(Accounts.passwordFile("fay", Accounts.Mallory)), enabled = true, admin = false)
    def same(refusedReply: Reply, wrongReply: Reply): Unit = {
      assertEquals((refusedReply.status, refusedReply.body), (wrongReply.status, wrongReply.body))
      assertEquals(refusedReply.headers.headers.map(_.name).toSet, wrongReply.headers.headers.map(_.name).toSet)
      assertEquals((refusedReply.all("Set-Cookie"), refusedReply.status), (Nil, 401))
    }
    for {
      _ <- reloaded(routes, Accounts.users ++ Vector(dora, fay))
      (asToken, _) <- routes.login("dora", token)
      (wrong, _) <- routes.login("dora", "a wrong password")
      _ = same(asToken, wrong)
      (asDisabled, _) <- routes.login("fay", Accounts.Mallory)
      _ = same(asDisabled, wrong)
      // An issued token's secret, made a person's password afterwards.
      alice <- routes.session("alice")
      (id, secret) <- issue(routes, alice)
      erin = DeclaredUserConfig("erin", "human", "Erin", Vector.empty, Some("erin"), Some(Accounts.passwordFile("erin", secret)), enabled = true, admin = false)
      _ <- reloaded(routes, Accounts.users ++ Vector(dora, fay, erin))
      (asIssued, _) <- routes.login("erin", secret)
      _ = same(asIssued, wrong)
      // Once revoked it is a secret of nobody's: the password signs in.
      _ <- revoke(routes, alice, id)
      (after, cookie) <- routes.login("erin", secret)
      _ = assertEquals((after.status, cookie.nonEmpty), (200, true))
    } yield ()
  }

  check("with imperative accounts on, a bearer secret is weak-password at sign-up and at a password change, and nothing is kept") { routes =>
    val totpSecret = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
    val keyFile = Accounts.file("totp.key", ponygirls.auth.Secrets.generate() + "\n")
    val on = Accounts.config(Accounts.users).copy(accounts = Accounts.NoImperative.copy(enabled = true, keyFile = Some(keyFile), signupEnabled = true,
      requireApproval = false, issuer = Some("Blabber")))
    def signup(user: String, password: String): IO[Reply] = {
      val code = Totp.code(Totp.decodeSecret(totpSecret).get, Totp.stepAt(routes.clock.instant()))
      routes.account(Method.POST, "/signup", None, Some(Json.obj("username" -> Json.fromString(user), "email" -> Json.fromString(s"$user@example.test"),
        "password" -> Json.fromString(password), "totpSecret" -> Json.fromString(totpSecret), "totpCode" -> Json.fromString(code), "requireTotp" -> Json.False)))
    }
    for {
      _ <- routes.reload(on).map(result => assert(result.isRight))
      refused <- signup("erin", Accounts.Ci)
      _ = assertEquals((refused.status, refused.json.hcursor.downField("error").get[String]("code").toOption, refused.all("Set-Cookie")), (400, Some("weak-password"), Nil))
      admitted <- signup("erin", "a synthetic password for erin")
      _ = assertEquals(admitted.status, 200, admitted.body)
      (_, cookie) <- routes.login("erin", "a synthetic password for erin")
      session = Session(cookie.get, ponygirls.auth.AccountJson.actor("erin"), "")
      changed <- acting(routes, session, Method.POST, "/profile/password",
        Some(Json.obj("currentPassword" -> Json.fromString("a synthetic password for erin"), "newPassword" -> Json.fromString(Accounts.Alice))))
      _ = assertEquals((changed.status, changed.json.hcursor.downField("error").get[String]("code").toOption), (400, Some("weak-password")))
      (still, kept) <- routes.login("erin", "a synthetic password for erin")
      _ = assertEquals((still.status, kept.nonEmpty), (200, true))
      who <- routes.send(routes.request(Method.GET, "/api/v1/whoami", None, None).putHeaders(Header.Raw(CIString("Cookie"), cookie.get)))
      _ = assertEquals((who.status, who.as(api.Identity.codecJson).userType), (200, "human"))
    } yield ()
  }

  check("the declared login's guard: ten attempts a minute per client address, then 429 with Retry-After until the window ends") { routes =>
    for {
      tried <- (1 to 10).toVector.traverse(_ => routes.login("alice", "a wrong password").map(_._1.status))
      _ = assertEquals(tried.distinct, Vector(401))
      _ = routes.clock.advance(20.seconds)
      limited <- routes.login("alice", Accounts.password("alice")).map(_._1)
      _ = assertEquals((limited.status, limited.header("Retry-After"), limited.json.hcursor.downField("error").get[String]("code").toOption),
        (429, Some("40"), Some("rate-limited")))
      _ = routes.clock.advance(40.seconds)
      (admitted, cookie) <- routes.login("alice", Accounts.password("alice"))
      _ = assertEquals((admitted.status, cookie.nonEmpty), (200, true))
    } yield ()
  }

  // ---- what ends a credential, and what changes an account ----

  /** A pull of `token`'s session that waits, started once it waits. */
  private def waiting(routes: Routes, token: String, session: String, after: Int): IO[cats.effect.FiberIO[Reply]] =
    routes.pull(token, session, after = after, waitMs = 20000, room = Main).start.flatTap { pull =>
      IO.race(pull.joinWithNever, eventually("the pull waits")(routes.world.signals.subscribers(Main).map(_ == 1))).map {
        case Left(reply) => fail(s"the pull ended without waiting: ${reply.status} ${reply.body}")
        case Right(_) => ()
      }
    }

  check("a credential that ends while its pull waits gets 401 and no message at the next wake: a revoked issued token, a configured token removed by a reload") { routes =>
    for {
      alice <- routes.session("alice")
      (id, secret) <- issue(routes, alice)
      _ <- routes.attach(secret, "pi:i1", "issued", room = Main).map(ok)
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = Main).map(ok)
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = Main).map(ok)
      _ <- routes.post(Accounts.Bob, "pi:b1", "first", room = Main).map(ok)
      pending <- waiting(routes, secret, "pi:i1", after = 1)
      _ <- revoke(routes, alice, id)
      _ <- routes.post(Accounts.Bob, "pi:b1", "kestrel after the revocation", room = Main).map(ok)
      revoked <- pending.joinWithNever
      _ = assertEquals((revoked.status, revoked.failure.code), (401, "unauthorized"))
      _ = assert(!revoked.body.contains("kestrel"))
      configured <- waiting(routes, Accounts.Alice, "pi:a1", after = 2)
      _ <- reloaded(routes, changed("alice")(_.copy(tokens = Vector.empty)))
      _ <- routes.post(Accounts.Bob, "pi:b1", "kestrel after the removal", room = Main).map(ok)
      removed <- configured.joinWithNever
      _ = assertEquals((removed.status, removed.failure.code), (401, "unauthorized"))
    } yield ()
  }

  check("a pull whose account is disabled while it waits gets 401 at its deadline, on the service's clock") { routes =>
    for {
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = Main).map(ok)
      _ <- routes.post(Accounts.Bob, "pi:b1", "first", room = Main).map(ok)
      pending <- waiting(routes, Accounts.Bob, "pi:b1", after = 1)
      _ <- reloaded(routes, changed("bob")(_.copy(enabled = false)))
      start <- routes.world.time.now
      _ <- eventually("the deadline waits")(routes.world.time.sleepers.map(_.exists(!_.isBefore(start))))
      _ <- routes.world.time.advance(20.seconds)
      reply <- pending.joinWithNever
      _ = assertEquals((reply.status, reply.failure.code), (401, "unauthorized"))
    } yield ()
  }

  /** A socket of `session` registered on the hub as the live route registers it, with the route's standing. */
  private def socket(routes: Routes, session: Session): Resource[IO, LiveSocket] = {
    val upgrade = routes.asBrowser(routes.request(Method.GET, "/api/v1/live", None, None), session)
    Resource.eval(routes.accounts.callers.admit(upgrade, Admission.Live)).flatMap { admitted =>
      routes.hub.register(admitted.caller, Http.standing(routes.accounts.callers, upgrade, admitted))
    }.evalMap(_.fold(IO.raiseError[LiveSocket](new AssertionError("the socket was refused")))(IO.pure))
  }
  /** The frames the socket owes now. */
  private def drain(socket: LiveSocket): IO[Vector[WebSocketFrame]] = socket.take.flatMap(_.fold(IO.pure(Vector.empty[WebSocketFrame]))(f => drain(socket).map(f +: _)))
  private def closed(frames: Vector[WebSocketFrame]): Option[Int] = frames.collectFirst { case WebSocketFrame.Close(data) => ((data(0) & 0xff) << 8) | (data(1) & 0xff) }
  private def rooms(frames: Vector[WebSocketFrame]): Boolean = frames.exists { case text: WebSocketFrame.Text => text.str.contains("\"kind\":\"rooms\""); case _ => false }

  check("live sockets: a sign-out, a replacing sign-in and a disabled account close the session's sockets with 4401 at once; others stay") { routes =>
    for {
      alice <- routes.session("alice")
      bob <- routes.session("bob")
      root <- routes.session("root")
      _ <- (socket(routes, alice), socket(routes, bob), socket(routes, root), socket(routes, alice)).tupled.use { (a, b, r, other) =>
        for {
          _ <- List(a, b, r, other).traverse_(drain)
          _ <- routes.signOut(alice).map(ok)
          frames <- (drain(a), drain(other), drain(b)).tupled
          _ = assertEquals((closed(frames._1), closed(frames._2), closed(frames._3)), (Some(LiveHub.SignedOut), Some(LiveHub.SignedOut), None))
          replaced <- routes.login("bob", Accounts.password("bob"), Some(bob.cookie))
          _ = assertEquals(replaced._1.status, 200)
          _ <- drain(b).map(f => assertEquals(closed(f), Some(LiveHub.SignedOut)))
          _ <- reloaded(routes, changed("root")(_.copy(enabled = false)))
          _ <- drain(r).map(f => assertEquals(closed(f), Some(LiveHub.SignedOut)))
        } yield ()
      }
    } yield ()
  }

  check("live sockets: a demotion by a reload loses the administrator's view at once (rooms, no hint of a room it no longer reads); a promotion gains it") { routes =>
    for {
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "elsewhere").map(ok)
      root <- routes.session("root")
      _ <- socket(routes, root).use { r =>
        for {
          _ <- drain(r)
          _ <- routes.post(Accounts.Bob, "pi:b1", "seen by an administrator", room = "elsewhere").map(ok)
          _ <- eventually("every commit was offered")(routes.world.commits.settled)
          hinted <- drain(r)
          _ = assert(hinted.exists { case t: WebSocketFrame.Text => t.str.contains("\"room\":\"elsewhere\""); case _ => false }, hinted)
          _ <- reloaded(routes, changed("root")(_.copy(admin = false)))
          demoted <- drain(r)
          _ = assert(rooms(demoted) && closed(demoted).isEmpty, demoted)
          who <- routes.browserGet("/api/v1/whoami", "root").map(_.as(api.Identity.codecJson))
          _ = assertEquals(who.admin, false)
          _ <- routes.post(Accounts.Bob, "pi:b1", "no longer read by root", room = "elsewhere").map(ok)
          _ <- eventually("every commit was offered")(routes.world.commits.settled)
          after <- drain(r)
          _ = assert(!after.exists { case t: WebSocketFrame.Text => t.str.contains("elsewhere"); case _ => false }, after)
          _ <- reloaded(routes, Accounts.users)
          promoted <- drain(r)
          _ = assert(rooms(promoted), promoted)
        } yield ()
      }
    } yield ()
  }

  check("a reload is published as it is installed: a user it removes is refused on every credential; a reload that fails refuses every request until repaired") { routes =>
    val remaining = Accounts.users.filterNot(_.id == "alice")
    val broken = remaining.map(user => if (user.id == "bob") user.copy(tokens = Vector(DeclaredTokenConfig("bob", "/nonexistent/blabber-digest.sha256"))) else user)
    for {
      alice <- routes.session("alice")
      _ <- reloaded(routes, remaining)
      token <- routes.get("/api/v1/whoami", Some(Accounts.Alice))
      session <- routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), alice))
      _ = assertEquals((token.status, session.status), (401, 401))
      bob <- routes.session("bob")
      failed <- routes.reload(Accounts.config(broken))
      _ = assert(failed.isLeft)
      refused <- List(routes.get("/api/v1/whoami", Some(Accounts.Ci)), routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), bob))).sequence
      _ = refused.foreach(reply => assertEquals((reply.status, reply.failure.code), (503, "unavailable")))
      plane <- routes.login("root", Accounts.password("root"))
      _ = assertEquals((plane._1.status, plane._1.header("Retry-After").nonEmpty, plane._2), (503, true, None))
      _ <- reloaded(routes, remaining)
      repaired <- List(routes.get("/api/v1/whoami", Some(Accounts.Ci)), routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), bob))).sequence
      _ = assertEquals(repaired.map(_.status), List(200, 200))
    } yield ()
  }

  check("the account plane under /api/account/v1: the account read renews the cookie and names the actor; a bearer token is unauthorized there; the indexing preference is Blabber's") { routes =>
    for {
      alice <- routes.session("alice")
      read <- routes.account(Method.GET, "", Some(alice.cookie), None)
      _ = assertEquals(read.status, 200, read.body)
      _ = assertEquals(read.json.hcursor.downField("user").get[String]("actor").toOption, Some(alice.actor))
      _ = assert(read.all("Set-Cookie").exists(_.startsWith(Routes.Cookie + "=")), read.all("Set-Cookie"))
      withToken <- routes.account(Method.GET, "", None, None, "Authorization" -> s"Bearer ${Accounts.Alice}")
      _ = assertEquals(withToken.status, 401)
      indexing <- routes.account(Method.GET, "/indexing", Some(alice.cookie), None)
      _ = assertEquals(indexing.status, 200, indexing.body)
      _ = assertEquals(indexing.json.hcursor.get[Boolean]("enabled").toOption, Some(true))
      // The example's policy: a person can neither opt in nor out.
      optOut <- acting(routes, alice, Method.POST, "/indexing", Some(Json.obj("choice" -> Json.fromString("disabled"))))
      _ = assertEquals(optOut.status, 403, optOut.body)
      // A domain route renews a browser session's cookie on its answer.
      rooms <- routes.browserGet("/api/v1/rooms", "alice")
      _ = assert(rooms.all("Set-Cookie").exists(_.startsWith(alice.cookie + ";")), rooms.all("Set-Cookie"))
    } yield ()
  }
}

final class MemoryAccountsSuite extends AccountsContract(MemoryAccountsWorld)
final class PostgresAccountsSuite extends AccountsContract(PostgresAccountsWorld)
