package blabber.auth

import blabber.domain.{AccountType, Caller, CallerCheck, CallerStanding, ConfigFault, CredentialKind, Fault, FaultReason}
import blabber.http.{Admission, Admitted, Callers, LiveHub, LiveSessions, Served}
import blabber.storage.TransferRefused
import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import distage.{ModuleDef, Tag, TagKK}
import io.circe.Json
import org.http4s.{Header, Request, Response, Status}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountEvent, AccountFailure, AccountLifecycle, AccountReads, AccountUser, Authority, Captured, AccountRefusal, AccountRefused, AccountStorage, BearerSecretPasswords, CallerReads,
  CallerRefusal, CallerRefused, ClientAddress, DeclarativeAccountService, DeclaredInstallation, Identified, ImperativeRuntime,
  IndexingPolicy, IndexingService}
import ponygirls.auth.boundary.{BoundaryRefused, CookieValue, Refusal, SecureAttribute, SessionCookies}
import ponygirls.auth.http4s.{AccountPlane, AccountPlaneSettings, AccountReplies, CallerRoute, RequestAmbiguity, ServiceCallerSettings, ServiceCallers}
import ponygirls.runtime.{CatsIOInjector, CheckedIO}
import ponygirls.storage.StorageFailure
import scala.concurrent.duration.FiniteDuration

/** Blabber's accounts on the shared module (`shared/service-auth`, "What a new service passes"): the declared users'
  * service with bearer secrets refused as passwords, its own installation of declared ids, and its lifecycle observed by
  * the live hub; the callers of its own routes (`ServiceCallers`: exactly one `Host`, a bearer token beside a session
  * cookie of either name ambiguous, the administrator read with the credential); the account plane. */
object Accounts {
  /** Session cookies: `__Host-blabber` on HTTPS, `blabber-dev` on an origin listed as plain HTTP (design 4.4). */
  val Cookies: SessionCookies = SessionCookies("__Host-blabber", "blabber-dev", CookieValue.Trimmed)

  /** `events`: the writer of the service's account events ([[AccountPlanes.audit]]). The service has no other
    * construction: with the writer, the installation of a start and of a reload ends the accounts that nobody can
    * sign in to and writes an event of each (`shared/service-auth`, "The accounts that nobody can sign in to"). */
  def service(storage: AccountStorage, current: () => BlabberAuth, runtime: ImperativeRuntime, indexing: IndexingPolicy,
    installation: DeclaredInstallation[BlabberAuth], lifecycle: AccountLifecycle, events: AccountEvent => IO[Unit]): DeclarativeAccountService[BlabberAuth] =
    new DeclarativeAccountService[BlabberAuth](storage, current, runtime, IndexingService.Blabber, indexing, BearerSecretPasswords.Refused, installation,
      lifecycle, Some(events))

  def callers(service: DeclarativeAccountService[BlabberAuth]): ServiceCallers[BlabberAuth, Identified] =
    new ServiceCallers[BlabberAuth, Identified](service, ServiceCallerSettings[BlabberAuth, Identified](_.originPolicy, Cookies, SecureAttribute.Last,
      RequestAmbiguity.OneHostAnyCookie, CallerReads.WithAdministrator))

