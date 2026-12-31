package ponygirls.auth.http4s

import cats.effect.{IO, SyncIO}
import cats.syntax.all.*
import distage.ModuleDef
import io.circe.Json
import java.net.URI
import java.time.Duration
import ponygirls.auth.sso.{SignInAnswer, SignInReturn, SignInStart, SignInStarted}
import org.http4s.{Header, Method, Request, Response, Status}
import org.http4s.dsl.io.*
import org.typelevel.ci.CIString
import org.typelevel.vault.Key
import ponygirls.auth.{AccountEvent, AccountFailure, AccountIssued, AccountJson, AccountReply, AccountSnapshot, AccountView, Captured,
  DeclarativeAccountService, ImperativeAccountApi, ImperativeSettings, IndexingAccountEndpoint, LoginAttempt, SignedIn}
import ponygirls.auth.boundary.{BoundaryRefused, CredentialAccept, CredentialSelection, FlowCookie, OriginPolicy, Presented, PresentedCallback,
  PresentedHeaders, Refusal, SecureAttribute, SessionCookie, SessionCookies}
import ponygirls.runtime.{CheckedIO, CheckedModule, UebaHttp}
import scala.concurrent.duration.FiniteDuration

/** A service's choices for its account plane. `current` is the configuration supplier of its transport decisions
  * (read again where a decision is taken); everything else is the service's policy. */
final case class AccountPlaneSettings[S](
  current: () => S,
  origins: S => OriginPolicy,
  cookies: SessionCookies,
  cookieOrder: SecureAttribute,
  /** A UebaHttp.projected response with the service's headers. */
  respond: (Status, Json) => Response[IO],
  /** The account failure code of an error; the plane sends a code the protocol does not know as `unavailable`. */
  failureCode: Throwable => String,
  status: String => Status,
  /** One security event of a reply, written after its transaction committed. */
  audit: AccountEvent => IO[Unit],
  /** Ends whatever the service keeps open for a browser session that logout or a replacement ended. */
  endSession: String => IO[Unit],
  clientAddress: Request[IO] => String,
  /** The service's admission of an authenticated account request (for example its per-principal rate limit). */
  admitted: Captured => Unit,
  /** Labels a response with the authority checked last before its delivery. */
  delivered: (Response[IO], Captured) => Response[IO],
  bodyTimeout: FiniteDuration,
  /** Whether every `503` of the plane carries `Retry-After` (`ImperativeAccountApi.UnavailableRetryAfterSeconds` unless
    * the reply names its own). */
  retryAfterOn503: Boolean)

/** The account plane under `/api/account/v1` over http4s: the five endpoints of the account protocol (login, account
  * read, token issue and revoke, logout), the imperative and indexing dispatch, and the boundary they share — exactly
  * one Host, at most one `Sec-Fetch-Site`, no query, `OriginPolicy.accountTransport`, bounded UEBA bodies. A password
  * sign-in, with imperative accounts on or off, passes the boundary, then the per-client sign-in window (a full one is
  * `429` with `Retry-After`, before the body is read), then its body is read, then its password is verified in the
  * credential gate (a full one is `503` with `Retry-After`). Session
  * cookies are host-only, `HttpOnly`, `SameSite=Strict`. Every final response carries exactly one
  * `Cache-Control: no-store`, whatever the service's responder writes; issued tokens carry `AccountScopes.Api`. A request's credential is resolved by the shared service under
  * its own configuration snapshot; transport decisions read `settings.current`.
  */
final class AccountPlane[S <: AccountSnapshot[S]](service: DeclarativeAccountService[S], settings: AccountPlaneSettings[S]) {
  import AccountPlane.*

