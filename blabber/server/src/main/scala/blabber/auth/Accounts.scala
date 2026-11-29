package blabber.auth

import blabber.domain.{AccountType, Caller, CallerCheck, CredentialKind, Fault, FaultCode, FaultReason}
import blabber.http.{Admission, Admitted, Callers, LiveSessions, Served}
import cats.effect.{IO, Ref}
import cats.syntax.all.*
import io.circe.Json
import java.sql.Connection
import java.time.Duration
import org.http4s.{Header, Request, Response, Status}
import org.typelevel.ci.CIString
import org.typelevel.vault.Key
import ponygirls.auth.{AccountFailure, AccountLifecycle, AccountSql, AccountUser, Authority, Captured, ImperativeAccountSql, AccountRefusal, AccountRefused, AccountStorage, AttemptLimiter, BearerSecretPasswords, CallerReads,
  CallerRefusal, CallerRefused, ClientAddress, CredentialEndpoint, DeclarativeAccountService, DeclaredInstallation, Identified, ImperativeRuntime,
  IndexingPolicy, IndexingService}
import ponygirls.auth.boundary.{BoundaryRefused, ConfigRefused, CookieValue, CredentialAccept, Refusal, SecureAttribute, SessionCookies}
import ponygirls.auth.http4s.{AccountPlane, AccountPlaneSettings, ActorRule, CallerRoute, LoginAdmission, RequestAmbiguity, RouteCredential,
  ServiceCallerSettings, ServiceCallers}
import scala.concurrent.duration.FiniteDuration

/** Blabber's accounts on the shared module (`shared/service-auth`, "What a new service passes"): the declared users'
  * service with bearer secrets refused as passwords, its own installation of declared ids, and its lifecycle observed by
  * the live hub; the callers of its own routes (`ServiceCallers`: exactly one `Host`, a bearer token beside a session
  * cookie of either name ambiguous, the administrator read with the credential); the account plane. */
object Accounts {
  /** Session cookies: `__Host-blabber` on HTTPS, `blabber-dev` on an origin listed as plain HTTP (design 4.4). */
  val Cookies: SessionCookies = SessionCookies("__Host-blabber", "blabber-dev", CookieValue.Trimmed)

  def service(storage: AccountStorage, current: () => BlabberAuth, runtime: ImperativeRuntime, indexing: IndexingPolicy,
    installation: DeclaredInstallation[BlabberAuth], lifecycle: AccountLifecycle): DeclarativeAccountService[BlabberAuth] =
    new DeclarativeAccountService[BlabberAuth](storage, current, runtime, IndexingService.Blabber, indexing, BearerSecretPasswords.Refused, installation,
      lifecycle)

  def callers(service: DeclarativeAccountService[BlabberAuth]): ServiceCallers[BlabberAuth, Identified] =
    new ServiceCallers[BlabberAuth, Identified](service, ServiceCallerSettings[BlabberAuth, Identified](_.originPolicy, Cookies, SecureAttribute.Last,
      RequestAmbiguity.OneHostAnyCookie, CallerReads.WithAdministrator))

  /** Blabber's failure for a refusal of the shared module on its own routes; anything else unchanged. `served`: the kind
    * of credential the route serves, which names what a refused caller needs. */
  def fault(error: Throwable, served: Served): Throwable = error match {
    case BoundaryRefused(refusal) => refusal match {
      case Refusal.DisallowedHost => Fault.forbidden("disallowed host")
      case Refusal.AmbiguousHost => Fault.forbidden("exactly one Host required")
      case Refusal.AmbiguousOrigin | Refusal.DisallowedOrigin | Refusal.OriginHostMismatch | Refusal.OriginRequired => Fault.forbidden("disallowed origin")
      case Refusal.SameOriginProofMissing => Fault.forbidden("missing or invalid origin")
      case Refusal.BrowserSessionRequired | Refusal.CookieNotAccepted | Refusal.DuplicateSessionCookie | Refusal.AmbiguousCredentials |
           Refusal.InvalidCredentials => Fault.unauthorized
      case Refusal.QueryParameters => Fault.invalid("query parameters are not supported")
      case Refusal.JsonRequired | Refusal.OneContentTypeRequired => Fault.invalid("application/json required")
      case Refusal.BodyOnGet | Refusal.EmptyObjectRequired => Fault.invalid("invalid body")
      case Refusal.BodyTooLarge => Fault.tooLarge("request too large")
    }
    case AccountRefused(AccountRefusal.InvalidTokenScopes | AccountRefusal.ConfiguredTokenImmutable) => Fault.forbidden("not permitted")
    case AccountRefused(_) => Fault.unauthorized
    case CallerRefused(CallerRefusal.CredentialKindNotServed) => served match {
      case Served.Bearer => NeedsBearer
      case Served.BrowserSession | Served.Either => NeedsBrowser
    }
    case CallerRefused(CallerRefusal.ActorRequired) => Fault.invalid("a browser session's request needs exactly one X-Account-Actor")
    case CallerRefused(CallerRefusal.ActorMismatch) => Fault.conflict("X-Account-Actor names another account", FaultReason.ActorMismatch)
    case other => other
  }
  private val NeedsBearer = Fault.forbidden("this operation needs a bearer token")
  private val NeedsBrowser = Fault.forbidden("this operation needs a browser session")