  /** Blabber's failure for a refusal of the shared module on its own routes. `served`: the kind of credential the
    * route serves, which names what a refused caller needs. */
  private[auth] def fault(error: CredentialRefusal, served: Served): Fault = error match {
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
    case refusal: BoundaryRefused => fault(refusal, Served.Either).code.wire
    case refusal: AccountRefused => fault(refusal, Served.Either).code.wire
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

/** Only the shared credential refusals are decisions. A failed store or a refused published configuration stays
  * a failure of the request. */
private[auth] final class HttpCredentialReads(callers: ServiceCallers[BlabberAuth, Identified], published: PublishedAuth)
    extends CredentialReads[CheckedIO, Request[IO]] {
  private def read(work: IO[Identified]): CheckedIO[CredentialRefusal, Identified] =
    work.map[Either[CredentialRefusal, Identified]](Right(_)).recover {
      case refusal: BoundaryRefused => Left(refusal)
      case refusal: AccountRefused => Left(refusal)
      case refusal: CallerRefused => Left(refusal)
    }
  def admit(request: Request[IO], route: CallerRoute): CheckedIO[CredentialRefusal, Identified] = read(callers.admit(request, route))
  def recheck(request: Request[IO], route: CallerRoute, credential: Captured): CheckedIO[CredentialRefusal, Identified] =
    read(callers.recheck(request, route, credential))
  /** Only asked after ambiguity: ServiceCallers already counted exactly one Host. Validate transport with the
    * configuration published now. If a failed reload intervened there is no transport judgement to override the
    * original refusal. Neither credential is ever looked up. */
  def transport(request: Request[IO]): CheckedIO[BoundaryRefused, Unit] = IO {
    try {
      published.available.foreach(_.originPolicy.validateTransport(AccountPlane.headers(AccountCallers.uncredentialed(request))))
      Right(())
    } catch { case refusal: BoundaryRefused => Left(refusal) }
  }
}

/** The http4s edge: normalize the scheme, return the admission decision, renew the cookie on delivery. */
final class AccountCallers private[auth] (callers: ServiceCallers[BlabberAuth, Identified], policy: CallerAdmission[CheckedIO, Request[IO]]) extends Callers {
  def admit(request: Request[IO], admission: Admission): IO[Admitted] = policy.admit(AccountCallers.schemed(request), admission).rethrow
  def recheck(request: Request[IO], admission: Admission, admitted: Admitted): IO[Admitted] =
    policy.recheck(AccountCallers.schemed(request), admission, admitted).rethrow
  def delivered(response: Response[IO], admitted: Admitted): Response[IO] = callers.renewed(response, admitted.credential)
}

object AccountCallers {
  private val AuthorizationName = CIString("Authorization")
  private val CookieName = CIString("Cookie")
  private val Scheme = "Bearer "
  /** The request without its credentials: no `Authorization`, no `Cookie`. */
  def uncredentialed(request: Request[IO]): Request[IO] = request.removeHeader(AuthorizationName).removeHeader(CookieName)
  /** R49: the scheme of `Authorization` is case-insensitive (HTTP); the shared module reads `Bearer ` only, so the scheme
    * of each such header is spelled `Bearer` here, at Blabber's edge, and nothing else of the request changes. */
  def schemed(request: Request[IO]): Request[IO] =
    if (!request.headers.headers.exists(h => h.name == AuthorizationName && h.value.regionMatches(true, 0, Scheme, 0, Scheme.length) && !h.value.startsWith(Scheme))) request
    else request.withHeaders(org.http4s.Headers(request.headers.headers.map { h =>
      if (h.name == AuthorizationName && h.value.regionMatches(true, 0, Scheme, 0, Scheme.length)) Header.Raw(h.name, Scheme + h.value.substring(Scheme.length)) else h
    }))
}

/** The caller's standing as a unit of work of the chat store reads it ([[blabber.storage.ChatReads.standing]]): the
  * rule, written once for every store. `current`: the published configuration ([[PublishedAuth]]), read anew by every
  * judgement, so that the one published when a judgement is asked decides it, and a refused reload refuses it.
  *
  * The decision is that of `DeclarativeAccountService.identify`: a configured token first, decided from the
  * configuration alone; then the merged directory's issued tokens or browser sessions; the administrator flag of a
  * browser session only, and never of a bearer token. The module offers that decision only in a unit of work of its
  * own (`identify`, `standing`), which cannot be the chat store's: this is the one place Blabber composes it, from the
  * account reads of the unit that asks. */
final class Standing(current: () => BlabberAuth) {
  /** The standing judged from `reads`, the account reads of the unit of work that asks: empty once the credential no
    * longer authenticates the same account and credential, otherwise with the display name and the effective role
    * now. A store gives the reads of its own unit, so that the judgement and the unit's work are one unit of work:
    * nothing is read through a second unit, and nothing is kept from an earlier judgement. */
  def in(reads: AccountReads): CallerStanding = captured => {
    val s = current()
    val presented = captured.presented
    def displayName(users: Vector[AccountUser], id: String): Option[String] = users.find(user => user.id == id && user.enabled).map(_.displayName)
    val configured = Option.when(!presented.cookie)(s.configured.authenticate(presented.secret)).flatten
    val found: Option[Identified] = configured match {
      case Some(token) => displayName(s.users, token.userId).map(name =>
        Identified(Captured(Authority(token.userId, token.userType, token.tokenId), presented), name, administrator = false))
      case None =>
        val users = reads.directory(s.imperative, s.declared)
        val credential = if (presented.cookie) reads.browser(users, presented.secret) else reads.bearer(users, presented.secret)
        credential.flatMap(found => displayName(users, found.userId).map(name => Identified(Captured(Authority(found.userId, found.userType, found.tokenId),
          presented), name, presented.cookie && reads.administrator(s.imperative, s.declared, found.userId))))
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

/** The account plane under `/api/account/` with Blabber's choices: its cookies, the shared protocol's failure bodies with
  * the statuses of its codes, the security events as one JSON line each, the client address, `Retry-After` on a `503`.
  * The plane's sign-in window and credential gate guard every password sign-in. Live sockets are ended by credential id
  * through the service's lifecycle, not by the plane. */
object AccountPlanes {
  /** The writer of the account events: one JSON object of an event's fields on one line of `log`. The plane writes
    * the events of its replies through it, and the service those of an installation, which no reply carries. */
  def audit(log: String => IO[Unit]): AccountEvent => IO[Unit] =
    event => log(Json.obj(event.fields.map((name, value) => name -> Json.fromString(value))*).noSpaces)
  def apply(service: DeclarativeAccountService[BlabberAuth], current: () => BlabberAuth, respond: (Status, Json) => Response[IO],
    delivered: (Response[IO], ponygirls.auth.Captured) => Response[IO], bodyTimeout: FiniteDuration, audit: AccountEvent => IO[Unit]): AccountPlane[BlabberAuth] =
    new AccountPlane[BlabberAuth](service, AccountPlaneSettings[BlabberAuth](
      current = current, origins = _.originPolicy, cookies = Accounts.Cookies, cookieOrder = SecureAttribute.Last, respond = respond,
      failureCode = Accounts.accountCode, status = Accounts.accountStatus, audit = audit,
      endSession = _ => IO.unit, clientAddress = Accounts.clientAddress, admitted = _ => (), delivered = delivered, bodyTimeout = bodyTimeout,
      retryAfterOn503 = true))
  /** The plane's routes. The account protocol requires `Retry-After` on every `503`; one the plane raises outside its
    * dispatcher on a route it does not dispatch (the declared login, the account read, token issue and revocation,
    * sign-out: an unavailable database or a failed reload) gets the dispatcher's value,
    * `ImperativeAccountApi.UnavailableRetryAfterSeconds`. */
  def routes(plane: AccountPlane[BlabberAuth]): PartialFunction[Request[IO], IO[Response[IO]]] =
    plane.routes.andThen(_.map(AccountReplies.unavailableRetryAfter))
}

/** The published configuration of the accounts: what every account decision and every caller is judged against while
  * it is the published one. A refused reload publishes its failure, which every decision then raises. It exists before
  * the storage and before the account layer, which are both built over it: the layer publishes, and the storage's chat
  * units of work judge their callers under what is published when they ask. */
final class PublishedAuth(initial: BlabberAuth) {
  private val published = new java.util.concurrent.atomic.AtomicReference[Either[Throwable, BlabberAuth]](Right(initial))
  def current: BlabberAuth = published.get.fold(throw _, identity)
  private[auth] def available: Option[BlabberAuth] = published.get.toOption
  private[auth] def publish(result: Either[Throwable, BlabberAuth]): Unit = published.set(result)
}

private[auth] final class SharedDirectory(service: DeclarativeAccountService[BlabberAuth]) extends AccountDirectory[CheckedIO] {
  def install(auth: BlabberAuth): CheckedIO[InstallationFailure, Unit] = AccountLayer.checked(service.install(auth))
  def suspended(auth: BlabberAuth): CheckedIO[InstallationFailure, Int] = AccountLayer.checked(service.suspended(auth))
}

/** The account layer of the server as `Main` wires it: the published configuration (what every account decision and
  * every caller is judged against; a refused reload publishes its failure, which every decision then raises), the
  * shared service over `storage`, the callers of the routes, the live socket's origin rule and the account plane. The
  * live hub is told through the service's lifecycle once it is [[attach]]ed: a credential that
  * ended (`credentialEnded`) closes its sockets with 4401 (`LiveHub.endSession`), an account that changed
  * (`accountChanged`) has its sockets checked again (`LiveHub.accountChanged`). Before a hub is attached no socket
  * exists, and nothing is told. */
final class AccountLayer private[auth] (val service: DeclarativeAccountService[BlabberAuth], published: PublishedAuth,
    live: Deferred[IO, LiveHub], val callers: AccountCallers, val origins: AccountOrigins, plane: AccountPlane[BlabberAuth],
    configuration: AccountConfiguration[CheckedIO], private[blabber] val installation: DeclaredInstallation[BlabberAuth]) {
  val accounts: PartialFunction[Request[IO], IO[Response[IO]]] = AccountPlanes.routes(plane)
  def current: BlabberAuth = published.current
  def install(auth: BlabberAuth): IO[Int] = configuration.install(auth).rethrow
  /** The shared service owns the cancellation mask around installation, publication (failure included) and notification. */
  def reload(next: IO[BlabberAuth]): IO[Either[Throwable, BlabberAuth]] = service.reloaded(next, result => IO(published.publish(result)))
  def reloads(waitForNext: IO[Unit], next: IO[BlabberAuth]): IO[Nothing] = {
    val attempt = reload(next).map(_.left.map {
      case fault: ConfigFault => ReloadRefusal.Invalid(fault)
      case TransferRefused.RetiredWrite => ReloadRefusal.Retired
      case other => ReloadRefusal.Unavailable(other.getClass.getSimpleName)
    })
    configuration.reloads(waitForNext.map(Right(_)), attempt).rethrow
  }
  def attach(hub: LiveHub): IO[Unit] = live.complete(hub).void
}
object AccountLayer {
  private[auth] def checked[A](work: IO[A]): CheckedIO[InstallationFailure, A] =
    work.map[Either[InstallationFailure, A]](Right(_)).recover {
      case refused: ConfigFault => Left(refused)
      case refused: AccountFailure => Left(refused)
      case refused: StorageFailure => Left(refused)
      case refused: TransferRefused => Left(refused)
    }

  private[auth] def logic[F[+_, +_]: TagKK, R: Tag]: ModuleDef = new ModuleDef {
    make[DeclaredIds[F]].from[DeclaredIds.Impl[F]]
    make[CallerAdmission[F, R]].from[CallerAdmission.Impl[F, R]]
    make[AccountConfiguration[F]].from[AccountConfiguration.Impl[F]]
  }

  /** All resources (store, imperative runtime and, once attached, hub) belong to the serving scope. The account
    * graph shares one service, publication and attachment across the planes and the reload loop. */
  def create(storage: AccountStorage, declared: DirectoryInstallation, published: PublishedAuth, runtime: ImperativeRuntime,
    indexing: IndexingPolicy, respond: (Status, Json) => Response[IO], labelled: (Response[IO], String, String) => Response[IO],
    bodyTimeout: FiniteDuration, log: String => IO[Unit]): IO[AccountLayer] = {
    val graph = new ModuleDef {
      include(logic[CheckedIO, Request[IO]])
      make[PublishedAuth].fromValue(published)
      make[() => BlabberAuth].fromValue(() => published.current)
      make[String => CheckedIO[Nothing, Unit]].fromValue(line => log(line).map(Right(_)))
      make[Deferred[IO, LiveHub]].fromEffect(Deferred[IO, LiveHub])
      make[DirectoryInstallation].fromValue(declared)
      make[DeclaredUnit[CheckedIO]].from[StorageInstallation]
      make[DeclaredInstallation[BlabberAuth]].from((ids: DeclaredIds[CheckedIO]) => DeclaredInstallation.Own[BlabberAuth](s => ids.install(s).rethrow))
      // One writer of the account events, for the plane's replies and for the service's installations.
      make[AccountEvent => IO[Unit]].fromValue(AccountPlanes.audit(log))
      make[DeclarativeAccountService[BlabberAuth]].from {
        (current: () => BlabberAuth, live: Deferred[IO, LiveHub], installation: DeclaredInstallation[BlabberAuth], audit: AccountEvent => IO[Unit]) =>
          Accounts.service(storage, current, runtime, indexing, installation, AccountLifecycle.Observed(
            credentialEnded = id => live.tryGet.flatMap(_.traverse_(_.endSession(id))),
            accountChanged = id => live.tryGet.flatMap(_.traverse_(_.accountChanged(id))), log = log), audit)
      }
      make[ServiceCallers[BlabberAuth, Identified]].from((service: DeclarativeAccountService[BlabberAuth]) => Accounts.callers(service))
      make[AccountDirectory[CheckedIO]].from[SharedDirectory]
      make[CredentialReads[CheckedIO, Request[IO]]].from[HttpCredentialReads]
      make[AccountCallers]
      make[AccountOrigins]
      make[AccountPlane[BlabberAuth]].from { (service: DeclarativeAccountService[BlabberAuth], current: () => BlabberAuth, audit: AccountEvent => IO[Unit]) =>
        AccountPlanes(service, current, respond, (response, captured) => labelled(response, captured.authority.userId, captured.authority.tokenId), bodyTimeout, audit)
      }
      make[AccountLayer]
    }
    CatsIOInjector().produceGet[AccountLayer](graph).use(IO.pure)
  }
}