  private final class Incoming(r: Request[IO]) extends PlaneRequest[CheckedIO] {
    private def all(name: String): Vector[String] = r.headers.headers.filter(_.name == CIString(name)).map(_.value).toVector
    def actors: Vector[String] = all(ActorHeader)
    def method: String = r.method.name
    def path: String = relative(r)
    def post: Boolean = r.method == Method.POST
    def hasEntity: Boolean = post || r.contentLength.exists(_ > 0) || r.isChunked
    def client: CheckedIO[Nothing, String] = IO(Right(settings.clientAddress(r)))
    def boundary(policy: => OriginPolicy, indexing: Boolean): CheckedIO[TransportRefusal, Unit] = IO {
      if (all("Host").size != 1 || all("Sec-Fetch-Site").size > 1) Left(BoundaryRefused(Refusal.AmbiguousHost))
      else if (r.uri.query.nonEmpty) Left(BoundaryRefused(Refusal.QueryParameters))
      else try {
        policy.accountTransport(headers(r), safeRead = r.method == Method.GET, settings.cookies)
        if (indexing && post && all("Origin").size != 1) Left(BoundaryRefused(Refusal.OriginRequired))
        else if (indexing && post && all("Content-Type").size != 1) Left(BoundaryRefused(Refusal.OneContentTypeRequired))
        else Right(())
      } catch { case refused: TransportRefusal => Left(refused) }
    }
    def bodyHeaders: CheckedIO[BoundaryRefused, Unit] = IO {
      if (r.uri.query.nonEmpty) Left(BoundaryRefused(Refusal.QueryParameters))
      else if (!UebaHttp.hasBodyType(r)) Left(BoundaryRefused(Refusal.OneContentTypeRequired))
      else if (r.contentLength.exists(_ > BodyLimit)) Left(BoundaryRefused(Refusal.BodyTooLarge))
      else Right(())
    }
    /** The body of a request whose headers `bodyHeaders` admitted. */
    def readBody: CheckedIO[BoundaryRefused | AccountFailure, Json] = r.body.take(BodyLimit.toLong + 1).compile.to(Array).timeout(settings.bodyTimeout).map { bytes =>
      if (bytes.length > BodyLimit) Left(BoundaryRefused(Refusal.BodyTooLarge))
      else try Right(AccountHttp.decode(r, bytes)) catch { case refused: AccountFailure => Left(refused) }
    }
    def emptyGet: CheckedIO[BoundaryRefused, Unit] = r.body.take(1).compile.last.timeout(settings.bodyTimeout).map { first =>
      if (first.nonEmpty || r.contentLength.exists(_ > 0)) Left(BoundaryRefused(Refusal.BodyOnGet)) else Right(())
    }
    def credential(policy: OriginPolicy): Presented =
      CredentialSelection.resolve(policy, settings.cookies, headers(r), CredentialAccept.BearerOrCookie, mutate = false)
    /** Whether the request's session cookie is `Secure`, and the session secret it presents. */
    def session(policy: OriginPolicy): (Boolean, Option[String]) = {
      val h = headers(r)
      val secure = policy.secureCookie(h)
      (secure, SessionCookie.select(h.cookie, settings.cookies.name(secure), settings.cookies.value))
    }
    def origins: Vector[String] = all("Origin")
    private def refusing[A](check: => A): CheckedIO[TransportRefusal | AccountFailure, A] =
      IO(try Right(check) catch { case refused: (TransportRefusal | AccountFailure) => Left(refused) })
    def callbackTransport(policy: => OriginPolicy, signInOrigin: Option[URI]): CheckedIO[TransportRefusal | AccountFailure, Unit] = refusing {
      if (all("Host").size != 1 || all("Sec-Fetch-Site").size > 1) throw BoundaryRefused(Refusal.AmbiguousHost)
      policy.callbackTransport(headers(r), signInOrigin)
    }
    def callbackPresented(policy: => OriginPolicy): CheckedIO[TransportRefusal | AccountFailure, PresentedCallback] =
      refusing(policy.callbackPresented(headers(r), settings.cookies, r.uri.query.renderString))
  }

  private object Accounts extends PlaneAccounts[CheckedIO] {
    type Snapshot = S
    def current: CheckedIO[AccessFailure, S] = CheckedAccess(IO(settings.current()))
    def origins(s: S): OriginPolicy = settings.origins(s)
    def resolve(select: S => Presented): CheckedIO[AccessFailure, Captured] = CheckedAccess(service.resolve(select))
    def account(caller: Captured): CheckedIO[AccessFailure, AccountView] = CheckedAccess(service.account(caller))
    def issue(caller: Captured, name: String, scopes: Vector[String], actors: Vector[String]): CheckedIO[AccessFailure, AccountIssued] =
      CheckedAccess(service.issue(caller, name, scopes, actors))
    def revoke(caller: Captured, id: String, actors: Vector[String]): CheckedIO[AccessFailure, Unit] = CheckedAccess(service.revoke(caller, id, actors))
    def logout(caller: Captured, actors: Vector[String]): CheckedIO[AccessFailure, Unit] = CheckedAccess(service.logout(caller, Some(actors)))
    def admitting[A](client: String)(attempt: LoginAttempt => CheckedIO[AccessFailure, A])(established: A => Boolean): CheckedIO[AccessFailure, Either[Duration, A]] =
      service.admitting(client)(attempt)(_.exists(established)).map(_.sequence)
    def login(attempt: LoginAttempt, login: String, password: String, previous: Option[String]): CheckedIO[AccessFailure, Option[SignedIn]] =
      CheckedAccess(service.login(attempt, login, password, previous))
    def imperativeLogin(attempt: LoginAttempt, s: S, active: ImperativeSettings, raw: Json, previous: Option[String], client: String): CheckedIO[AccessFailure, AccountReply] =
      CheckedAccess(service.imperativeLogin(attempt, s, active, raw, previous, client))
    def imperative(s: S, active: ImperativeSettings, method: String, path: String, body: Option[Json], actors: Vector[String],
        previous: Option[String], client: String): CheckedIO[AccessFailure, AccountReply] =
      CheckedAccess(service.imperativeRequest(s, active, method, path, body, actors, previous, client))
    def indexing(s: S, method: String, path: String, body: Option[Json], actors: Vector[String], previous: Option[String], client: String): CheckedIO[AccessFailure, AccountReply] =
      CheckedAccess(service.indexingRequest(s, method, path, body, actors, previous, client))
    def signInStart(s: S, request: SignInStart): CheckedIO[AccessFailure, SignInStarted] = CheckedAccess(service.signInStart(s, request))
    def signInReturn(s: S, request: SignInReturn): CheckedIO[AccessFailure, SignInAnswer] = CheckedAccess(service.signInReturn(s, request))
    def signInMethods(s: S, method: String, path: String, body: Option[Json], actors: Vector[String], previous: Option[String], client: String): CheckedIO[AccessFailure, AccountReply] =
      CheckedAccess(service.signInMethods(s, method, path, body, actors, previous, client))
  }