  private def accountType(wire: String): AccountType = AccountType.values.find(_.wire == wire)
    .getOrElse(throw new IllegalStateException("account invariant: an account type the configuration does not admit"))
  /** The caller of a credential the shared module identified: the account, the kind of the credential, its id, the
    * display name of the directory entry and the effective administrator flag (never for a bearer token); `check` reads
    * it again inside a chat transaction. */
  def caller(identified: Identified, check: CallerCheck): Caller = {
    val authority = identified.captured.authority
    val browser = identified.captured.presented.cookie
    Caller(authority.userId, accountType(authority.userType), identified.displayName, if (browser) CredentialKind.BrowserSession else CredentialKind.Bearer,
      authority.tokenId, identified.administrator && browser, check)
  }

  /** The account protocol's failure code of an error on the account plane (the shared protocol's body and statuses). */
  def accountCode(error: Throwable): String = error match {
    case AccountFailure(code) => code
    case fault: Fault => fault.code.wire
    case BoundaryRefused(_) | AccountRefused(_) => Accounts.fault(error, Served.Either) match {
      case fault: Fault => fault.code.wire
      case _ => "unavailable"
    }
    case _ => "unavailable"
  }
  def accountStatus(code: String): Status = code match {
    case "unauthorized" | "totp-required" => Status.Unauthorized
    case "forbidden" | "pending-approval" | "proof-rejected" => Status.Forbidden
    case "not-found" => Status.NotFound
    case "conflict" | "username-unavailable" => Status.Conflict
    case "rate-limited" => Status.TooManyRequests
    case "too-large" => Status.PayloadTooLarge
    case "unavailable" => Status.ServiceUnavailable
    case _ => Status.BadRequest
  }
  /** The socket peer, or the right-most `X-Forwarded-For` element when the peer is the local reverse proxy. */
  def clientAddress(r: Request[IO]): String =
    ClientAddress.resolve(r.remoteAddr.fold(UnknownPeer)(_.toString), r.headers.headers.filter(_.name == CIString("X-Forwarded-For")).map(_.value).toVector,
      peer => scala.util.Try(java.net.InetAddress.ofLiteral(peer).isLoopbackAddress).getOrElse(false))
  private val UnknownPeer = "unknown"
}

/** The callers of Blabber's own routes through the shared `ServiceCallers`: each route's kind of credential, the same-origin
  * proof of a write, the actor rule; the shared `recheck` after the body and after every wait; the cookie renewed on the
  * response. */
