package blabber.http

import baboon.runtime.shared.{BaboonBinCodec, BaboonCodecContext}
import blabber.api
import blabber.application.{ChatFailure, LiveReads}
import blabber.auth.{AccountLayer, AuthConfig, BlabberAuth, PublishedAuth}
import blabber.domain.{Caller, Limits, LiveLimits}
import blabber.storage.{BlabberStorage, ChatStore, MemoryBlabberStorage, PostgresBlabberStorage}
import blabber.support.{Credentials, Fixtures, PostgresAdapter, TempPaths, World}
import cats.effect.{IO, Ref, Resource}
import io.circe.Json
import java.time.{Clock, Instant, ZoneId}
import java.util.concurrent.atomic.AtomicReference
import org.http4s.{Header, Headers, HttpApp, Method, Request, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.http4s.websocket.WebSocketFrame
import org.typelevel.ci.CIString
import ponygirls.auth.{ImperativeRuntime, IndexingPolicy, PasswordHasher, Totp, UnitsOpen}
import ponygirls.auth.http4s.AccountWire
import ponygirls.retrieval.ModelsWire
import ponygirls.retrieval.postgres.PostgresRetrieval
import ponygirls.runtime.{CheckedIO, JdbcDatabase, UebaHttp}
import ponygirls.wire.Ueba
import ponygirls.auth.boundary.{DeclaredTokenConfig, DeclaredUserConfig, DigestReader, ImperativeAccountsConfig}
import ponygirls.auth.sso.{IdentityProviders, MemoryHosts, SignInProviders}
import scala.concurrent.duration.*

/** The synthetic accounts of the HTTP suites, declared in the configuration as an operator declares them: Alice and Bob,
  * people with a login and a token; Root, a person and an administrator with a login and a token; CI, a service account
  * of type `agent` with a token; Mallory, a disabled service account with a token. Passwords and tokens are invented. */
object Accounts {
  private val temp = new TempPaths
  private val credentials = Credentials.create(temp)
  // The one exception to deletion per case or suite: this fixture serves every suite of the test JVM, so it goes when the JVM exits.
  Runtime.getRuntime.addShutdownHook(new Thread(() => temp.release()))
  val Alice: String = credentials.token()
  val Bob: String = credentials.token()
  val Root: String = credentials.token()
  val Ci: String = credentials.token()
  val Mallory: String = credentials.token()
  val Unknown: String = credentials.token()
  /** The service's host and its one browser origin, a plain-HTTP origin of its own authority (cookie `blabber-dev`); the
    * loopback address is an allowed host for bearer requests over a socket. */
  val Host = "blabber.test"
  val Origin = "http://blabber.test"
  val Hosts: Vector[String] = Vector(Host, "127.0.0.1")
  def password(id: String): String = s"synthetic password of $id, not a secret"
  private val hashes = scala.collection.concurrent.TrieMap.empty[String, String]
  /** A password-hash file of `password`, hashed once per run. */
  def passwordFile(id: String, password: String): String =
    hashes.getOrElseUpdate(id + "\u0000" + password, credentials.file(s"$id-${hashes.size}.pbkdf2", ponygirls.auth.Password.hash(password.toCharArray) + "\n"))
  def file(name: String, content: String): String = credentials.file(name, content)
  def tokenFile(name: String, token: String): String = credentials.file(name + ".sha256", credentials.digestHex(token) + "\n")
  def person(id: String, name: String, token: String, admin: Boolean, enabled: Boolean = true): DeclaredUserConfig =
    DeclaredUserConfig(id, "human", name, Vector(DeclaredTokenConfig(id, tokenFile(id, token))), Some(id), Some(passwordFile(id, password(id))), enabled, admin)
  def agent(id: String, name: String, token: String, enabled: Boolean): DeclaredUserConfig =
    DeclaredUserConfig(id, "agent", name, Vector(DeclaredTokenConfig(id, tokenFile(id, token))), None, None, enabled, admin = false)
  lazy val users: Vector[DeclaredUserConfig] = Vector(
    person("alice", "Alice", Alice, admin = false),
    person("bob", "Bob", Bob, admin = false),
    person("root", "Root", Root, admin = true),
    agent("ci", "CI service", Ci, enabled = true),
    agent("mallory", "Mallory", Mallory, enabled = false))
  /** Imperative accounts off, as the example configuration. */
  val NoImperative: ImperativeAccountsConfig = ImperativeAccountsConfig(enabled = false, None, signupEnabled = false, requireApproval = true, maxUsers = 100,
    enrollmentEnabled = false, enrollmentTtlSeconds = 86400, None, Vector.empty)
  def config(users: Vector[DeclaredUserConfig], reinstated: Vector[String] = Vector.empty): AuthConfig =
    AuthConfig(users, reinstated, cookieSecure = true, Hosts, Vector(Origin), Vector(Origin), NoImperative)
  private lazy val totpKey = file("imperative-totp.key", ponygirls.auth.Secrets.generate() + "\n")
  /** `config` with imperative accounts and sign-up on, without approval: a sign-up makes an active account at once. */
  def imperative(config: AuthConfig): AuthConfig = config.copy(accounts = NoImperative.copy(enabled = true, keyFile = Some(totpKey), signupEnabled = true,
    requireApproval = false, issuer = Some("Blabber")))
  /** The second factor's secret of every account a fixture signs up. */
  val TotpSecret = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
  lazy val auth: BlabberAuth = BlabberAuth.load(config(users))
  /** Everything a log line or a failure must never show. */
  def secrets: Vector[String] = Vector(Alice, Bob, Root, Ci, Mallory, Unknown).flatMap(token => Vector(token, credentials.digestHex(token))) ++
    users.map(user => password(user.id))
}

/** A clock that moves only when a test moves it, for the shared module's clock-driven limits (`java.time.Clock`). */
final class TestClock(start: Instant) extends Clock {
  private val now = new AtomicReference(start)
  def getZone: ZoneId = java.time.ZoneOffset.UTC
  override def withZone(zone: ZoneId): Clock = this
  override def instant(): Instant = now.get
  def advance(duration: FiniteDuration): Unit = now.updateAndGet(_.plusNanos(duration.toNanos))
}

/** In place of the account system for a test of the hub alone: the standing of each browser session, which is its
  * account's flag until a test changes it. */
final class TestSessions private (changed: Ref[IO, Map[String, Option[Standing]]]) {
  def standing(caller: Caller): IO[Option[Standing]] = changed.get.map(_.getOrElse(caller.credentialId, Some(Standing(caller.accountAdministrator))))
  /** The standing of the session `credentialId` from now on; empty: it no longer authenticates. */
  def set(credentialId: String, standing: Option[Standing]): IO[Unit] = changed.update(_.updated(credentialId, standing))
}
object TestSessions {
  def create: IO[TestSessions] = Ref.of[IO, Map[String, Option[Standing]]](Map.empty).map(new TestSessions(_))
}

/** An answer. Its `toString` shows the status only: a failing assertion never prints a body, a cookie or a credential. */
final case class Reply(status: Int, bytes: Array[Byte], headers: Headers, method: Method, path: String) {
  override def toString: String = s"Reply($status)"
  /** The failure code of a refusal (Blabber's `Failure` or the account protocol's error), for diagnostics. */
  def code: Option[String] =
    if (status < 400) None
    else if (path.startsWith("/api/account/")) json.hcursor.downField("error").get[String]("code").toOption
    else Some(failure.code)
  def body: String = new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
  private def frame: Array[Byte] = {
    require(all("Content-Type") == List(Ueba.MediaType), s"expected UEBA on $status")
    bytes
  }
  /** Local projections of the shared planes only. */
  lazy val json: Json = {
    val value = if (path.startsWith("/api/account/")) AccountWire.decodeResponse(method.name, path, status, frame)
      else ModelsWire.decodeResponse(path, status, frame)
    value.fold(throw _, identity)
  }
  def as[A](codec: BaboonBinCodec[A]): A = Ueba.decode(codec, frame).fold(throw _, identity)
  def failure: api.Failure =
    if (path.startsWith("/api/models/")) api.Failure.codecJson.decode(BaboonCodecContext.Default, json).fold(throw _, identity)
    else as(api.Failure.codecUeba)
  def header(name: String): Option[String] = headers.get(CIString(name)).map(_.head.value)
  def all(name: String): List[String] = headers.headers.filter(_.name == CIString(name)).map(_.value)
}

/** A browser session as the browser holds it: the cookie, the actor `whoami` gave the tab, and the session's credential
  * id (`session-<uuid>`). */
final case class Session(cookie: String, actor: String, credentialId: String)

/** What the routes of a test stand on: the storage composition, built over the standing of the routes' published
  * configuration as `Main` builds its own ([[Routes.over]]). */
trait Backend {
  def create(clock: TestClock, standing: blabber.auth.Standing): Resource[IO, BlabberStorage]
}
object Backend {
  /** The in-memory composition, on the routes' clock: every account's messages found. */
  val memory: Backend = (clock, standing) => Resource.eval(IO(MemoryBlabberStorage.indexing(clock, _ => true, standing)))
  /** The PostgreSQL composition on an owned, migrated database, as `Main` builds it: the shared tables, the record of
    * declared ids, the caller judged from the account reads of the chat transaction's connection. `index`: the index
    * its chat transactions write. */
  def postgres(database: JdbcDatabase, index: PostgresRetrieval = PostgresAdapter.index): Backend =
    (_, standing) => Resource.pure(new PostgresBlabberStorage(database, index, standing))
}

/** The real routes over a service on a store, with the real account layer as `Main` wires it (on the backend
  * given: its accounts, its chat store), the log lines they wrote, the live hub, and the published
  * configuration a test reloads. `storage`: the composition under the routes. `told`: whether the account layer tells the hub of ended credentials and changed
  * accounts (as in production); without it a socket learns of them only by its own checks. `app` serves through a
  * WebSocket builder of its own; a listener passes its own to [[Http.app]]. */
final class Routes(val world: World, val http: Http, val hub: LiveHub, val accounts: AccountLayer, val clock: TestClock, val lines: Ref[IO, Vector[String]],
  val connections: Connections, val readsFail: Ref[IO, Boolean], sessions: Ref[IO, Map[String, Session]], ws: WebSocketBuilder2[IO], val storage: BlabberStorage,
  providers: SignInProviders[CheckedIO]) {
  val app: HttpApp[IO] = http.app(ws)
  def send(request: Request[IO]): IO[Reply] =
    app.run(request).flatMap(response => response.body.compile.to(Array).map(Reply(response.status.code, _, response.headers, request.method, request.uri.path.renderString)))
  /** An upgrade of the live route: `Right` when the route switched protocols (what the 101 carries is the listener's to
    * write: `LiveSuite` reads it over a socket), `Left` the refusal. */
  def upgrade(request: Request[IO]): IO[Either[Reply, Unit]] = app.run(request).flatMap { response =>
    if (Http.upgraded(response)) IO.pure(Right(()))
    else response.body.compile.to(Array).map(bytes => Left(Reply(response.status.code, bytes, response.headers, request.method, request.uri.path.renderString)))
  }
  /** A valid upgrade request of the live route, from the service's own origin, without a credential. */
  def liveRequest: Request[IO] = request(Method.GET, "/api/v1/live", None, None).putHeaders(Header.Raw(CIString("Origin"), Accounts.Origin),
    Header.Raw(CIString("Upgrade"), "websocket"), Header.Raw(CIString("Connection"), "Upgrade"),
    Header.Raw(CIString("Sec-WebSocket-Key"), java.util.Base64.getEncoder.encodeToString(Array.fill[Byte](16)(7))), Header.Raw(CIString("Sec-WebSocket-Version"), "13"))
  /** A request to the service's host with the version header, and with `token` as a bearer credential. */
  def request(method: Method, path: String, token: Option[String], body: Option[Array[Byte]]): Request[IO] = {
    val base = Request[IO](method, Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString("Host"), Accounts.Host),
      Header.Raw(CIString(Http.VersionHeader), Wire.Version), Header.Raw(CIString("Accept"), Ueba.MediaType))
    val entity = body.fold(base)(bytes => base.withEntity(bytes).putHeaders(Header.Raw(CIString("Content-Type"), Ueba.MediaType)))
    token.fold(entity)(value => entity.putHeaders(Header.Raw(CIString("Authorization"), "Bearer " + value)))
  }
  def get(path: String, token: Option[String]): IO[Reply] = send(request(Method.GET, path, token, None))
  def raw(operation: String, token: String, body: Array[Byte]): IO[Reply] = send(request(Method.POST, "/api/v1/" + operation, Some(token), Some(body)))
  def call[A](operation: String, token: String, codec: BaboonBinCodec[A], value: A): IO[Reply] = raw(operation, token, Ueba.encode(codec, value))

  def accountRequest(method: Method, path: String, body: Option[Json]): Request[IO] = {
    val target = Uri.unsafeFromString("/api/account/v1" + path)
    val base = Request[IO](method, target).putHeaders(Header.Raw(CIString("Host"), Accounts.Host),
      Header.Raw(CIString("Origin"), Accounts.Origin), Header.Raw(CIString("Accept"), Ueba.MediaType))
    body.fold(base)(json => base.withEntity(AccountWire.encodeRequest(method.name, target.path.renderString, json))
      .putHeaders(Header.Raw(CIString("Content-Type"), Ueba.MediaType)))
  }
  /** A request of the account plane from the service's origin, with `cookie` when given. */
  def account(method: Method, path: String, cookie: Option[String], body: Option[Json], headers: (String, String)*): IO[Reply] = {
    val entity = accountRequest(method, path, body)
    send(cookie.fold(entity)(value => entity.putHeaders(Header.Raw(CIString("Cookie"), value))).putHeaders(headers.map((n, v) => Header.Raw(CIString(n), v))*))
  }
  /** A password login of `login`; the cookie it set, when it set one. `previous`: the cookie the browser held. */
  def login(login: String, password: String, previous: Option[String] = None): IO[(Reply, Option[String])] =
    account(Method.POST, "/login", previous, Some(Json.obj("login" -> Json.fromString(login), "password" -> Json.fromString(password)))).map { reply =>
      (reply, reply.all("Set-Cookie").find(_.startsWith(Routes.Cookie + "=")).map(_.takeWhile(_ != ';')).filter(_ != Routes.Cookie + "="))
    }
  /** A sign-up of an imperative account `username` under a configuration of [[Accounts.imperative]], from the client
    * address `client` (which the local reverse proxy, a loopback peer, names in `X-Forwarded-For`): the sign-up windows
    * count by client address. */
  def signUp(username: String, client: String): IO[Reply] = {
    val loopback = com.comcast.ip4s.IpAddress.fromString("127.0.0.1").get
    val proxy = Request.Connection(com.comcast.ip4s.SocketAddress(loopback, com.comcast.ip4s.Port.fromInt(8080).get),
      com.comcast.ip4s.SocketAddress(loopback, com.comcast.ip4s.Port.fromInt(50000).get), false)
    val body = Json.obj("username" -> Json.fromString(username), "email" -> Json.fromString(s"$username@example.test"),
      "password" -> Json.fromString(s"a synthetic password for $username"), "totpSecret" -> Json.fromString(Accounts.TotpSecret),
      "totpCode" -> Json.fromString(Totp.code(Totp.decodeSecret(Accounts.TotpSecret).get, Totp.stepAt(clock.instant()))), "requireTotp" -> Json.False)
    send(accountRequest(Method.POST, "/signup", Some(body)).putHeaders(Header.Raw(CIString("X-Forwarded-For"), client))
      .withAttribute(Request.Keys.ConnectionInfo, proxy))
  }
  /** A fresh browser session of `account`, signed in with its password, with the actor and credential id `whoami` gives. */
  def signIn(account: String): IO[Session] = login(account, Accounts.password(account)).flatMap {
    case (_, Some(cookie)) => send(request(Method.GET, "/api/v1/whoami", None, None).putHeaders(Header.Raw(CIString("Cookie"), cookie),
        Header.Raw(CIString("Origin"), Accounts.Origin))).map { reply =>
      val identity = reply.as(api.Identity.codecUeba)
      Session(cookie, identity.actor, identity.tokenId)
    }
    case (reply, None) => IO.raiseError(new AssertionError(s"the sign-in of $account set no cookie: ${reply.status}"))
  }
  /** The browser session of `account` this fixture signed in first, kept for the routes' later requests. */
  def session(account: String): IO[Session] = sessions.get.map(_.get(account)).flatMap {
    case Some(found) => IO.pure(found)
    case None => signIn(account).flatTap(fresh => sessions.update(_.updated(account, fresh)))
  }
  /** `request` as a browser tab of `session` sends it: the cookie, the service's origin and the tab's actor. */
  def asBrowser(request: Request[IO], session: Session): Request[IO] = request.putHeaders(Header.Raw(CIString("Cookie"), session.cookie),
    Header.Raw(CIString("Origin"), Accounts.Origin), Header.Raw(CIString(Routes.ActorHeader), session.actor))
  /** A request of the browser session of `account`. */
  def browser[A](operation: String, account: String, codec: BaboonBinCodec[A], value: A): IO[Reply] = session(account).flatMap(found =>
    send(asBrowser(request(Method.POST, "/api/v1/" + operation, None, Some(Ueba.encode(codec, value))), found)))
  def browserGet(path: String, account: String): IO[Reply] = session(account).flatMap(found => send(asBrowser(request(Method.GET, path, None, None), found)))
  /** The browser session of `account` is forgotten: the next request of the account signs in afresh. */
  def forget(account: String): IO[Unit] = sessions.update(_ - account)
  /** A sign-out of `session` on the account plane. */
  def signOut(session: Session): IO[Reply] = account(Method.POST, "/logout", Some(session.cookie), Some(Json.obj()), Routes.ActorHeader -> session.actor)

  /** Installs and publishes `config` as a reload does, loaded with the identity providers of the routes, and tells
    * what it changed. */
  def reload(config: AuthConfig): IO[Either[Throwable, BlabberAuth]] = accounts.reload(IO(BlabberAuth.withDigests(config, DigestReader.Bounded, providers)))

  def attach(token: String, session: String, nick: String, room: String = "deploy-sync", topic: Option[String] = None, accept: api.Accept = api.Accept.Room): IO[Reply] =
    call("attach", token, api.AttachRequest.codecUeba, api.AttachRequest(room, session, Routes.agent(session), nick, "", accept, topic))
  def post(token: String, session: String, body: String, to: List[String] = Nil, requestId: String = blabber.support.Fixtures.requestId(), room: String = "deploy-sync"): IO[Reply] =
    call("post", token, api.PostRequest.codecUeba, api.PostRequest(room, session, to, body, None, requestId))
  def pull(token: String, session: String, after: Int, waitMs: Int = 0, room: String = "deploy-sync"): IO[Reply] =
    call("pull", token, api.PullRequest.codecUeba, api.PullRequest(room, session, after, 50, waitMs, api.Activity.Idle))
}
object Routes {
  /** The session cookie of the fixture's plain-HTTP origin. */
  val Cookie = "blabber-dev"
  val ActorHeader = "X-Account-Actor"
  /** What the fixture's clients report for a `pi:<id>` session. */
  def agent(session: String): api.AgentInfo = api.AgentInfo("tester", "host-1.example", "pi", session.stripPrefix("pi:"), "anthropic/claude-sonnet-4-5", "medium")