  private object Responses extends PlaneResponses[CheckedIO, Response[IO]] {
    def admitted(caller: Captured): CheckedIO[AccessFailure, Unit] = CheckedAccess(IO(settings.admitted(caller)))
    def delivered(response: Response[IO], current: Captured): Response[IO] = settings.delivered(response, current)
    def audit(event: AccountEvent): CheckedIO[Nothing, Unit] = settings.audit(event).map(Right(_))
    def endSession(secret: String): CheckedIO[Nothing, Unit] = settings.endSession(secret).map(Right(_))
    def ok(body: Json): Response[IO] = settings.respond(Status.Ok, body)
    def notFound: Response[IO] = settings.respond(Status.NotFound, AccountJson.failure(NotFound))
    def render(reply: AccountReply): Response[IO] = AccountReplies.render(reply, settings.respond)
    def cookie(response: Response[IO], secret: Option[String], secure: Boolean): Response[IO] =
      response.putHeaders(Header.Raw(CIString("Set-Cookie"), SessionCookie.serialize(settings.cookies.name(secure), secret, secure, settings.cookieOrder)))
    def redirect(location: String): Response[IO] = AccountReplies.redirect(location, settings.respond)
    def flowCookie(response: Response[IO], value: Option[String], secure: Boolean): Response[IO] =
      AccountReplies.adding(response, Header.Raw(CIString("Set-Cookie"), FlowCookie.serialize(settings.cookies.flow(secure), value, secure)))
    /** A refusal the plane answers itself, with `Retry-After`. */
    private def waiting(code: String, seconds: Long): Response[IO] =
      settings.respond(settings.status(code), AccountJson.failure(code)).putHeaders(Header.Raw(RetryAfter, seconds.toString))
    def unavailable: Response[IO] = waiting(Unavailable, ImperativeAccountApi.UnavailableRetryAfterSeconds)
    def limited(wait: Duration): Response[IO] = waiting(RateLimited, ImperativeAccountApi.retryAfterSeconds(wait)).withAttribute(WindowRefusal, ())
    def handled(dispatch: => CheckedIO[AccessFailure, Response[IO]]): CheckedIO[Nothing, Response[IO]] = AccountPlane.this.handled(dispatch).map(Right(_))
  }

  private val flow = CheckedModule.wire[AccountFlow[CheckedIO, Response[IO]]](new ModuleDef {
    include(AccountFlow.logic[CheckedIO, Response[IO]])
    make[PlaneAccounts[CheckedIO]].fromValue(Accounts)
    make[PlaneResponses[CheckedIO, Response[IO]]].fromValue(Responses)
  })
  private def relative(r: Request[IO]): String = r.uri.path.renderString.stripPrefix(AccountRoot)
  /** Every route's answer: a failure as the service's failure; a `503` also carries `Retry-After` where the service chose
    * so (one that already has it keeps its own). */
  private def handled(operation: => CheckedIO[AccessFailure, Response[IO]]): IO[Response[IO]] = IO.defer(operation.rethrow).handleError { error =>
    val code = AccountJson.code(settings.failureCode(error))
    settings.respond(settings.status(code), AccountJson.failure(code))
  }.map(response => if (settings.retryAfterOn503) AccountReplies.unavailableRetryAfter(response) else response)
  /** The account protocol's caching rule; a responder that already writes exactly it keeps its headers as they are. */
  private def noStore(response: Response[IO]): Response[IO] =
    if (response.headers.headers.filter(_.name == CacheControl).map(_.value) == List(NoStore)) response
    else response.removeHeader(CacheControl).putHeaders(Header.Raw(CacheControl, NoStore))

