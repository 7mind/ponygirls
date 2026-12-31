package blabber.http

import blabber.api
import blabber.auth.AuthConfig
import blabber.domain.{Caller, LiveLimits}
import blabber.storage.ChatStore
import blabber.support.{BatchingPullStore, ChatSuite, Fixtures, HookedStore, PostgresAdapter, RawFrame, RawWebSocket, SearchSetup}
import com.comcast.ip4s.{Host, Port}
import fs2.io.net.Network
import org.http4s.ember.server.EmberServerBuilder
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import io.circe.Json
import org.http4s.{Header, Method, Request}
import org.http4s.websocket.WebSocketFrame
import org.typelevel.ci.CIString
import ponygirls.auth.{Totp, UnitsOpen}
import ponygirls.auth.boundary.{DeclaredIdentityConfig, DeclaredTokenConfig, DeclaredUserConfig, IdentityConfig, ProviderConfig, RuleConfig, SignInConfig}
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.*
import scala.util.Using

/** The routes of a test with what it observes: the store's barriers (`hooks`), and everything of the account system a
  * refused request could have written (`accountRows`, as the backend can show it). */
final class AccountsFixture(val routes: Routes, val hooks: HookedStore, val accountRows: IO[String])

/** Where the routes keep their chat and their accounts: the in-memory store and the shared module's in-memory account
  * store, or one owned PostgreSQL database for both (the shared tables, Blabber's installation of declared ids, the
  * caller's check on the chat transaction's connection). */
trait AccountsWorld {
  def label: String
  /** How long one case on this leg may run (owner decision Q297). */
  def bound: scala.concurrent.duration.FiniteDuration = blabber.support.ChatSuite.Bound
  /** The cases of the contract for which this leg declares a bound of their own, each under the contract's name of the
    * case (owner decision Q327): none, unless the leg states one with its cost beside it. */
  def bounds: Map[String, scala.concurrent.duration.FiniteDuration] = Map.empty
  def fixture(live: LiveLimits, told: Boolean): Resource[IO, AccountsFixture]
}
/** The in-memory chat store and the shared module's in-memory account store. `store`: the chat store the routes get,
  * over the in-memory store with the barriers; `hooks`: those barriers. */
class MemoryAccounts[S <: ChatStore](val label: String, store: HookedStore => S, hooked: S => HookedStore) extends AccountsWorld {
  def fixture(live: LiveLimits, told: Boolean): Resource[IO, AccountsFixture] =
    Routes.over(Fixtures.limits, chat => store(new HookedStore(chat)), live, Backend.memory, told, SearchSetup.lexical, None)
      .evalMap { (routes, built) =>
      val hooks = hooked(built)
      // The in-memory account store shows its rows through the account plane only: Alice's and Root's tokens (revoked
      // ones included) and Alice's indexing preference, read by sessions of their own.
      (routes.signIn("alice"), routes.signIn("root")).tupled.map { (alice, root) =>
        val read = (session: Session) => List(routes.account(Method.GET, "", Some(session.cookie), None), routes.account(Method.GET, "/indexing", Some(session.cookie), None))
          .sequence.map(_.map(reply => s"${reply.status} ${reply.json.hcursor.downField("tokens").focus.getOrElse(reply.json)}").mkString(" "))
        new AccountsFixture(routes, hooks, (read(alice), read(root)).mapN(_ + _))
      }
    }
}
object MemoryAccountsWorld extends MemoryAccounts[HookedStore]("memory", identity, identity)
/** The store with the barriers behind a store that writes the acknowledgements of pulls later, in steps: its reads
  * and its steps pass the barriers. */
object BatchingAccountsWorld extends MemoryAccounts[BatchingPullStore[HookedStore]]("batching", BatchingPullStore.over, _.inner)
object PostgresAccountsWorld extends AccountsWorld {
  val label = "postgres"
  /** Every row of the shared account tables, as text. */
  private def rows(database: JdbcDatabase): IO[String] = database.transaction { c =>
    Vector("ponygirls_account_users", "ponygirls_account_sessions", "ponygirls_account_tokens", "ponygirls_indexing_preferences", "ponygirls_imperative_users",
      "ponygirls_imperative_enrollments")
      .map(table => Using.resource(c.prepareStatement(s"SELECT coalesce(string_agg(t::text, '|' ORDER BY t::text), '') FROM $table t")) { statement =>
        Using.resource(statement.executeQuery())(result => { result.next(); table + ":" + result.getString(1) })
      }).mkString("\n")
  }
  def fixture(live: LiveLimits, told: Boolean): Resource[IO, AccountsFixture] = PostgresAdapter.database(PostgresAdapter.config).flatMap { database =>
    Routes.over(Fixtures.limits, chat => new HookedStore(chat), live, Backend.postgres(database), told, SearchSetup.lexical, None)
      .map((routes, hooks) => new AccountsFixture(routes, hooks, rows(database)))
  }
}

/** One owned ClickHouse database for the chat rows and the accounts: the account adapter's rows, Blabber's record of
  * declared ids in the installing unit, the caller judged from the account rows of the chat unit's view. */
object ClickHouseAccountsWorld extends AccountsWorld {
  val label = "clickhouse"
  override val bound: scala.concurrent.duration.FiniteDuration = blabber.support.ClickHouseAdapter.bound
  /** The bound of the contract's table of every route against every kind of caller ([[AccountsContract.RouteTable]])
    * on this leg, and of no other case and no other leg. Owner decision Q327 (2026-12-02): "This one case gets a
    * declared bound of 15 minutes on the ClickHouse leg, stated beside it with this table; every other case of the leg
    * keeps Q297's 5 minutes. The README says it is to be measured again after S2-B4 and the bound brought back if the
    * case then fits."
    *
    * The case is 476 requests over a real listener, each with a reading of the whole chat and of the account rows
    * before and after: about 50 statements a request on this store, where the same suite on PostgreSQL is under a
    * minute in all. What it took, against the leg's five minutes (300 s) before this value:
    *
    * {{{
    * where run                                                   the fixture's read of the account rows   load of the host                   seconds
    * the lane on the host                                        a statement a kind (before the change)   53 to 58                           238
    * the lane on the host                                        a statement a kind (before the change)   58 at its start, 70 to 140 during  289
    * the check blabber-clickhouse-jvm in the sandbox, 1st build  a statement a kind (before the change)   46 at its start, 100 to 230 during 301: beyond 300, the check failed
    * the suite alone on the host                                 one statement (after the change)         42 to 56                           200
    * the check blabber-clickhouse-jvm in the sandbox, 2nd build  one statement (after the change)         62 at its start, up to 284 during  204
    * }}}
    *
    * To be measured again after the slice that reads in few statements (S2-B4), and brought back to the leg's bound
    * if the case then fits it (`blabber/README.md`, "The storage on ClickHouse"). */
  val RouteTableBound: scala.concurrent.duration.FiniteDuration = 15.minutes
  override val bounds: Map[String, scala.concurrent.duration.FiniteDuration] = Map(AccountsContract.RouteTable -> RouteTableBound)
  def fixture(live: LiveLimits, told: Boolean): Resource[IO, AccountsFixture] = blabber.support.ClickHouseAdapter.database.flatMap { database =>
    blabber.support.ClickHouseAdapter.engine(database).flatMap { engine =>
      Routes.over(Fixtures.limits, chat => new HookedStore(chat), live, blabber.support.ClickHouseAdapter.backend(engine), told, SearchSetup.lexical, None)
        .map((routes, hooks) => new AccountsFixture(routes, hooks, blabber.support.ClickHouseAdapter.accountRows(engine)))
    }
  }
}

/** Accounts in the server (unit U8) over HTTP, written once and run on both account stores: every route, the live
  * upgrade and the account plane's routes against every kind of caller, the administrator's power on a browser session
  * only, bearer secrets refused as passwords, the login guard's `Retry-After`, and what a revocation, a sign-out, a
  * replacing sign-in, a disabled account, a demotion and a reload end or change, for a request the route has checked
  * and the store's transaction has yet to judge, for waiting pulls and for live sockets, on the controlled clock and
  * behind barriers, never by polling. No assertion shows a body, a cookie or a credential: replies print their status
  * only, and the clues are fixed text, routes and codes. */