final class AccountCallers(callers: ServiceCallers[BlabberAuth, Identified], standing: TransactionStanding) extends Callers {
  private def route(admission: Admission): CallerRoute = CallerRoute(CredentialAccept.BearerOrCookie, admission.served match {
    case Served.Bearer => RouteCredential.Bearer
    case Served.BrowserSession => RouteCredential.BrowserSession
    case Served.Either => RouteCredential.Either
  }, admission.write, if (admission.actor) ActorRule.Required else ActorRule.NotRequired)
  /** The caller, read again in a chat transaction through `standing`: the same account and credential, the role now. */
  private def check(captured: Captured): CallerCheck = new CallerCheck {
    def current(caller: Caller, connection: Option[Connection]): Caller =
      standing.standing(connection, captured).fold(throw Fault.unauthorized)(Accounts.caller(_, this))
  }
  private def admitted(identified: Identified): Admitted = Admitted(Accounts.caller(identified, check(identified.captured)), identified.captured)
  private def faults(admission: Admission)(work: IO[Identified]): IO[Admitted] =
    work.adaptError { case error => Accounts.fault(error, admission.served) }.map(admitted)
  /** R50 after the transport rule: the shared module refuses a bearer token beside a session cookie before it validates
    * `Host` and `Origin`, so such a request is judged again without either credential, which validates the transport and
    * evaluates no credential. Its transport refusal is the answer (`forbidden`, as for any other request); otherwise the
    * two credentials are (`unauthorized`). */
  def admit(request: Request[IO], admission: Admission): IO[Admitted] = faults(admission) {
    val schemed = AccountCallers.schemed(request)
    callers.admit(schemed, route(admission)).recoverWith { case ambiguous @ BoundaryRefused(Refusal.AmbiguousCredentials) =>
      callers.admit(AccountCallers.uncredentialed(schemed), route(admission)).attempt.flatMap {
        case Left(transport @ BoundaryRefused(refusal)) if refusal != Refusal.InvalidCredentials => IO.raiseError(transport)
        case _ => IO.raiseError(ambiguous)
      }
    }
  }
  def recheck(request: Request[IO], admission: Admission, admitted: Admitted): IO[Admitted] =
    faults(admission)(callers.recheck(AccountCallers.schemed(request), route(admission), admitted.credential))
  def delivered(response: Response[IO], admitted: Admitted): Response[IO] = callers.renewed(response, admitted.credential)
}

object AccountCallers {
  private val AuthorizationName = CIString("Authorization")
  private val CookieName = CIString("Cookie")
  private val Scheme = "Bearer "
  /** R49: the scheme of `Authorization` is case-insensitive (HTTP); the shared module reads `Bearer ` only, so the scheme
    * of each such header is spelled `Bearer` here, at Blabber's edge, and nothing else of the request changes. */
  /** The request without its credentials: no `Authorization`, no `Cookie`. */
  def uncredentialed(request: Request[IO]): Request[IO] = request.removeHeader(AuthorizationName).removeHeader(CookieName)
  def schemed(request: Request[IO]): Request[IO] =
    if (!request.headers.headers.exists(h => h.name == AuthorizationName && h.value.regionMatches(true, 0, Scheme, 0, Scheme.length) && !h.value.startsWith(Scheme))) request
    else request.withHeaders(org.http4s.Headers(request.headers.headers.map { h =>
      if (h.name == AuthorizationName && h.value.regionMatches(true, 0, Scheme, 0, Scheme.length)) Header.Raw(h.name, Scheme + h.value.substring(Scheme.length)) else h
    }))
}

/** A credential's standing read on the connection of a chat store's transaction (the caller's [[CallerCheck]]): empty once
  * it no longer authenticates the same account and credential, otherwise with the display name and the effective role
  * now. */
trait TransactionStanding {
  def standing(connection: Option[Connection], captured: Captured): Option[Identified]
}

/** [[TransactionStanding]] on the transaction's connection to the shared tables, under the published configuration: the
  * decision of `DeclarativeAccountService.identify` (a configured token first, then the merged directory's issued
  * tokens or browser sessions, the administrator flag of a browser session by `ImperativeAccountSql.administrator`)
  * from the module's connection-level reads. The module offers that decision only in a transaction of its own
  * (`identify`, `standing`), which cannot be the chat store's: this is the one place Blabber composes it. */
final class SqlStanding(current: () => BlabberAuth) extends TransactionStanding {
  def standing(connection: Option[Connection], captured: Captured): Option[Identified] = {
    val c = connection.getOrElse(throw new IllegalStateException("account invariant: a chat transaction without a connection to the account tables"))
    val s = current()
    val presented = captured.presented
    def displayName(users: Vector[AccountUser], id: String): Option[String] = users.find(user => user.id == id && user.enabled).map(_.displayName)
    val configured = Option.when(!presented.cookie)(s.configured.authenticate(presented.secret)).flatten
    val found: Option[Identified] = configured match {
      case Some(token) => displayName(s.users, token.userId).map(name =>
        Identified(Captured(Authority(token.userId, token.userType, token.tokenId), presented), name, administrator = false))
      case None =>
        val users = ImperativeAccountSql.directory(c, s.imperative, s.declared)
        val credential = if (presented.cookie) AccountSql.browser(c, users, presented.secret) else AccountSql.bearer(c, users, presented.secret)
        credential.flatMap(found => displayName(users, found.userId).map(name => Identified(Captured(Authority(found.userId, found.userType, found.tokenId),
          presented), name, presented.cookie && ImperativeAccountSql.administrator(c, s.imperative, s.declared, found.userId))))
    }
    found.filter(_.captured.authority == captured.authority)
  }
}