  /** Every request under `/api/account/`. */
  val routes: PartialFunction[Request[IO], IO[Response[IO]]] = {
    case r if account.isDefinedAt(r) => AccountHttp.serve(r)(account(r).map(noStore))
  }
  private def account: PartialFunction[Request[IO], IO[Response[IO]]] = {
    case r @ POST -> Root / "api" / "account" / "v1" / "login" => handled(flow.login(new Incoming(r)))
    case r @ GET -> Root / "api" / "account" / "v1" => handled(flow.account(new Incoming(r)))
    case r @ POST -> Root / "api" / "account" / "v1" / "tokens" => handled(flow.issue(new Incoming(r)))
    case r @ POST -> Root / "api" / "account" / "v1" / "tokens" / id / "revoke" => handled(flow.revoke(new Incoming(r), id))
    case r @ POST -> Root / "api" / "account" / "v1" / "logout" => handled(flow.logout(new Incoming(r)))
    case r @ POST -> Root / "api" / "account" / "v1" / "sso" / provider / "start" => handled(flow.signInStart(new Incoming(r), provider))
    // Every answer of the callback, a refusal of its boundary included, keeps its address out of the next `Referer`.
    case r @ GET -> Root / "api" / "account" / "v1" / "sso" / provider / "callback" => handled(flow.signInReturn(new Incoming(r), provider))
      .map(_.putHeaders(Header.Raw(AccountReplies.ReferrerPolicy, AccountReplies.NoReferrer)))
    case r @ GET -> Root / "api" / "account" / "v1" / "admin" / "sign-in" => handled(flow.signInMethods(new Incoming(r)))
    case r if r.uri.path.renderString.startsWith(AccountPrefix) && IndexingAccountEndpoint.route(r.method.name, relative(r)).nonEmpty => handled(flow.indexing(new Incoming(r)))
    case r if r.uri.path.renderString.startsWith(AccountPrefix) => handled(flow.imperative(new Incoming(r)))
    case r if r.uri.path.renderString.startsWith(AccountSpace) => handled(flow.unknown(new Incoming(r)))
  }
}
object AccountPlane {
  /** Marks the plane's `429` that refused a sign-in at its window: a request no account was looked up for, whose
    * response a service's own layers must not look a caller up for either. */
  val WindowRefusal: Key[Unit] = Key.newKey[SyncIO, Unit].unsafeRunSync()
  val AccountRoot = "/api/account/v1"
  private val AccountPrefix = AccountRoot + "/"
  private val AccountSpace = "/api/account/"
  val ActorHeader = "X-Account-Actor"
  private val NotFound = "not-found"
  private val RateLimited = "rate-limited"
  private val Unavailable = "unavailable"
  private val RetryAfter = CIString("Retry-After")
  private val CacheControl = CIString("Cache-Control")
  private val NoStore = "no-store"
  private val BodyLimit = AccountJson.maxBodyBytes

  /** The headers the boundary reads: the first `Host` and `Sec-Fetch-Site` (the account boundary refuses more than one). */
  def headers(r: Request[IO]): PresentedHeaders = {
    def all(name: String): Vector[String] = r.headers.headers.filter(_.name == CIString(name)).map(_.value).toVector
    PresentedHeaders(all("Host").headOption.getOrElse(""), all("Authorization"), all("Cookie"), all("Origin"), all("Sec-Fetch-Site").headOption,
      all(OriginPolicy.AccountRequestHeader))
  }
  private val SignInStartRoute = "/sso/([^/]+)/start".r
  private val SignInReturnRoute = "/sso/([^/]+)/callback".r
  private val SignInMethodsRoute = "/admin/sign-in"
  /** The three routes of provider sign-in, with the provider's name left out of the label. */
  private def signInLabel(method: Method, relative: String): Option[String] = (method, relative) match {
    case (Method.POST, SignInStartRoute(_)) => Some("account/sso/{provider}/start")
    case (Method.GET, SignInReturnRoute(_)) => Some("account/sso/{provider}/callback")
    case (Method.GET, SignInMethodsRoute) => Some("account" + SignInMethodsRoute)
    case _ => None
  }
  /** Fixed telemetry labels of the shared account endpoints. */
  def label(method: Method, path: String): Option[String] =
    Option.when(path.startsWith(AccountPrefix))(path.stripPrefix(AccountRoot)).flatMap { relative =>
      IndexingAccountEndpoint.route(method.name, relative).map("account" + _.path)
        .orElse(ImperativeAccountApi.route(method.name, relative).map("account" + _.endpoint.label))
        .orElse(signInLabel(method, relative))
    }
}