abstract class AccountsContract(world: AccountsWorld) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = world.bound
  /** A case that the leg declares a bound for has that bound (owner decision Q327): the test whose name is that case's
    * with this leg's label, and no other. Every other case has the leg's. */
  override protected def boundOf(name: String): scala.concurrent.duration.FiniteDuration =
    world.bounds.collectFirst { case (declared, own) if name == s"$declared [${world.label}]" => own }.getOrElse(world.bound)
  private def check(name: String, told: Boolean = true)(body: AccountsFixture => IO[Unit]): Unit =
    test(s"$name [${world.label}]") { run(world.fixture(Fixtures.live, told).use(body)) }
  /** The reply of `what` is 200; on failure its status and code, nothing else. */
  private def ok(what: String)(reply: Reply): Reply = { assert(reply.status == 200, s"$what: ${reply.status} ${reply.code}"); reply }

  /** A browser's request of the account plane with the session's cookie and actor. */
  private def acting(routes: Routes, session: Session, method: Method, path: String, body: Option[Json]): IO[Reply] =
    routes.account(method, path, Some(session.cookie), body, Routes.ActorHeader -> session.actor)
  /** A token issued in the dashboard to `session`'s account: its id and its secret. */
  private def issue(routes: Routes, session: Session): IO[(String, String)] =
    acting(routes, session, Method.POST, "/tokens", Some(Json.obj("name" -> Json.fromString("laptop"), "scopes" -> Json.arr(Json.fromString("api"))))).map { reply =>
      val issued = ok("token issue")(reply).json.hcursor
      (issued.downField("token").get[String]("id").fold(_ => fail("an issued token without an id"), identity),
        issued.get[String]("secret").fold(_ => fail("an issued token without a secret"), identity))
    }
  private def revoke(routes: Routes, session: Session, id: String): IO[Unit] =
    acting(routes, session, Method.POST, s"/tokens/$id/revoke", Some(Json.obj())).map(ok("token revocation")).void
  private def reloaded(routes: Routes, users: Vector[DeclaredUserConfig]): IO[Unit] = reloaded(routes, Accounts.config(users))
  private def reloaded(routes: Routes, config: AuthConfig): IO[Unit] =
    routes.reload(config).map(result => assert(result.isRight, s"a reload refused: ${result.left.toOption.map(_.getClass.getSimpleName)}"))
  private def changed(id: String)(change: DeclaredUserConfig => DeclaredUserConfig): Vector[DeclaredUserConfig] =
    Accounts.users.map(user => if (user.id == id) change(user) else user)

  // ---- every route against every kind of caller ----

  /** A route of the table. `plane`: an account-plane route (the shared protocol's bodies). */
  private final case class Route(name: String, method: Method, path: String, body: Option[String], served: Served, plane: Boolean = false)
  private def post[A](name: String, codec: baboon.runtime.shared.BaboonJsonCodec[A], value: A, served: Served): Route =
    Route(name, Method.POST, "/api/v1/" + name.takeWhile(_ != ' '), Some(Wire.encode(codec, value).noSpaces), served)
  private def plane(name: String, method: Method, path: String, body: Option[String]): Route =
    Route(name, method, "/api/account/v1" + path, body, Served.BrowserSession, plane = true)
  private val Main = "r-main"
  private val Live = "live upgrade"
  private val Override = "account indexing override"
  private val AdminIndexing = "account indexing users"
  private val TokenRevoke = "account token revoke"
  private val Logout = "account logout"
  /** The imperative routes, with the master switch off as configured: present in the protocol, `not-found` here. */
  private val Imperative = Set("account imperative profile", "account imperative users", "account imperative invitation")
  /** In the order they are sent to each caller: a person joins before it says, marks and leaves. */
  private def table(tag: String): Vector[Route] = Vector(
    Route("whoami", Method.GET, "/api/v1/whoami", None, Served.Either),
    Route("rooms", Method.GET, "/api/v1/rooms", None, Served.Either),
    Route("capabilities", Method.GET, "/api/v1/capabilities", None, Served.Either),
    Route(Live, Method.GET, "/api/v1/live", None, Served.BrowserSession),
    post("attach", api.AttachRequest.codecJson, api.AttachRequest("r-attach", "pi:a5", Routes.agent("pi:a5"), "five", "", api.Accept.Room, None), Served.Bearer),
    post("post", api.PostRequest.codecJson, api.PostRequest(Main, "pi:a1", Nil, s"posted by $tag", None, s"post-$tag"), Served.Bearer),
    post("pull", api.PullRequest.codecJson, api.PullRequest(Main, "pi:a1", 0, 10, 0, api.Activity.Busy), Served.Bearer),
    post("detach by session key", api.DetachRequest.codecJson, api.DetachRequest("r-detach", Some("pi:a3"), None), Served.Either),
    post("detach by handle", api.DetachRequest.codecJson, api.DetachRequest(Main, None, Some("alice/spare")), Served.Either),
    post("history", api.HistoryRequest.codecJson, api.HistoryRequest(Main, None, None, 10, false), Served.Either),
    post("roster", api.RosterRequest.codecJson, api.RosterRequest(Main), Served.Either),
    post("search", api.SearchRequest.codecJson, api.SearchRequest("kestrel", api.SearchMode.Lexical, Some(Main), None, None, false, false, 0, 10), Served.Either),
    post("join", api.JoinRequest.codecJson, api.JoinRequest(Main, "", None), Served.BrowserSession),
    post("say", api.SayRequest.codecJson, api.SayRequest(Main, Nil, s"said by $tag", None, s"say-$tag"), Served.BrowserSession),
    post("read-mark", api.MarkReadRequest.codecJson, api.MarkReadRequest(Main, 1), Served.BrowserSession),
    post("leave", api.LeaveRequest.codecJson, api.LeaveRequest(Main), Served.BrowserSession),
    post("archive", api.ArchiveRequest.codecJson, api.ArchiveRequest("r-archive", false), Served.BrowserSession),
    plane("account read", Method.GET, "", None),
    plane("account indexing read", Method.GET, "/indexing", None),
    plane("account token issue", Method.POST, "/tokens", Some("""{"name":"table","scopes":["api"]}""")),
    plane("account indexing choice", Method.POST, "/indexing", Some("""{"choice":"disabled"}""")),
    plane(AdminIndexing, Method.GET, "/admin/indexing", None),
    plane(Override, Method.POST, "/admin/indexing", Some(Json.obj("userId" -> Json.fromString("bob"), "override" -> Json.fromString("disabled"),
      "currentPassword" -> Json.fromString(Accounts.password("root"))).noSpaces)),
    plane("account imperative profile", Method.GET, "/profile", None),
    plane("account imperative users", Method.GET, "/admin/users", None),
    plane("account imperative invitation", Method.POST, "/admin/enrollments", Some("{}")))
  /** The routes that end or change the caller's own credentials, sent to each kind of caller with sessions of its own:
    * the revocation of a token of Alice's (`token`), then the sign-out. */
  private def lifetime(token: String): Vector[Route] = Vector(
    plane(TokenRevoke, Method.POST, s"/tokens/$token/revoke", Some("{}")),
    plane(Logout, Method.POST, "/logout", Some("{}")))

  /** What a route answers a caller: a refusal (its status, code and reason), a request served, a live socket opened
    * (for a browser session: it answers a ping and closes with 1000 after the client's close; its 101 renews the
    * cookie), or a live socket of a request without a valid credential (switched, closed at once with 4401, no cookie). */
  private enum Expect {
    case Refused(status: Int, code: String, reason: Option[String])
    case Answered
    case Opened
    case SignedOut
  }
  import Expect.*
  private val Unauthorized = Refused(401, "unauthorized", None)
  private val Forbidden = Refused(403, "forbidden", None)
  private val NotFound = Refused(404, "not-found", None)
  private val Invalid = Refused(400, "invalid", None)
  private val Mismatch = Refused(409, "conflict", Some("actor-mismatch"))

  /** A kind of caller: how it presents itself, and what each route answers it. `browserTransport`: it carries the
    * service's `Origin` to the service's `Host` (the account plane's envelope, which the plane checks first). */
  private final case class Kind(label: String, present: Request[IO] => Request[IO], answer: Route => Expect, browserTransport: Boolean)
  private def header(name: String, value: String): Request[IO] => Request[IO] = _.putHeaders(Header.Raw(CIString(name), value))
  private def bearer(token: String): Request[IO] => Request[IO] = header("Authorization", "Bearer " + token)
  /** A browser's request: its cookie, its `Origin` (none: the request carries none) and its tab's actor. */
  private def browser(session: Session, origin: Option[String], actor: Option[String]): Request[IO] => Request[IO] = request =>
    (header("Cookie", session.cookie) andThen origin.fold((r: Request[IO]) => r.removeHeader(CIString("Origin")))(header("Origin", _)) andThen
      actor.fold(identity[Request[IO]])(header(Routes.ActorHeader, _)))(request)
  /** A caller without a browser's `Origin` on the account plane: the plane wants the same-origin proof before it looks at
    * any credential (`OriginPolicy.accountTransport`), so it refuses with `forbidden`. */
  private def planeWithoutOrigin(route: Route)(otherwise: Expect): Expect = if (route.plane) Forbidden else otherwise
  /** The imperative routes with the switch off: after the plane's envelope, `not-found` whoever asks. */
  private def imperativeOff(browserTransport: Boolean)(otherwise: Route => Expect)(route: Route): Expect =
    if (Imperative(route.name)) { if (browserTransport) NotFound else Forbidden } else otherwise(route)
  /** Without a valid credential: the live route opens and closes with 4401, every other route refuses; `origin`: the
    * request carries the browser's Origin (else the account plane refuses it first). */
  private def nobody(origin: Boolean)(route: Route): Expect =
    if (route.name == Live) SignedOut else if (origin) Unauthorized else planeWithoutOrigin(route)(Unauthorized)
  /** A bearer token of an enabled account (without an Origin, as an agent's client sends it). The live route is a browser's. */
  private def asToken(route: Route): Expect =
    planeWithoutOrigin(route)(if (route.served == Served.BrowserSession) Forbidden else Answered)
  /** An administrator's account's token is an ordinary token of an account that is no member of the room: its session
    * key names no participant, the handle is another account's, the room answers as if absent. */
  private def asAdministratorToken(route: Route): Expect = route.name match {
    case "post" | "pull" | "detach by handle" => Forbidden
    case "detach by session key" | "history" | "roster" | "search" => NotFound
    case _ => asToken(route)
  }
  /** A person's browser session; an administrator's. Under the example's policy a person cannot choose its indexing, and
    * the administrators' indexing routes are an administrator's. A person revokes its own token; an administrator's
    * session finds no token of that id among its own. */
  private def asPerson(route: Route): Expect = route.name match {
    case Live => Opened
    case "account indexing choice" | "archive" | "detach by session key" | AdminIndexing | Override => Forbidden
    case _ => if (route.served == Served.Bearer) Forbidden else Answered
  }
  private def asAdministrator(route: Route): Expect = route.name match {
    case "archive" | AdminIndexing | Override => Answered
    case TokenRevoke => NotFound
    case _ => asPerson(route)
  }
  /** The actor rule follows the kind of credential: a bearer route refuses the browser first; `whoami`, the socket and
    * the plane's reads need no actor. */
  private def actorRule(route: Route, refusal: Expect): Expect = route.name match {
    case "whoami" | Live | "account read" | "account indexing read" | AdminIndexing => asPerson(route)
    case _ if route.served == Served.Bearer => Forbidden
    // The account protocol's refusal of another owner's actor is its conflict, which carries no reason.
    case _ if route.plane => refusal match {
      case Refused(status, code, _) => Refused(status, code, None)
      case other => other
    }
    case _ => refusal
  }
  /** Another host or origin: refused by the transport rule wherever it is applied. */
  private def transport(route: Route): Expect = Forbidden
  /** A browser request without an Origin: a write lacks the same-origin proof; the plane wants the proof for reads too;
    * the socket needs exactly one Origin. */
  private def withoutOrigin(route: Route): Expect =
    if (route.method == Method.POST || route.plane || route.name == Live) Forbidden else asPerson(route)

  /** The credentials the kinds of caller present: Alice's, Root's and Bob's sessions, an ended session of Alice's and a
    * revoked token of hers. */
  private final case class Presented(alice: Session, root: Session, bob: Session, ended: Session, revokedSecret: String)
  private def presented(routes: Routes): IO[Presented] = for {
    alice <- routes.signIn("alice")
    root <- routes.signIn("root")
    bob <- routes.signIn("bob")
    ended <- routes.signIn("alice")
    _ <- routes.signOut(ended).map(ok("sign-out"))
    (revokedId, revokedSecret) <- issue(routes, alice)
    _ <- revoke(routes, alice, revokedId)
  } yield Presented(alice, root, bob, ended, revokedSecret)
  private def kinds(p: Presented): Vector[Kind] = {
    val lower = (token: String) => header("Authorization", "bearer " + token)
    def kind(label: String, present: Request[IO] => Request[IO], answer: Route => Expect, browserTransport: Boolean): Kind =
      Kind(label, present, imperativeOff(browserTransport)(answer), browserTransport)
    Vector(
      kind("no credential", identity, nobody(origin = false), false),
      kind("an unknown token", bearer(Accounts.Unknown), nobody(origin = false), false),
      kind("a bearer token", bearer(Accounts.Alice), asToken, false),
      kind("a bearer token, the scheme in lower case (R49)", lower(Accounts.Alice), asToken, false),
      kind("an administrator's bearer token", bearer(Accounts.Root), asAdministratorToken, false),
      kind("a person's browser session", browser(p.alice, Some(Accounts.Origin), Some(p.alice.actor)), asPerson, true),
      kind("an administrator's browser session", browser(p.root, Some(Accounts.Origin), Some(p.root.actor)), asAdministrator, true),
      kind("an ended browser session", browser(p.ended, Some(Accounts.Origin), Some(p.ended.actor)), nobody(origin = true), true),
      kind("a revoked token", bearer(p.revokedSecret), nobody(origin = false), false),
      kind("a disabled account's token", bearer(Accounts.Mallory), nobody(origin = false), false),
      // The plane refuses two credentials before it looks its route up: the imperative routes too are `unauthorized`.
      Kind("a token and a session at once (R50)", bearer(Accounts.Alice) andThen browser(p.alice, Some(Accounts.Origin), Some(p.alice.actor)), nobody(origin = true), true),
      kind("a token to another host", bearer(Accounts.Alice) andThen header("Host", "other.test"), transport, false),
      kind("a session to another host", browser(p.alice, Some(Accounts.Origin), Some(p.alice.actor)) andThen header("Host", "other.test"), transport, false),
      kind("a session from another origin", browser(p.alice, Some("http://evil.test"), Some(p.alice.actor)), transport, false),
      kind("a session's request without an origin", browser(p.alice, None, Some(p.alice.actor)), withoutOrigin, false),
      kind("a session without its actor", browser(p.alice, Some(Accounts.Origin), None), actorRule(_, Invalid), true),
      kind("a session with another account's actor", browser(p.alice, Some(Accounts.Origin), Some(p.bob.actor)), actorRule(_, Mismatch), true))
  }

  /** A reader of every message of every room. */
  private val Everything = blabber.domain.Reader("root", anyRoom = true, othersDirect = true)
  /** Everything of the chat a request could change: every room with its every participant as stored (state, activity,
    * acknowledgement or read mark, last sight, report time) and its messages. */
  private def chat(f: AccountsFixture): IO[String] =
    f.routes.world.store.transaction { t =>
      t.roomIds.map(id => s"${t.room(id)} ${t.participants(id).map(p => p.copy(agent = None))} ${t.history(id, Everything, blabber.storage.HistoryPage.Newest, 1000)}")
        .mkString("\n")
    }
  /** Everything a request could change: the chat and the account system's rows. */
  private def snapshot(f: AccountsFixture): IO[String] = chat(f).flatMap(chat => f.accountRows.map(chat + "\n" + _))

  /** One cell: `route` sent as `kind` presents it, with the state before and after (a live socket driven to its end
    * first); the expectation, what was got, and whether the state is unchanged. */
  private final case class Cell(kind: String, route: String, expected: Expect, got: Either[String, Expect], reply: Option[Reply], unchanged: Boolean)
  private def cell(f: AccountsFixture, port: Int, kind: Kind, route: Route): IO[Cell] = {
    val routes = f.routes
    val request = route.name match {
      case Live => kind.present(routes.liveRequest)
      case _ if route.plane =>
        val base = org.http4s.Request[IO](route.method, org.http4s.Uri.unsafeFromString(route.path)).putHeaders(Header.Raw(CIString("Host"), Accounts.Host))
        kind.present(route.body.fold(base)(text => base.withEntity(text).putHeaders(Header.Raw(CIString("Content-Type"), "application/json"))))
      case _ => kind.present(routes.request(route.method, route.path, None, route.body))
    }
    def refusal(reply: Reply): Expect =
      if (reply.status == 200) Answered
      else Refused(reply.status, reply.code.getOrElse("(no code)"),
        io.circe.parser.parse(reply.body).toOption.flatMap(_.hcursor.get[Option[String]]("reason").toOption.flatten))
    for {
      // Nothing committed earlier is still to be offered to a socket this cell opens.
      _ <- routes.world.commits.whenSettled
      before <- snapshot(f)
      got <- if (route.name == Live) live(port, request) else routes.send(request).map(reply => (Right(refusal(reply)), Some(reply)))
      after <- snapshot(f)
    } yield Cell(kind.label, route.name, kind.answer(route), got._1, got._2, before == after)
  }
  /** The live route over the listener, as a browser drives a socket: a ping, and once the server sent its first frame
    * the client's close unless that frame was a close; then the server's end of the connection (the socket released).
    * The frames the server sent, each as its kind (a text frame's `kind`) or its close code, and whether the 101 set the
    * cookie. */
  private def live(port: Int, request: Request[IO]): IO[(Either[String, Expect], Option[Reply])] = {
    val host = request.headers.get(CIString("Host")).map(_.head.value).getOrElse(Accounts.Host)
    val headers = request.headers.headers.filter(_.name != CIString("Host")).map(h => h.name.toString -> h.value).toVector
    val key = request.headers.get(CIString("Sec-WebSocket-Key")).map(_.head.value).getOrElse(fail("no Sec-WebSocket-Key"))
    def shown(frame: RawFrame): String =
      if (frame.opcode == RawFrame.Close) frame.closeCode.toString
      else if (frame.opcode == RawFrame.Text) io.circe.parser.parse(frame.text).toOption.flatMap(_.hcursor.get[String]("kind").toOption).getOrElse("text")
      else s"opcode ${frame.opcode}"
    val closing = Array[Byte](0x03, 0xe8.toByte)
    RawWebSocket.open(port, host, "/api/v1/live", key, headers).flatMap {
      case Left(refused) => IO.pure((Right(refused.code.fold[Expect](Refused(refused.status, "(no code)", None))((code, reason) => Refused(refused.status, code, reason))), None))
      case Right(socket) =>
        val exchange = for {
          _ <- socket.text("""{"kind":"ping","nonce":"n","clientTs":1,"serverTs":null,"room":null,"head":null}""")
          first <- socket.frame
          second <- if (first.opcode == RawFrame.Close) IO.pure(Vector.empty) else socket.send(RawFrame.Close, closing, fin = true) *> socket.frame.map(Vector(_))
          // The client answers a close it did not start; then the server ends the connection.
          _ <- IO.whenA(first.opcode == RawFrame.Close)(socket.send(RawFrame.Close, first.payload.take(2), fin = true))
          ended <- socket.ended
        } yield ((first +: second).map(shown), ended)
        exchange.guarantee(socket.close).map { case (frames, ended) =>
          val got = (frames, socket.renewed, ended) match {
            case (Vector("pong", "1000"), true, true) => Right(Opened)
            case (Vector("4401"), false, true) => Right(SignedOut)
            case (other, renewed, end) => Left(s"switched: ${other.mkString(",")}${if (renewed) ", renewed" else ""}${if (end) "" else ", not ended"}")
          }
          (got, None)
        }
    }
  }
  /** Every cell that is not as expected, or a refusal or a socket that wrote; only labels, statuses, codes and kinds. */
  private def wrong(cells: Vector[Cell]): Vector[String] = cells.collect {
    case Cell(kind, route, expected, got, _, unchanged) if got != Right(expected) || (expected != Answered && !unchanged) =>
      s"$kind, $route: expected $expected, got ${got.fold(identity, _.toString)}${if (!unchanged) " (and it wrote)" else ""}"
  }

  check(AccountsContract.RouteTable) { f =>
    val routes = f.routes
    EmberServerBuilder.default[IO](using IO.asyncForIO, routes.connections.network(Network[IO])).withHost(Host.fromString("127.0.0.1").get)
      .withPort(Port.fromInt(0).get).withShutdownTimeout(1.second).withHttpWebSocketApp(routes.http.app).build.use { server =>
    val port = server.addressIp4s.port.value
    for {
      // The rooms the table's requests address, with what each served request needs.
      _ <- List(routes.attach(Accounts.Alice, "pi:a1", "api", room = Main), routes.attach(Accounts.Alice, "pi:a2", "spare", room = Main),
        routes.attach(Accounts.Alice, "pi:a3", "three", room = "r-detach"), routes.attach(Accounts.Alice, "pi:a4", "four", room = "r-archive"),
        routes.post(Accounts.Alice, "pi:a1", "kestrel notes", room = Main)).traverse_(_.map(ok("setup")))
      p <- presented(routes)
      _ = routes.clock.advance(1.minute)
      cells <- kinds(p).flatTraverse(kind => table(kind.label.filter(_.isLetter).take(24)).traverse(cell(f, port, kind, _)))
      _ = assertEquals(cells.size, 17 * 26)
      // The routes that end credentials, to each kind with credentials of its own, presented afresh (the sign-in guard's
      // window passes first): a token of Alice's to revoke, then the sign-out.
      ended <- kinds(p).indices.toVector.flatTraverse { i =>
        IO(routes.clock.advance(1.minute)) *> presented(routes).flatMap { fresh =>
          issue(routes, fresh.alice).flatMap { (token, _) => lifetime(token).traverse(cell(f, port, kinds(fresh)(i), _)) }
        }
      }
      _ = assertEquals(ended.size, 17 * 2)
      all = cells ++ ended
      _ = assert(wrong(all).isEmpty, wrong(all).mkString("\n"))
      // A refusal of /api/v1 is Blabber's Failure (with a reason only for another account's actor), of the plane the
      // shared protocol's error.
      _ = all.collect { case Cell(kind, route, Refused(_, _, _), _, Some(reply), _) => (kind, route, reply) }.foreach { (kind, route, reply) =>
        val members = reply.json.asObject.map(_.keys.toSet)
        assert(members == Some(if (route.startsWith("account")) Set("error") else Set("code", "message", "reason")), s"$kind, $route: the body's members")
      }
    } yield ()
    }
  }

  check("two credentials pass the transport rule first: to another host or from another origin they are forbidden, on the live route as on any other; otherwise signed out") { f =>
    val routes = f.routes
    for {
      alice <- routes.session("alice")
      two = (request: Request[IO]) => request.putHeaders(Header.Raw(CIString("Authorization"), "Bearer " + Accounts.Alice), Header.Raw(CIString("Cookie"), alice.cookie),
        Header.Raw(CIString(Routes.ActorHeader), alice.actor), Header.Raw(CIString("Origin"), Accounts.Origin))
      whoami = routes.request(Method.GET, "/api/v1/whoami", None, None)
      elsewhere = header("Host", "other.test")
      foreign = header("Origin", "http://evil.test")
      liveElsewhere <- routes.upgrade(elsewhere(two(routes.liveRequest)))
      liveForeign <- routes.upgrade(foreign(two(routes.liveRequest)))
      whoamiElsewhere <- routes.send(elsewhere(two(whoami)))
      whoamiForeign <- routes.send(foreign(two(whoami)))
      liveHere <- routes.upgrade(two(routes.liveRequest))
      whoamiHere <- routes.send(two(whoami))
      shown = (answer: Either[Reply, Unit]) => answer.fold(reply => (reply.status, reply.code), _ => (101, None))
      _ = assertEquals(Vector(shown(liveElsewhere), shown(liveForeign), shown(Left(whoamiElsewhere)), shown(Left(whoamiForeign))), Vector.fill(4)((403, Some("forbidden"))))
      _ = assertEquals((shown(liveHere), shown(Left(whoamiHere))), ((101, None), (401, Some("unauthorized"))))
    } yield ()
  }

  check("the administrator's power exists on a browser session only: the same account's bearer token reads and moderates as any member") { f =>
    val routes = f.routes
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = "private").map(ok("attach"))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "private").map(ok("attach"))
      _ <- routes.post(Accounts.Alice, "pi:a1", "kestrel between alice and bob", to = List("bob/reviewer"), room = "private").map(ok("post"))
      token <- routes.get("/api/v1/whoami", Some(Accounts.Root)).map(_.as(api.Identity.codecJson))
      session <- routes.browserGet("/api/v1/whoami", "root").map(_.as(api.Identity.codecJson))
      _ = assertEquals((token.admin, token.browser, session.admin, session.browser), (false, false, true, true))
      tokenRooms <- routes.get("/api/v1/rooms", Some(Accounts.Root)).map(_.as(api.RoomsResult.codecJson).rooms.map(_.room.id))
      sessionRooms <- routes.browserGet("/api/v1/rooms", "root").map(_.as(api.RoomsResult.codecJson).rooms.map(_.room.id))
      _ = assertEquals((tokenRooms, sessionRooms), (Nil, List("private")))
      history = api.HistoryRequest("private", None, None, 10, true)
      byToken <- routes.call("history", Accounts.Root, api.HistoryRequest.codecJson, history)
      bySession <- routes.browser("history", "root", api.HistoryRequest.codecJson, history)
      _ = assertEquals((byToken.status, byToken.code, bySession.status), (404, Some("not-found"), 200))
      detach = api.DetachRequest("private", None, Some("bob/reviewer"))
      _ <- routes.call("attach", Accounts.Root, api.AttachRequest.codecJson, api.AttachRequest("private", "pi:r1", Routes.agent("pi:r1"), "ops", "", api.Accept.Room, None))
        .map(ok("attach"))
      tokenDetach <- routes.call("detach", Accounts.Root, api.DetachRequest.codecJson, detach)
      _ = assertEquals((tokenDetach.status, tokenDetach.code), (403, Some("forbidden")))
      tokenSearch <- routes.call("search", Accounts.Root, api.SearchRequest.codecJson, api.SearchRequest("kestrel", api.SearchMode.Lexical, Some("private"), None, None, false, true, 0, 10))
      _ = assertEquals((tokenSearch.status, tokenSearch.code), (403, Some("forbidden")))
      _ <- routes.browser("detach", "root", api.DetachRequest.codecJson, detach).map(ok("detach by an administrator"))
    } yield ()
  }

  check("history judges the room before the page: an absent and an unreadable room with the same invalid page fields are the same not-found") { f =>
    val routes = f.routes
    def history(room: String, limit: Int, before: Option[Int], after: Option[Int], othersDirect: Boolean): IO[Reply] =
      routes.call("history", Accounts.Bob, api.HistoryRequest.codecJson, api.HistoryRequest(room, before, after, limit, othersDirect))
    for {
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = "unread").map(ok("attach"))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "readable").map(ok("attach"))
      cases = Vector((0, None, None, false), (100000, None, None, false), (10, Some(1), Some(1), false), (10, Some(0), None, false), (10, None, None, true))
      absent <- cases.traverse((limit, before, after, others) => history("nowhere", limit, before, after, others))
      unreadable <- cases.traverse((limit, before, after, others) => history("unread", limit, before, after, others))
      readable <- cases.traverse((limit, before, after, others) => history("readable", limit, before, after, others))
      _ = assertEquals(absent.map(reply => (reply.status, reply.code)), Vector.fill(cases.size)((404, Some("not-found"))))
      _ = assert(absent.map(_.body) == unreadable.map(_.body), "an absent and an unreadable room answer alike")
      _ = assertEquals(readable.map(reply => (reply.status, reply.code)), Vector.fill(4)((400, Some("invalid"))) :+ (403, Some("forbidden")))
    } yield ()
  }

  // ---- passwords ----

  // No password is verified while a unit of work of the account storage is open (owner decision Q266): the assertion
  // of the account module's contract (`AccountPlaneContract`), through Blabber's routes and on each of its stores. The
  // fixture has signed its sessions in and nothing else runs beside the sign-ins of this case.
  check("a sign-in makes its one password derivation while no unit of work of the account storage is open: the right password, a wrong one, a login nobody has, and a configured token's secret, which is refused as a password") { f =>
    import cats.effect.unsafe.implicits.global
    def signing(what: String, login: String, password: String, status: Int): IO[Unit] =
      UnitsOpen.outsideIO(what, derivations = 1)(f.routes.login(login, password)).map { (reply, cookie) =>
        assert(reply.status == status && cookie.nonEmpty == (status == 200), s"$what: ${reply.status} ${reply.code}, a cookie: ${cookie.nonEmpty}")
      }
    signing("the right password", "alice", Accounts.password("alice"), 200) *> signing("a wrong password", "alice", "a synthetic wrong password", 401) *>
      signing("a login nobody has", "nobody", Accounts.password("alice"), 401) *> signing("a configured token's secret", "alice", Accounts.Bob, 401)
  }

  check("a bearer secret is refused as a password at sign-in as a wrong password is: a configured token, also a disabled account's, and a live issued token") { f =>
    val routes = f.routes
    val token = Accounts.Alice
    val dora = DeclaredUserConfig("dora", "human", "Dora", Vector.empty, Some("dora"), Some(Accounts.passwordFile("dora", token)), enabled = true, admin = false)
    val fay = DeclaredUserConfig("fay", "human", "Fay", Vector.empty, Some("fay"), Some(Accounts.passwordFile("fay", Accounts.Mallory)), enabled = true, admin = false)
    def same(what: String, refusedReply: (Reply, Option[String]), wrongReply: Reply): Unit = {
      assert(refusedReply._1.status == 401 && refusedReply._2.isEmpty, s"$what: refused with 401 and no cookie")
      assert(refusedReply._1.status == wrongReply.status && refusedReply._1.body == wrongReply.body, s"$what: the answer of a wrong password")
      assert(refusedReply._1.headers.headers.map(_.name).toSet == wrongReply.headers.headers.map(_.name).toSet, s"$what: the headers of a wrong password")
    }
    for {
      _ <- reloaded(routes, Accounts.users ++ Vector(dora, fay))
      asToken <- routes.login("dora", token)
      (wrong, _) <- routes.login("dora", "a wrong password")
      _ = same("a configured token", asToken, wrong)
      asDisabled <- routes.login("fay", Accounts.Mallory)
      _ = same("a disabled account's configured token", asDisabled, wrong)
      // An issued token's secret, made a person's password afterwards.
      alice <- routes.session("alice")
      (id, secret) <- issue(routes, alice)
      erin = DeclaredUserConfig("erin", "human", "Erin", Vector.empty, Some("erin"), Some(Accounts.passwordFile("erin", secret)), enabled = true, admin = false)
      _ <- reloaded(routes, Accounts.users ++ Vector(dora, fay, erin))
      asIssued <- routes.login("erin", secret)
      _ = same("a live issued token", asIssued, wrong)
      // Once revoked it is a secret of nobody's: the password signs in.
      _ <- revoke(routes, alice, id)
      (after, cookie) <- routes.login("erin", secret)
      _ = assertEquals((after.status, cookie.nonEmpty), (200, true))
    } yield ()
  }

  check("with imperative accounts on, a bearer secret is weak-password at sign-up and at a password change, and nothing is kept") { f =>
    val routes = f.routes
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
      _ <- routes.reload(on).map(result => assert(result.isRight, "the configuration with imperative accounts is installed"))
      refused <- signup("erin", Accounts.Ci)
      _ = assertEquals((refused.status, refused.code, refused.all("Set-Cookie").isEmpty), (400, Some("weak-password"), true))
      _ <- signup("erin", "a synthetic password for erin").map(ok("sign-up"))
      (_, cookie) <- routes.login("erin", "a synthetic password for erin")
      session = Session(cookie.getOrElse(fail("the sign-in set no cookie")), ponygirls.auth.AccountJson.actor("erin"), "")
      changed <- acting(routes, session, Method.POST, "/profile/password",
        Some(Json.obj("currentPassword" -> Json.fromString("a synthetic password for erin"), "newPassword" -> Json.fromString(Accounts.Alice))))
      _ = assertEquals((changed.status, changed.code), (400, Some("weak-password")))
      (still, kept) <- routes.login("erin", "a synthetic password for erin")
      _ = assertEquals((still.status, kept.nonEmpty), (200, true))
      who <- routes.send(routes.request(Method.GET, "/api/v1/whoami", None, None).putHeaders(Header.Raw(CIString("Cookie"), session.cookie)))
      _ = assertEquals((who.status, who.as(api.Identity.codecJson).userType), (200, "human"))
    } yield ()
  }

  check("with imperative accounts on, a sign-in of an in-service account whose password lock holds answers as one of an unknown name: status, body and every header, no Retry-After") { f =>
    val routes = f.routes
    val totpSecret = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
    val password = "a synthetic password for erin"
    val keyFile = Accounts.file("totp.key", ponygirls.auth.Secrets.generate() + "\n")
    val on = Accounts.config(Accounts.users).copy(accounts = Accounts.NoImperative.copy(enabled = true, keyFile = Some(keyFile), signupEnabled = true,
      requireApproval = false, issuer = Some("Blabber")))
    /** A sign-in from `client`, which the local reverse proxy (a loopback peer) names as the right-most `X-Forwarded-For` element. */
    def signIn(client: String, login: String, secret: String): IO[Reply] = {
      val proxy = Request.Connection(com.comcast.ip4s.SocketAddress(com.comcast.ip4s.IpAddress.fromString("127.0.0.1").get, Port.fromInt(8080).get),
        com.comcast.ip4s.SocketAddress(com.comcast.ip4s.IpAddress.fromString("127.0.0.1").get, Port.fromInt(50000).get), false)
      routes.send(Request[IO](Method.POST, org.http4s.Uri.unsafeFromString("/api/account/v1/login"))
        .withEntity(Json.obj("login" -> Json.fromString(login), "password" -> Json.fromString(secret)).noSpaces)
        .putHeaders(Header.Raw(CIString("Host"), Accounts.Host), Header.Raw(CIString("Origin"), Accounts.Origin),
          Header.Raw(CIString("Content-Type"), "application/json"), Header.Raw(CIString("X-Forwarded-For"), client))
        .withAttribute(Request.Keys.ConnectionInfo, proxy))
    }
    def answer(reply: Reply): (Int, String, List[(String, String)]) = (reply.status, reply.body, reply.headers.headers.map(h => h.name.toString -> h.value))
    val threshold = ponygirls.auth.LockSchedule.Password.threshold
    for {
      _ <- routes.reload(on).map(result => assert(result.isRight, "the configuration with imperative accounts is installed"))
      code = Totp.code(Totp.decodeSecret(totpSecret).get, Totp.stepAt(routes.clock.instant()))
      _ <- routes.account(Method.POST, "/signup", None, Some(Json.obj("username" -> Json.fromString("erin"), "email" -> Json.fromString("erin@example.test"),
        "password" -> Json.fromString(password), "totpSecret" -> Json.fromString(totpSecret), "totpCode" -> Json.fromString(code),
        "requireTotp" -> Json.False))).map(ok("sign-up"))
      wrong <- (1 to threshold).toVector.traverse(n => signIn(s"198.51.100.$n", "erin", "a wrong password").map(_.status))
      _ = assertEquals(wrong, Vector.fill(threshold)(401))
      locked <- signIn("192.0.2.1", "erin", password)
      unknown <- signIn("192.0.2.2", "nobody", password)
      _ = assert(answer(locked) == answer(unknown), s"the locked account's reply (${locked.status}) differs from the unknown name's (${unknown.status})")
      _ = assertEquals((locked.status, locked.header("Retry-After")), (401, None))
    } yield ()
  }

  check("the declared login's guard: ten attempts a minute per client address, then 429 with Retry-After until the window ends") { f =>
    val routes = f.routes
    for {
      _ = routes.clock.advance(1.minute)
      tried <- (1 to 10).toVector.traverse(_ => routes.login("alice", "a wrong password").map(_._1.status))
      _ = assertEquals(tried.distinct, Vector(401))
      _ = routes.clock.advance(20.seconds)
      limited <- routes.login("alice", Accounts.password("alice")).map(_._1)
      _ = assertEquals((limited.status, limited.header("Retry-After").contains("40"), limited.code), (429, true, Some("rate-limited")))
      _ = routes.clock.advance(40.seconds)
      (admitted, cookie) <- routes.login("alice", Accounts.password("alice"))
      _ = assertEquals((admitted.status, cookie.nonEmpty), (200, true))
    } yield ()
  }

  check("the sign-in window is one across the master switch: ten failures with imperative accounts off, then on, and the next attempt is refused") { f =>
    val routes = f.routes
    val keyFile = Accounts.file("totp.key", ponygirls.auth.Secrets.generate() + "\n")
    val on = Accounts.config(Accounts.users).copy(accounts = Accounts.NoImperative.copy(enabled = true, keyFile = Some(keyFile), issuer = Some("Blabber")))
    for {
      _ = routes.clock.advance(1.minute)
      tried <- (1 to 10).toVector.traverse(_ => routes.login("alice", "a wrong password").map(_._1.status))
      _ = assertEquals(tried.distinct, Vector(401))
      _ <- routes.reload(on).map(result => assert(result.isRight, "the configuration with imperative accounts is installed"))
      limited <- routes.login("alice", Accounts.password("alice")).map(_._1)
      _ = assertEquals((limited.status, limited.header("Retry-After").contains("60"), limited.code), (429, true, Some("rate-limited")))
    } yield ()
  }

  // ---- what ends a credential, and what changes an account ----

  /** A pull of `token`'s session that waits, started once its first read has read nothing (a barrier of the store). */
  private def waiting(f: AccountsFixture, token: String, session: String, after: Int): IO[cats.effect.FiberIO[Reply]] =
    f.hooks.afterPendingRead.flatMap { read =>
      f.routes.pull(token, session, after = after, waitMs = 20000, room = Main).start.flatTap(pull =>
        IO.race(pull.joinWithNever, read).map(_.fold(reply => fail(s"the pull ended without waiting: ${reply.status} ${reply.code}"), identity)))
    }

  check("a credential that ends while its pull waits gets 401 and no message at the next wake: a revoked issued token, a configured token removed by a reload") { f =>
    val routes = f.routes
    for {
      alice <- routes.session("alice")
      (id, secret) <- issue(routes, alice)
      _ <- routes.attach(secret, "pi:i1", "issued", room = Main).map(ok("attach"))
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = Main).map(ok("attach"))
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = Main).map(ok("attach"))
      _ <- routes.post(Accounts.Bob, "pi:b1", "first", room = Main).map(ok("post"))
      pending <- waiting(f, secret, "pi:i1", after = 1)
      _ <- revoke(routes, alice, id)
      _ <- routes.post(Accounts.Bob, "pi:b1", "kestrel after the revocation", room = Main).map(ok("post"))
      revoked <- pending.joinWithNever
      _ = assertEquals((revoked.status, revoked.code), (401, Some("unauthorized")))
      configured <- waiting(f, Accounts.Alice, "pi:a1", after = 2)
      _ <- reloaded(routes, changed("alice")(_.copy(tokens = Vector.empty)))
      _ <- routes.post(Accounts.Bob, "pi:b1", "kestrel after the removal", room = Main).map(ok("post"))
      removed <- configured.joinWithNever
      _ = assertEquals((removed.status, removed.code), (401, Some("unauthorized")))
    } yield ()
  }

  check("a pull whose account is disabled while it waits gets 401 at its deadline, on the service's clock") { f =>
    val routes = f.routes
    for {
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = Main).map(ok("attach"))
      _ <- routes.post(Accounts.Bob, "pi:b1", "first", room = Main).map(ok("post"))
      start <- routes.world.time.now
      deadline = routes.world.time.sleeping(_ == start.plusMillis(20000))
      pending <- waiting(f, Accounts.Bob, "pi:b1", after = 1)
      _ <- deadline
      _ <- reloaded(routes, changed("bob")(_.copy(enabled = false)))
      _ <- routes.world.time.advance(20.seconds)
      reply <- pending.joinWithNever
      _ = assertEquals((reply.status, reply.code), (401, Some("unauthorized")))
    } yield ()
  }

  /** `request` of a caller that stands, with `change` made after the route's last check of that caller: right before the
    * request's first transaction of the chat store starts (a barrier of the store). The reply, whether the change was
    * made inside the request, and whether the chat is as it was. */
  private def judgedInside(f: AccountsFixture, change: IO[Unit])(request: IO[Reply]): IO[(Reply, Boolean, Boolean)] = for {
    made <- IO.ref(false)
    before <- chat(f)
    _ <- f.hooks.beforeTransaction(change *> made.set(true))
    reply <- request
    inside <- made.get
    after <- chat(f)
  } yield (reply, inside, before == after)

  check("a caller that stood at the route's last check and stands no more when the store's transaction judges it is refused there and writes nothing: a revoked issued token, a signed-out session, a configured token removed and an administrator demoted by a reload") { f =>
    val routes = f.routes
    def join(room: String): IO[Reply] = routes.browser("join", "bob", api.JoinRequest.codecJson, api.JoinRequest(room, "", None))
    val archive = routes.browser("archive", "root", api.ArchiveRequest.codecJson, api.ArchiveRequest(Main, true))
    for {
      alice <- routes.session("alice")
      bob <- routes.session("bob")
      _ <- routes.session("root")
      (id, secret) <- issue(routes, alice)
      // The controls: while its caller stands, each operation is served.
      _ <- routes.attach(secret, "pi:i1", "issued", room = Main).map(ok("attach"))
      _ <- routes.attach(Accounts.Alice, "pi:a1", "api", room = Main).map(ok("attach"))
      _ <- routes.post(secret, "pi:i1", "by the issued token", room = Main).map(ok("post"))
      _ <- routes.post(Accounts.Alice, "pi:a1", "by the configured token", room = Main).map(ok("post"))
      _ <- join(Main).map(ok("join"))
      revoked <- judgedInside(f, revoke(routes, alice, id))(routes.post(secret, "pi:i1", "after the revocation", room = Main))
      // A join creates its room before the judgement: the refused one leaves no room either.
      signedOut <- judgedInside(f, routes.signOut(bob).map(ok("sign-out")).void)(join("r-unjoined"))
      _ <- routes.forget("bob")
      removed <- judgedInside(f, reloaded(routes, changed("alice")(_.copy(tokens = Vector.empty))))(routes.post(Accounts.Alice, "pi:a1", "after the removal", room = Main))
      demoted <- judgedInside(f, reloaded(routes, changed("root")(_.copy(admin = false))))(archive)
      _ = assertEquals(Vector(revoked, signedOut, removed, demoted).map((reply, inside, unchanged) => (reply.status, reply.code, inside, unchanged)),
        Vector((401, Some("unauthorized"), true, true), (401, Some("unauthorized"), true, true), (401, Some("unauthorized"), true, true),
          (403, Some("forbidden"), true, true)))
      // The control of the role: restored, the same session's archive is served.
      _ <- reloaded(routes, Accounts.users)
      _ <- archive.map(ok("archive"))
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
  private def kinds(frames: Vector[WebSocketFrame]): Vector[String] = frames.collect {
    case text: WebSocketFrame.Text => io.circe.parser.parse(text.str).toOption.flatMap(_.hcursor.get[String]("kind").toOption).getOrElse("?")
    case WebSocketFrame.Close(_) => "close"
  }
  private def roomsOf(frames: Vector[WebSocketFrame]): Vector[String] = frames.collect { case text: WebSocketFrame.Text =>
    io.circe.parser.parse(text.str).toOption.flatMap(_.hcursor.get[Option[String]]("room").toOption.flatten) }.flatten

  check("live sockets: a sign-out, a replacing sign-in and a disabled account close the session's sockets with 4401 at once; others stay") { f =>
    val routes = f.routes
    for {
      alice <- routes.session("alice")
      bob <- routes.session("bob")
      root <- routes.session("root")
      _ <- (socket(routes, alice), socket(routes, bob), socket(routes, root), socket(routes, alice)).tupled.use { (a, b, r, other) =>
        for {
          _ <- List(a, b, r, other).traverse_(drain)
          _ <- routes.signOut(alice).map(ok("sign-out"))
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

  check("live sockets: a demotion by a reload loses the administrator's view at once (rooms, no hint of a room it no longer reads); a promotion gains it") { f =>
    val routes = f.routes
    for {
      _ <- routes.attach(Accounts.Bob, "pi:b1", "reviewer", room = "elsewhere").map(ok("attach"))
      // A room of Root's own whose id sorts after the other: its hint is the barrier after which nothing earlier is owed.
      _ <- routes.attach(Accounts.Root, "pi:r1", "ops", room = "zz-barrier").map(ok("attach"))
      root <- routes.session("root")
      _ <- socket(routes, root).use { r =>
        for {
          _ <- drain(r)
          _ <- routes.post(Accounts.Bob, "pi:b1", "seen by an administrator", room = "elsewhere").map(ok("post"))
          hinted <- r.next
          _ = assertEquals(roomsOf(Vector(hinted)), Vector("elsewhere"))
          _ <- reloaded(routes, changed("root")(_.copy(admin = false)))
          demoted <- drain(r)
          _ = assertEquals((kinds(demoted).contains("rooms"), closed(demoted)), (true, None))
          who <- routes.browserGet("/api/v1/whoami", "root").map(_.as(api.Identity.codecJson))
          _ = assertEquals(who.admin, false)
          _ <- routes.post(Accounts.Bob, "pi:b1", "no longer read by root", room = "elsewhere").map(ok("post"))
          _ <- routes.post(Accounts.Root, "pi:r1", "the barrier", room = "zz-barrier").map(ok("post"))
          barrier <- r.next
          _ = assertEquals(roomsOf(Vector(barrier)), Vector("zz-barrier"))
          _ <- reloaded(routes, Accounts.users)
          promoted <- drain(r)
          _ = assert(kinds(promoted).contains("rooms"), "rooms after the promotion")
        } yield ()
      }
    } yield ()
  }

  check("a reload is published as it is installed: a user it removes is refused on every credential; a reload that fails refuses every request until repaired") { f =>
    val routes = f.routes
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
      _ = assert(failed.isLeft, "the broken configuration is refused")
      refused <- List(routes.get("/api/v1/whoami", Some(Accounts.Ci)), routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), bob))).sequence
      _ = refused.foreach(reply => assertEquals((reply.status, reply.code, reply.header("Retry-After").nonEmpty), (503, Some("unavailable"), true)))
      plane <- routes.login("root", Accounts.password("root"))
      _ = assertEquals((plane._1.status, plane._1.header("Retry-After").nonEmpty, plane._2.isEmpty), (503, true, true))
      _ <- reloaded(routes, remaining)
      repaired <- List(routes.get("/api/v1/whoami", Some(Accounts.Ci)), routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), bob))).sequence
      _ = assertEquals(repaired.map(_.status), List(200, 200))
    } yield ()
  }

  check("the reload loop publishes every outcome before its next wait, reports a change only once and keeps failure text out of the log") { f =>
    val routes = f.routes
    val privateValue = "synthetic private value"
    val first = new IllegalStateException(privateValue)
    val second = new IllegalStateException(privateValue + " (changed)")
    val changed = new IllegalArgumentException(privateValue)
    val stop = new RuntimeException("stop at the last wait")
    val loads = Vector(None, Some(first), Some(second), Some(changed), None, None)
    for {
      before <- routes.lines.get
      observations <- IO.ref(Vector.empty[(Option[Throwable], Int)])
      waitForNext = for {
        state <- IO(routes.accounts.current).attempt
        lines <- routes.lines.get
        count <- observations.updateAndGet(_ :+ (state.left.toOption -> (lines.size - before.size))).map(_.size)
        _ <- IO.raiseWhen(count > loads.size)(stop)
      } yield ()
      load = observations.get.flatMap(seen => loads(seen.size - 1).fold(IO.pure(Accounts.auth))(IO.raiseError))
      ended <- routes.accounts.reloads(waitForNext, load).attempt
      seen <- observations.get
      lines <- routes.lines.get
      _ = assertEquals(ended, Left(stop))
      _ = assertEquals(seen.map(_._1), None +: loads)
      _ = assertEquals(seen.map(_._2), Vector(0, 0, 1, 1, 2, 3, 3))
      _ = assert(!lines.drop(before.size).exists(_.contains(privateValue)))
      repaired <- routes.get("/api/v1/whoami", Some(Accounts.Alice))
      _ = assertEquals(repaired.status, 200)
    } yield ()
  }

  check("the account plane under /api/account/v1: the account read renews the cookie and names the actor; a bearer token is unauthorized there; the indexing preference is Blabber's") { f =>
    val routes = f.routes
    def renews(reply: Reply, cookie: String): Boolean = reply.all("Set-Cookie").exists(_.startsWith(cookie + ";"))
    for {
      alice <- routes.session("alice")
      read <- routes.account(Method.GET, "", Some(alice.cookie), None).map(ok("the account read"))
      _ = assertEquals(read.json.hcursor.downField("user").get[String]("actor").toOption, Some(alice.actor))
      _ = assert(renews(read, alice.cookie), "the account read renews the session's cookie")
      withToken <- routes.account(Method.GET, "", None, None, "Authorization" -> s"Bearer ${Accounts.Alice}")
      _ = assertEquals(withToken.status, 401)
      indexing <- routes.account(Method.GET, "/indexing", Some(alice.cookie), None).map(ok("the indexing read"))
      _ = assertEquals(indexing.json.hcursor.get[Boolean]("enabled").toOption, Some(true))
      // The example's policy: a person can neither opt in nor out.
      optOut <- acting(routes, alice, Method.POST, "/indexing", Some(Json.obj("choice" -> Json.fromString("disabled"))))
      _ = assertEquals((optOut.status, optOut.code), (403, Some("forbidden")))
      // A domain route renews a browser session's cookie on its answer.
      rooms <- routes.browserGet("/api/v1/rooms", "alice")
      _ = assert(renews(rooms, alice.cookie), "a domain answer renews the session's cookie")
    } yield ()
  }

  // ---- one account per person: what a provider identity signed in to before configuration assigned it to a declared
  // user is ended by the installation of that configuration, at a start and at a reload (`shared/service-auth`, "The
  // accounts that nobody can sign in to") ----

  private def text(value: String): Json = Json.fromString(value)
  /** The provider `people`, of the kind `dummy` of a mock world, which asks nobody: a callback whose `code` is a
    * person's id signs that person in. A rule admits Stan's team; Gail's and Gus's is for review. `stan-again` is
    * another person of Stan's team, whose login the provider reports as Stan's. */
  private val People: SignInConfig = SignInConfig(None, SignInConfig.StandardSessionDays, SignInConfig.StandardOtherwise, SignInConfig.StandardPasswordForm,
    Vector(ProviderConfig("people", "dummy", true, "People", Json.obj("people" -> Json.fromValues(
      Vector(("stan", "stan", "staff"), ("gail", "gail", "guests"), ("gus", "gus", "guests"), ("stan-again", "stan", "staff")).map { (id, login, team) =>
        Json.obj("id" -> text(id), "scope" -> text("people.test"), "subject" -> text(s"subject-of-$id"), "login" -> text(login), "name" -> text(s"Person $id"),
          "asserted" -> Json.obj("team" -> Json.arr(text(team))))
      })))),
    Vector("staff" -> "admit", "guests" -> "review").map((team, outcome) => RuleConfig(team, "people", false, Vector("team" -> Vector(team)), None, outcome)))
  /** The fixture's accounts with imperative accounts on and provider sign-in. `assigned`: the people whose identity
    * the configuration assigns, each to a declared user. */
  private def signedOn(assigned: (String, String)*): AuthConfig = Accounts.imperative(Accounts.config(Accounts.users)).copy(sso = Some(People),
    identities = assigned.toVector.map((person, user) => DeclaredIdentityConfig(user, "people", IdentityConfig(None, s"subject-of-$person"))))
  /** A provider sign-in of the person `id` as a browser makes it: the start, then the callback as the provider's site
    * sends the browser to it, with the flow cookie of the start and neither an `Origin` nor a session cookie. Where
    * the callback sent the browser, and the session cookie it set, when it set one. */
  private def arrive(routes: Routes, id: String): IO[(Option[String], Option[String])] = {
    def cookie(reply: Reply, name: String): Option[String] = reply.all("Set-Cookie").find(_.startsWith(name + "=")).map(_.takeWhile(_ != ';')).filter(_ != name + "=")
    for {
      start <- routes.account(Method.POST, "/sso/people/start", None, Some(Json.obj("returnTo" -> text("/")))).map(ok("the start of a provider sign-in"))
      flow = cookie(start, Routes.Cookie + "-sso").getOrElse(fail("a start without the flow cookie"))
      back = start.json.hcursor.get[String]("location").fold(_ => fail("a start without a location"), org.http4s.Uri.unsafeFromString).withQueryParam("code", id)
      done <- routes.send(Request[IO](Method.GET, org.http4s.Uri(path = back.path, query = back.query)).putHeaders(Header.Raw(CIString("Host"), Accounts.Host),
        Header.Raw(CIString("Sec-Fetch-Site"), "cross-site"), Header.Raw(CIString("Cookie"), flow)))
    } yield (done.header("Location"), cookie(done, Routes.Cookie))
  }
  private def whoami(routes: Routes, session: Session): IO[Reply] = routes.send(routes.asBrowser(routes.request(Method.GET, "/api/v1/whoami", None, None), session))
  /** The session of the account a rule admits, which the provider sign-in of the person `id` made. */
  private def admitted(routes: Routes, id: String): IO[Session] = arrive(routes, id).flatMap { (_, cookie) =>
    val held = cookie.getOrElse(fail(s"the provider sign-in of $id set no session cookie"))
    routes.send(routes.request(Method.GET, "/api/v1/whoami", None, None).putHeaders(Header.Raw(CIString("Cookie"), held), Header.Raw(CIString("Origin"), Accounts.Origin)))
      .map(reply => ok("whoami")(reply).as(api.Identity.codecJson)).map(identity => Session(held, identity.actor, identity.tokenId))
  }
  /** The lines of the log that tell of an account a reconciliation ended, each as the fields of its event. */
  private def superseded(lines: Vector[String]): Vector[Map[String, String]] =
    lines.flatMap(line => io.circe.parser.parse(line).toOption.flatMap(_.as[Map[String, String]].toOption)).filter(_.get("event").contains("account.sso.superseded"))

  check("a start under a configuration that assigns provider identities to declared users ends what those identities signed in to, before it serves: an application and an approved account that nobody signed in to are deleted, an account in use is disabled and its session and its token authenticate no more, and the log has one line for each") { f =>
    val first = f.routes
    for {
      _ <- reloaded(first, signedOn())
      applied <- List("gail", "gus").traverse(arrive(first, _))
      _ = assertEquals(applied, List("gail", "gus").map(id => (Some(s"/#account-sso=pending&provider=people&user=$id"), None)))
      root <- first.signIn("root")
      _ <- acting(first, root, Method.POST, "/admin/users/gus/approve", Some(Json.obj())).map(ok("the approval"))
      stan <- admitted(first, "stan")
      (_, token) <- issue(first, stan)
      held <- (whoami(first, stan), first.get("/api/v1/whoami", Some(token))).tupled
      _ = assertEquals((held._1.status, held._2.status), (200, 200))
      _ <- first.restarted(signedOn("gail" -> "alice", "gus" -> "bob", "stan" -> "root")).use { second =>
        for {
          // What the start left, before any request of an administrator.
          ended <- (whoami(second, stan), second.get("/api/v1/whoami", Some(token))).tupled
          _ = assertEquals((ended._1.status, ended._2.status), (401, 401), "the session and the token of the account in use after the start")
          written <- second.lines.get.map(superseded)
          _ = assertEquals(written.map(event => (event.get("target"), event.get("outcome"), event.get("declared"))).sorted,
            Vector(("gail", "deleted", "alice"), ("gus", "deleted", "bob"), ("stan", "disabled", "root")).map((account, outcome, user) => (Option(account), Option(outcome), Option(user))))
          administrator <- second.signIn("root")
          users <- acting(second, administrator, Method.GET, "/admin/users", None).map(ok("the users list")).map { reply =>
            reply.json.hcursor.get[Vector[Json]]("users").fold(_ => fail("a users list without users"), identity).flatMap(user => user.hcursor.get[String]("id").toOption.map(_ -> user)).toMap
          }
          _ = assertEquals(users.keySet.intersect(Set("gail", "gus")), Set.empty[String])
          _ = assertEquals(users.get("stan").map(user => (user.hcursor.get[String]("status").toOption, user.hcursor.downField("superseded").get[String]("by").toOption)),
            Some((Some("disabled"), Some("root"))))
          // The list reconciles too: it found nothing left to end.
          after <- second.lines.get.map(superseded)
          _ = assertEquals(after, written)
        } yield ()
      }
    } yield ()
  }

  /** A request of the chat by the browser session `session`. */
  private def asking[A](routes: Routes, session: Session, operation: String, codec: baboon.runtime.shared.BaboonJsonCodec[A], value: A): IO[Reply] =
    routes.send(routes.asBrowser(routes.request(Method.POST, "/api/v1/" + operation, None, Some(Wire.encode(codec, value).noSpaces)), session))

  check("an account of which the chat keeps nothing but its handle among the outlooks of another account's post is in use: it left the room while that post was made, retention deleted its participant and not yet the post; the start that finds its identity assigned disables it and does not delete it, and another person's first sign-in is not given its name") { f =>
    val first = f.routes
    val room = "r-standup"
    for {
      _ <- reloaded(first, signedOn())
      _ <- first.browser("join", "alice", api.JoinRequest.codecJson, api.JoinRequest(room, "", None)).map(ok("the join of the room's creator"))
      stan <- admitted(first, "stan")
      _ <- asking(first, stan, "join", api.JoinRequest.codecJson, api.JoinRequest(room, "", None)).map(ok("the join"))
      // The leave has read the service's clock and waits for the store; a second later by that clock the room is
      // spoken to, while it still has the one who leaves: the post reports his handle, and he left before it was made.
      spoken <- IO.ref(Option.empty[Reply])
      _ <- f.hooks.beforeTransaction(first.world.time.advance(1.second) *>
        first.browser("say", "alice", api.SayRequest.codecJson, api.SayRequest(room, Nil, "to the room", None, Fixtures.requestId())).flatMap(reply => spoken.set(Some(reply))))
      _ <- asking(first, stan, "leave", api.LeaveRequest.codecJson, api.LeaveRequest(room)).map(ok("the leave"))
      reported <- spoken.get.map(_.fold(fail("the room was not spoken to before the leave was stored"))(ok("the post")).as(api.PostResult.codecJson).recipients.map(_.handle))
      _ = assertEquals(reported, List("stan/human"))
      _ <- first.signOut(stan).map(ok("the sign-out"))
      // A retention pass at an instant between the two: the participant that left is past the room's retention, the post is not.
      _ <- first.world.time.advance(Fixtures.RetentionDays.days - 500.millis)
      swept <- first.world.service.sweep
      _ = assertEquals((swept.messages, swept.participants), (0, 1))
      _ <- first.restarted(signedOn("stan" -> "bob")).use { second =>
        for {
          written <- second.lines.get.map(superseded).map(_.map(event => (event.get("target"), event.get("outcome"))))
          administrator <- second.signIn("root")
          listed <- acting(second, administrator, Method.GET, "/admin/users", None).map(ok("the users list")).map { reply =>
            reply.json.hcursor.get[Vector[Json]]("users").fold(_ => fail("a users list without users"), identity).map(_.hcursor)
              .filter(_.get[String]("id").contains("stan")).map(_.get[String]("status").toOption)
          }
          next <- arrive(second, "stan-again").map(_._1)
          _ = assertEquals((written, listed, next),
            (Vector((Option("stan"), Option("disabled"))), Vector(Option("disabled")), Option("/#account-sso=ok&provider=people&user=stan-2")))
        } yield ()
      }
    } yield ()
  }

  check("a reload that assigns the identity of an account to a declared user has ended that account before it publishes: when the log has the line of it, the account's session authenticates no more, the published configuration is the one of before, and a request of the imperative core is unavailable; once published, the identity signs in the declared user") { f =>
    val routes = f.routes
    val assigning = signedOn("stan" -> "alice")
    for {
      _ <- reloaded(routes, signedOn())
      stan <- admitted(routes, "stan")
      root <- routes.signIn("root")
      between <- IO.ref(Option.empty[(Vector[DeclaredIdentityConfig], Reply, Reply, (Option[String], Option[String]))])
      _ <- routes.whenLogged(line => superseded(Vector(line)).exists(_.get("target").contains("stan"))) {
        (IO(routes.accounts.current.config.identities), whoami(routes, stan), acting(routes, root, Method.GET, "/admin/users", None), arrive(routes, "stan")).tupled
          .flatMap(seen => between.set(Some(seen)))
      }
      _ <- reloaded(routes, assigning)
      (published, session, list, signIn) <- between.get.map(_.getOrElse(fail("the reload wrote no line of the account it was to end")))
      _ = assertEquals(published, Vector.empty, "the identities that the published configuration assigned when the account had been ended")
      _ = assertEquals(session.status, 401, "the session of the account when the line of its end was written")
      _ = assertEquals((list.status, list.code, list.header("Retry-After").nonEmpty), (503, Some("unavailable"), true))
      _ = assertEquals(signIn, (Some("/#account-sso=unavailable"), None))
      _ = assertEquals(routes.accounts.current.config.identities, assigning.identities)
      declared <- arrive(routes, "stan")
      _ = assertEquals((declared._1, declared._2.nonEmpty), (Some("/#account-sso=ok&provider=people&user=alice"), true))
    } yield ()
  }

  check("live sockets: an account whose identity a reload assigns to a declared user has its sockets closed with 4401 when the reload ends it; others stay") { f =>
    val routes = f.routes
    for {
      _ <- reloaded(routes, signedOn())
      stan <- admitted(routes, "stan")
      alice <- routes.session("alice")
      _ <- (socket(routes, stan), socket(routes, alice)).tupled.use { (ended, other) =>
        for {
          _ <- List(ended, other).traverse_(drain)
          _ <- reloaded(routes, signedOn("stan" -> "bob"))
          frames <- (drain(ended), drain(other)).tupled
          _ = assertEquals((closed(frames._1), closed(frames._2)), (Some(LiveHub.SignedOut), None))
        } yield ()
      }
    } yield ()
  }
}

object AccountsContract {
  /** The contract's name of its heaviest case: every route, the live upgrade and the account plane against every kind
    * of caller. A leg that declares a bound of its own for this case names it by this value (`AccountsWorld.bounds`). */
  val RouteTable = "every route, the live upgrade and the account plane against every kind of caller: the status, code and reason, the socket's close code and cookie; a refusal and a socket write nothing"
}
final class MemoryAccountsSuite extends AccountsContract(MemoryAccountsWorld)
final class PostgresAccountsSuite extends AccountsContract(PostgresAccountsWorld)
final class BatchingAccountsSuite extends AccountsContract(BatchingAccountsWorld)
final class ClickHouseAccountsSuite extends AccountsContract(ClickHouseAccountsWorld)
