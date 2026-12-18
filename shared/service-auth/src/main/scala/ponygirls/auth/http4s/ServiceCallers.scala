package ponygirls.auth.http4s

import cats.effect.IO
import distage.ModuleDef
import org.http4s.{Header, Request, Response}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountSnapshot, AuthPolicyGraph, CallerReads, Captured, DeclarativeAccountService}
import ponygirls.auth.boundary.{CredentialAccept, OriginPolicy, Presented, PresentedHeaders, SecureAttribute, SessionCookie, SessionCookies}
import ponygirls.runtime.CheckedIO

private[http4s] object CheckedAccess {
  def apply[A](work: => IO[A]): CheckedIO[AccessFailure, A] = IO.defer(work).map(Right(_)).recover { case refused: AccessFailure => Left(refused) }
}

/** Which kind of authenticated credential a service route serves. The other kind is refused after authentication
  * (`CallerRefusal.CredentialKindNotServed`), unlike `CredentialAccept.BearerOnly`, which refuses a session cookie before
  * any lookup. */
enum RouteCredential { case Bearer, BrowserSession, Either }
/** Whether a browser-session request of a route names its account with exactly one `X-Account-Actor` (the account
  * protocol's actor of the session owner). A bearer request never needs it. */
enum ActorRule { case Required, NotRequired }

/** How one of a service's own routes takes its caller: the credentials selection admits (`accept`), the kind the route
  * serves, whether a session cookie needs the same-origin proof of a write (`mutate`), and the actor rule. */
final case class CallerRoute(accept: CredentialAccept, serves: RouteCredential, mutate: Boolean, actor: ActorRule)

/** How strictly a service's own routes treat an ambiguous request, before the credential is selected. No default. */
enum RequestAmbiguity {
  /** The first `Host` decides (a service that counts `Host` headers does so itself); a bearer token beside the session
    * cookie of the request's security class is ambiguous, beside the other class's cookie it is not looked at. */
  case FirstHostClassCookie
  /** Exactly one `Host` (`AmbiguousHost`), and a bearer token beside a session cookie of either name is ambiguous
    * (`AmbiguousCredentials`). */
  case OneHostAnyCookie
}

/** A service's choices for its own routes: its transport values (the same as its account plane's), how strictly it treats
  * ambiguity, and what it learns of a caller (`C`: `Captured` or `Identified`). */
final case class ServiceCallerSettings[S, C](origins: S => OriginPolicy, cookies: SessionCookies, cookieOrder: SecureAttribute,
  ambiguity: RequestAmbiguity, reads: CallerReads[C])

/** The callers of a service's own routes over the shared account service. `admit` before the body, `recheck` after the
  * body and after every wait, `renewed` on the response. Refusals: `BoundaryRefused` (transport, credential selection),
  * `AccountRefused` (no such credential, the authority changed), `CallerRefused` (the route's kind and actor rules); the
  * service maps each to its own failure. */
final class ServiceCallers[S <: AccountSnapshot[S], C](service: DeclarativeAccountService[S], settings: ServiceCallerSettings[S, C]) {
  import ServiceCallers.*
  private val policy = AuthPolicyGraph.checked[CallerPolicy[CheckedIO]](new ModuleDef {
    include(CallerPolicy.logic[CheckedIO])
    make[RequestAmbiguity].fromValue(settings.ambiguity)
    make[SessionCookies].fromValue(settings.cookies)
  })
  private final class Incoming(r: Request[IO]) extends CallerRequest[CheckedIO, C] {
    def headers: PresentedHeaders = AccountPlane.headers(r)
    def hosts: Int = r.headers.headers.count(_.name == HostName)
    def actors: Vector[String] = r.headers.headers.filter(_.name == ActorName).map(_.value).toVector
    def captured(caller: C): Captured = settings.reads.captured(caller)
    def read(select: (() => OriginPolicy) => Either[TransportRefusal, Presented]): CheckedIO[AccessFailure, C] =
      CheckedAccess(settings.reads.read(service, s => select(() => settings.origins(s)).fold(throw _, identity)))
  }
  /** Before the body, in this order: the ambiguity rule, the transport and the one credential, the authority it resolves
    * to (with what `reads` names), the kind the route serves, the actor of a browser session. */
  def admit(r: Request[IO], route: CallerRoute): IO[C] = policy.admit(new Incoming(r), route).rethrow
  /** After the body or a wait, under the current configuration: the request still presents the admitted credential and
    * it still authenticates the same authority; what `reads` names is read again. */
  def recheck(r: Request[IO], route: CallerRoute, admitted: Captured): IO[C] = policy.recheck(new Incoming(r), route, admitted).rethrow
  /** The response with a browser session's cookie renewed (its persistent lifetime starts again). */
  def renewed(response: Response[IO], current: Captured): Response[IO] =
    if (!current.presented.cookie) response
    else response.putHeaders(Header.Raw(SetCookie, SessionCookie.serialize(settings.cookies.name(current.presented.secureCookie),
      Some(current.presented.secret), current.presented.secureCookie, settings.cookieOrder)))
}
object ServiceCallers {
  private val ActorName = CIString(AccountPlane.ActorHeader)
  private val HostName = CIString("Host")
  private val SetCookie = CIString("Set-Cookie")
}