/** The origin rules of the published configuration (design 4.5) where no credential is read: the live socket's (the one
  * `Origin` of an upgrade is one of `allowedOrigins`) and the page's files' (exactly one `Host` and the shared transport
  * rule, `OriginPolicy.validateTransport`). */
final class AccountOrigins(current: () => BlabberAuth) extends LiveSessions with blabber.http.PageTransport {
  def allowsOrigin(origin: String): Boolean = current().config.allowedOrigins.contains(origin)
  def admits(request: Request[IO]): Boolean =
    request.headers.headers.count(_.name == CIString("Host")) == 1 &&
      (try { current().originPolicy.validateTransport(AccountPlane.headers(request)); true } catch { case _: BoundaryRefused => false })
}

/** The guard of a declared user's password login on the account plane (design 4.6): the shared per-address window of
  * `AttemptLimiter` (10 attempts a minute per client address). Blabber's contract requires `Retry-After` on every `429`;
  * the plane adds it only to a dispatcher's reply, so the guard leaves the wait in an attribute of the request that
  * [[routes]] put there, and [[routes]] writes it on the guard's answer. The account protocol requires it on every `503`
  * too; one the plane raises outside its dispatcher on a route it does not dispatch (the declared login, the account
  * read, token issue and revocation, sign-out: an unavailable database or a failed reload) gets the dispatcher's
  * value, `ImperativeAccountApi.UnavailableRetryAfterSeconds`. */
final class LoginGuard(limiter: AttemptLimiter) {
  import LoginGuard.*
  val admission: LoginAdmission = LoginAdmission.Guarded(r =>
    IO(limiter.request(Accounts.clientAddress(r), CredentialEndpoint.Login)).flatMap {
      case None => IO.unit
      case Some(wait) => r.attributes.lookup(Waited).traverse_(_.set(Some(wait))) *> IO.raiseError(Limited)
    })
  /** The plane's routes, with `Retry-After` on the guard's `429`. */
  def routes(plane: AccountPlane[BlabberAuth]): PartialFunction[Request[IO], IO[Response[IO]]] = {
    case request if plane.routes.isDefinedAt(request) =>
      Ref.of[IO, Option[Duration]](None).flatMap { waited =>
        plane.routes(request.withAttribute(Waited, waited)).flatMap { response =>
          if (response.headers.get(RetryAfter).nonEmpty) IO.pure(response)
          else if (response.status == Status.TooManyRequests) waited.get.map(_.fold(response)(wait => response.putHeaders(Header.Raw(RetryAfter, seconds(wait).toString))))
          else if (response.status == Status.ServiceUnavailable)
            IO.pure(response.putHeaders(Header.Raw(RetryAfter, ponygirls.auth.ImperativeAccountApi.UnavailableRetryAfterSeconds.toString)))
          else IO.pure(response)
        }
      }
  }
}
object LoginGuard {
  private val Waited: Key[Ref[IO, Option[Duration]]] = Key.newKey[cats.effect.SyncIO, Ref[IO, Option[Duration]]].unsafeRunSync()
  private val RetryAfter = CIString("Retry-After")
  private val Limited = Fault(FaultCode.RateLimited, "too many sign-in attempts", None, None)
  /** Whole seconds, rounded up, at least one (the contract's `Retry-After`). */
  def seconds(wait: Duration): Long = math.max(1L, wait.getSeconds + (if (wait.getNano > 0) 1L else 0L))
}

/** The account plane under `/api/account/` with Blabber's choices: its cookies, the shared protocol's failure bodies with
  * the statuses of its codes, the security events as one JSON line each, the client address, `Retry-After` on a `503`,
  * the login guard. Live sockets are ended by credential id through the service's lifecycle, not by the plane. */