  def ping(room: Option[String], nonce: String = "n"): WebSocketFrame = WebSocketFrame.Binary(scodec.bits.ByteVector.view(
    Ueba.encode(api.LiveFrame.codecUeba, api.LiveFrame("ping", Some(nonce), Some(1.0), None, room, None))))

  /** The interval a test of the live socket injects; the production heartbeat is asserted on its own. */
  val Heartbeat: FiniteDuration = 7.seconds

  /** The identity providers of a mock world: the kinds of a production command and the kind `dummy`, which asks
    * nobody. A server has its registry for as long as its command runs (`Main`); the routes of a test for as long as
    * they are used. */
  val providers: Resource[IO, SignInProviders[CheckedIO]] =
    ponygirls.runtime.CatsIOInjector().produceGet[SignInProviders[CheckedIO]](
      IdentityProviders.module ++ new distage.ModuleDef { make[MemoryHosts].fromValue(MemoryHosts(Map.empty)) },
      distage.Activation(distage.StandardAxis.World -> distage.StandardAxis.World.Mock)).toCats[IO]

  /** `store`: the chat store the routes get, over the backend's (a test store around it, or the backend's own:
    * `identity`). `backend`: the storage composition under the routes. */
  def create(limits: Limits, store: ChatStore => ChatStore, live: LiveLimits, backend: Backend, told: Boolean): Resource[IO, Routes] =
    create(limits, store, live, backend, told, blabber.support.SearchSetup.lexical)
  /** `search`: how the world searches (an embedding client for the modes that need one). */
  def create(limits: Limits, store: ChatStore => ChatStore, live: LiveLimits, backend: Backend, told: Boolean,
    search: blabber.support.SearchSetup): Resource[IO, Routes] = create(limits, store, live, backend, told, search, None)
  /** `webRoot`: the directory of the page's files, or none. */
  def create(limits: Limits, store: ChatStore => ChatStore, live: LiveLimits, backend: Backend, told: Boolean,
    search: blabber.support.SearchSetup, webRoot: Option[java.nio.file.Path]): Resource[IO, Routes] =
    over(limits, store, live, backend, told, search, webRoot).map(_._1)
  /** The routes with the store they were built over, for a test that holds it (a store with barriers). */
  def over[S <: ChatStore](limits: Limits, store: ChatStore => S, live: LiveLimits, backend: Backend, told: Boolean,
    search: blabber.support.SearchSetup, webRoot: Option[java.nio.file.Path]): Resource[IO, (Routes, S)] = for {
    pages <- Resource.eval(WebRoot.load(webRoot))
    lines <- Resource.eval(Ref.of[IO, Vector[String]](Vector.empty))
    connections <- Resource.eval(Connections.create)
    readsFail <- Resource.eval(Ref.of[IO, Boolean](false))
    sessions <- Resource.eval(Ref.of[IO, Map[String, Session]](Map.empty))
    log = (line: String) => lines.update(_ :+ line)
    clock = new TestClock(Fixtures.Start)
    // As `Main`: the published configuration, the storage built over it, the account layer on the storage's accounts
    // with the installation of declared ids in the storage's unit, then the installation.
    published = new PublishedAuth(Accounts.auth)
    storage <- backend.create(clock, new blabber.auth.Standing(() => published.current))
    // As `Main`: the runtime of the accounts holds the identity providers that every reload is loaded with.
    registry <- providers
    accounts <- ImperativeRuntime.resource(clock, PasswordHasher.Pbkdf2, registry).evalMap { runtime =>
      // The units of work of the account storage are counted for the guard of the password derivations (owner decision
      // Q266; `ChatSuite`), on whichever store the backend chose and under whichever chat store the routes get.
      AccountLayer.create(UnitsOpen.counted(storage.accounts), storage.declared, published, runtime,
        IndexingPolicy.defaults, UebaHttp.projected, Http.labelled, Http.BodyReadTimeout, log)
    }
    built = store(storage.chat)
    _ <- Resource.eval(accounts.install(Accounts.auth))
    world <- Resource.eval(World.create(built, built, limits, blabber.application.PostLimiter.Capacity, othersDirectAllowed = true, search))
    // The service's reads; while `readsFail` is set, what an account may read cannot be read.
    reads = new LiveReads[CheckedIO] {
      def members(rooms: Set[String]): CheckedIO[ChatFailure, Map[String, Set[String]]] = world.chat.members(rooms)
      def readableRooms(caller: Caller): CheckedIO[ChatFailure, Map[String, Int]] =
        readsFail.get.ifM(IO.raiseError(new IllegalStateException("store unavailable")), world.chat.readableRooms(caller))
    }
    hub <- LiveHub.resource(reads, world.chat, world.commits, live, LiveTiming(Heartbeat), world.time, log)
    _ <- Resource.eval(IO.whenA(told)(accounts.attach(hub)))
    ws <- Resource.eval(WebSocketBuilder2[IO])
  } yield (new Routes(world, new Http(accounts.callers, accounts.origins, accounts.accounts, world.chat, world.search, hub, connections,
    new WebRoot(pages, accounts.origins), None, Http.maxRequestBytes(limits), log), hub, accounts, clock, lines, connections, readsFail, sessions, ws, storage, registry), built)
  def create(limits: Limits, store: ChatStore => ChatStore, live: LiveLimits): Resource[IO, Routes] = create(limits, store, live, Backend.memory, told = true)
  def create(limits: Limits, store: ChatStore => ChatStore): Resource[IO, Routes] = create(limits, store, Fixtures.live)
  def create(limits: Limits): Resource[IO, Routes] = create(limits, identity)
}
