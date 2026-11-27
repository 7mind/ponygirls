package blabber.http

import baboon.runtime.shared.BaboonJsonCodec
import blabber.api
import blabber.auth.{Auth, AuthConfig, UserConfig}
import blabber.domain.{AccountType, Caller, CredentialKind, Limits}
import blabber.storage.{ChatStore, MemoryChatStore}
import blabber.support.{Credentials, World}
import cats.effect.{IO, Ref}
import io.circe.Json
import org.http4s.{Header, Headers, Method, Request, Uri}
import org.typelevel.ci.CIString

/** Four accounts with synthetic tokens: two users, an administrator's account and a disabled user. Every request of the
  * fixture is a bearer request: none of them is an administrator's. */
object Accounts {
  private val credentials = Credentials.create()
  val Alice: String = credentials.token()
  val Bob: String = credentials.token()
  val Root: String = credentials.token()
  val Mallory: String = credentials.token()
  val Unknown: String = credentials.token()
  private def user(id: String, accountType: AccountType, name: String, token: String, admin: Boolean, enabled: Boolean): UserConfig =
    UserConfig(id, accountType, name, admin, enabled, Vector(credentials.tokenConfig(id, token)))
  val auth: Auth = Auth.load(AuthConfig(Vector(
    user("alice", AccountType.Human, "Alice", Alice, admin = false, enabled = true),
    user("bob", AccountType.Agent, "Bob's agents", Bob, admin = false, enabled = true),
    user("root", AccountType.Human, "Root", Root, admin = true, enabled = true),
    user("mallory", AccountType.Agent, "Mallory", Mallory, admin = false, enabled = false))))
  /** Everything a log line or a failure must never show. */
  val secrets: Vector[String] = Vector(Alice, Bob, Root, Mallory, Unknown).flatMap(token => Vector(token, credentials.digestHex(token)))
}

/** The bearer tokens of [[Accounts]], and in place of the account layer's browser sessions a test header that names the
  * account whose browser session a request carries: the routes' view of a person, until the account unit builds it. */
object TestCallers {
  val SessionHeader = "X-Test-Browser-Session"
  private val people = Map(
    "alice" -> Caller("alice", AccountType.Human, "Alice", CredentialKind.BrowserSession, "session-alice", accountAdministrator = false),
    "bob" -> Caller("bob", AccountType.Human, "Bob", CredentialKind.BrowserSession, "session-bob", accountAdministrator = false),
    "root" -> Caller("root", AccountType.Human, "Root", CredentialKind.BrowserSession, "session-root", accountAdministrator = true))
  def apply(bearer: Callers): Callers = request =>
    request.headers.get(CIString(SessionHeader)).map(_.head.value) match {
      case Some(account) => IO(people.getOrElse(account, throw blabber.domain.Fault.unauthorized))
      case None => bearer.identify(request)
    }
}

final case class Reply(status: Int, body: String, headers: Headers) {
  def json: Json = io.circe.parser.parse(body).fold(throw _, identity)
  def as[A](codec: BaboonJsonCodec[A]): A = codec.decode(Wire.ctx, json).fold(throw _, identity)
  def failure: api.Failure = as(api.Failure.codecJson)
  def header(name: String): Option[String] = headers.get(CIString(name)).map(_.head.value)
}

/** The real routes over a service on the in-memory store, with the log lines they wrote. */
final class Routes(val world: World, val http: Http, val lines: Ref[IO, Vector[String]], val connections: Connections) {
  def send(request: Request[IO]): IO[Reply] =
    http.app.run(request).flatMap(response => response.bodyText.compile.string.map(Reply(response.status.code, _, response.headers)))
  def request(method: Method, path: String, token: Option[String], body: Option[String]): Request[IO] = {
    val base = Request[IO](method, Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString(Http.VersionHeader), Wire.Version))
    val entity = body.fold(base)(text => base.withEntity(text).putHeaders(Header.Raw(CIString("Content-Type"), "application/json")))
    token.fold(entity)(value => entity.putHeaders(Header.Raw(CIString("Authorization"), "Bearer " + value)))
  }
  def get(path: String, token: Option[String]): IO[Reply] = send(request(Method.GET, path, token, None))
  def raw(operation: String, token: String, body: String): IO[Reply] = send(request(Method.POST, "/api/v1/" + operation, Some(token), Some(body)))
  def call[A](operation: String, token: String, codec: BaboonJsonCodec[A], value: A): IO[Reply] = raw(operation, token, Wire.encode(codec, value).noSpaces)
  /** A request of the browser session of `account` (see [[TestCallers]]). */
  def browser[A](operation: String, account: String, codec: BaboonJsonCodec[A], value: A): IO[Reply] =
    send(request(Method.POST, "/api/v1/" + operation, None, Some(Wire.encode(codec, value).noSpaces)).putHeaders(Header.Raw(CIString(TestCallers.SessionHeader), account)))
  def browserGet(path: String, account: String): IO[Reply] =
    send(request(Method.GET, path, None, None).putHeaders(Header.Raw(CIString(TestCallers.SessionHeader), account)))

  def attach(token: String, session: String, nick: String, room: String = "deploy-sync", topic: Option[String] = None, accept: api.Accept = api.Accept.Room): IO[Reply] =
    call("attach", token, api.AttachRequest.codecJson, api.AttachRequest(room, session, Routes.agent(session), nick, "", accept, topic))
  def post(token: String, session: String, body: String, to: List[String] = Nil, requestId: String = blabber.support.Fixtures.requestId(), room: String = "deploy-sync"): IO[Reply] =
    call("post", token, api.PostRequest.codecJson, api.PostRequest(room, session, to, body, None, requestId))
  def pull(token: String, session: String, after: Int, waitMs: Int = 0, room: String = "deploy-sync"): IO[Reply] =
    call("pull", token, api.PullRequest.codecJson, api.PullRequest(room, session, after, 50, waitMs, api.Activity.Idle))
}
object Routes {
  /** What the fixture's clients report for a `pi:<id>` session. */
  def agent(session: String): api.AgentInfo = api.AgentInfo("tester", "host-1.example", "pi", session.stripPrefix("pi:"), "anthropic/claude-sonnet-4-5", "medium")

  def create(limits: Limits, store: ChatStore): IO[Routes] = for {
    world <- World.create(store, limits)
    lines <- Ref.of[IO, Vector[String]](Vector.empty)
    connections <- Connections.create
  } yield new Routes(world, new Http(TestCallers(Callers.bearer(Accounts.auth)), world.service, connections, Http.maxRequestBytes(limits), line => lines.update(_ :+ line)), lines, connections)
  def create(limits: Limits): IO[Routes] = IO(new MemoryChatStore).flatMap(create(limits, _))
}