object AccountPlanes {
  def apply(service: DeclarativeAccountService[BlabberAuth], current: () => BlabberAuth, guard: LoginGuard, respond: (Status, Json) => Response[IO],
    delivered: (Response[IO], ponygirls.auth.Captured) => Response[IO], bodyTimeout: FiniteDuration, log: String => IO[Unit]): AccountPlane[BlabberAuth] =
    new AccountPlane[BlabberAuth](service, AccountPlaneSettings[BlabberAuth](
      current = current, origins = _.originPolicy, cookies = Accounts.Cookies, cookieOrder = SecureAttribute.Last, respond = respond,
      failureCode = Accounts.accountCode, status = Accounts.accountStatus,
      audit = event => log(Json.obj(event.fields.map((name, value) => name -> Json.fromString(value))*).noSpaces),
      endSession = _ => IO.unit, clientAddress = Accounts.clientAddress, admitted = _ => (), delivered = delivered, bodyTimeout = bodyTimeout,
      retryAfterOn503 = true, loginAdmission = guard.admission))
}

/** The account layer of the server as `Main` wires it: the published configuration (what every account decision and
  * every caller is judged against; a refused reload publishes its failure, which every decision then raises), the
  * shared service over `storage`, the callers of the routes, the live socket's origin rule and the account plane with
  * the login guard. The live hub is told through the service's lifecycle once it is [[attach]]ed: a credential that
  * ended (`credentialEnded`) closes its sockets with 4401 (`LiveHub.endSession`), an account that changed
  * (`accountChanged`) has its sockets checked again (`LiveHub.accountChanged`). Before a hub is attached no socket
  * exists, and nothing is told. */
final class AccountLayer private (val service: DeclarativeAccountService[BlabberAuth], published: java.util.concurrent.atomic.AtomicReference[Either[Throwable, BlabberAuth]],
    live: cats.effect.Deferred[IO, blabber.http.LiveHub], val callers: AccountCallers, val origins: AccountOrigins,
    val accounts: PartialFunction[Request[IO], IO[Response[IO]]]) {
  def current: BlabberAuth = published.get.fold(throw _, identity)
  /** At start: installs the configuration; how many imperative accounts the master switch being off suspends. */
  def install(auth: BlabberAuth): IO[Int] = service.install(auth) *> service.suspended(auth)
  /** One reload of `next`: installed, published (a failure included), then told. */
  def reload(next: IO[BlabberAuth]): IO[Either[Throwable, BlabberAuth]] = service.reloaded(next, result => IO(published.set(result)))
  def attach(hub: blabber.http.LiveHub): IO[Unit] = live.complete(hub).void
}
object AccountLayer {
  /** `respond`: the service's JSON answer; `labelled`: the account-plane response with the account and credential the
    * request log names; `log`: the lifecycle's failures, reinstatements and security events, one line each. */
  /** `standing`: how a caller is read in a chat transaction, over the service and the published configuration
    * ([[SqlStanding]] where the chat store and the shared tables are one database). */
  def create(storage: AccountStorage, installation: DeclaredInstallation[BlabberAuth], initial: BlabberAuth, runtime: ImperativeRuntime,
    indexing: IndexingPolicy, limiter: AttemptLimiter, respond: (Status, Json) => Response[IO], labelled: (Response[IO], String, String) => Response[IO],
    bodyTimeout: FiniteDuration, standing: (DeclarativeAccountService[BlabberAuth], () => BlabberAuth) => TransactionStanding,
    log: String => IO[Unit]): IO[AccountLayer] = cats.effect.Deferred[IO, blabber.http.LiveHub].map { live =>
    val published = new java.util.concurrent.atomic.AtomicReference[Either[Throwable, BlabberAuth]](Right(initial))
    val current: () => BlabberAuth = () => published.get.fold(throw _, identity)
    val lifecycle = AccountLifecycle.Observed(
      credentialEnded = id => live.tryGet.flatMap(_.traverse_(_.endSession(id))),
      accountChanged = id => live.tryGet.flatMap(_.traverse_(_.accountChanged(id))),
      log = log)
    val service = Accounts.service(storage, current, runtime, indexing, installation, lifecycle)
    val guard = new LoginGuard(limiter)
    val plane = AccountPlanes(service, current, guard, respond, (response, captured) => labelled(response, captured.authority.userId, captured.authority.tokenId),
      bodyTimeout, log)
    new AccountLayer(service, published, live, new AccountCallers(Accounts.callers(service), standing(service, current)), new AccountOrigins(current),
      guard.routes(plane))
  }
}
