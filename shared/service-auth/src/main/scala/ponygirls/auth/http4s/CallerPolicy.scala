package ponygirls.auth.http4s

import distage.{ModuleDef, TagKK}
import izumi.functional.bio.{Error2, F}
import ponygirls.auth.{AccountFailure, AccountJson, AccountRefusal, AccountRefused, CallerRefusal, CallerRefused, Captured, Secrets}
import ponygirls.auth.boundary.{BoundaryRefused, ConfigRefused, CredentialSelection, OriginPolicy, Presented, PresentedHeaders, Refusal, SessionCookie, SessionCookies}
import ponygirls.storage.StorageFailure

private[http4s] type TransportRefusal = BoundaryRefused | ConfigRefused
private[http4s] type AccessFailure = TransportRefusal | AccountFailure | AccountRefused | StorageFailure

/** A lookup must run selection under its own snapshot, including when it reads again inside a transaction. */
private[http4s] trait CallerRequest[F[+_, +_], C] {
  def headers: PresentedHeaders
  def hosts: Int
  def actors: Vector[String]
  def read(select: (() => OriginPolicy) => Either[TransportRefusal, Presented]): F[AccessFailure, C]
  def captured(caller: C): Captured
}

private[http4s] trait CallerPolicy[F[+_, +_]] {
  def admit[C](request: CallerRequest[F, C], route: CallerRoute): F[AccessFailure | CallerRefused, C]
  def recheck[C](request: CallerRequest[F, C], route: CallerRoute, admitted: Captured): F[AccessFailure, C]
}
private[http4s] object CallerPolicy {
  private val ActorPattern = "[0-9a-f]{64}"

  def sameCredential(current: Presented, admitted: Presented): Boolean =
    current.secret == admitted.secret && current.cookie == admitted.cookie
  def sameCaller(current: Captured, admitted: Captured): Boolean =
    current.authority == admitted.authority && sameCredential(current.presented, admitted.presented)

  final class Impl[F[+_, +_]: Error2](ambiguity: RequestAmbiguity, cookies: SessionCookies) extends CallerPolicy[F] {
    private def identify[C](request: CallerRequest[F, C], route: CallerRoute): F[AccessFailure, C] = request.read { policy =>
      val headers = request.headers
      def select = try Right(CredentialSelection.resolve(policy(), cookies, headers, route.accept, route.mutate))
        catch { case refused: TransportRefusal => Left(refused) }
      ambiguity match {
        case RequestAmbiguity.FirstHostClassCookie => select
        case RequestAmbiguity.OneHostAnyCookie =>
          // Presence alone: a bearer beside duplicate cookies of one name is ambiguous before selection looks at them.
          if (request.hosts != 1) Left(BoundaryRefused(Refusal.AmbiguousHost))
          else if (headers.authorization.nonEmpty && Vector(cookies.secure, cookies.plain).exists(SessionCookie.present(headers.cookie, _)))
            Left(BoundaryRefused(Refusal.AmbiguousCredentials))
          else select
      }
    }

    def admit[C](request: CallerRequest[F, C], route: CallerRoute): F[AccessFailure | CallerRefused, C] = identify(request, route).flatMap { caller =>
      val identified = request.captured(caller)
      val browser = identified.presented.cookie
      val served = route.serves match {
        case RouteCredential.Bearer => !browser
        case RouteCredential.BrowserSession => browser
        case RouteCredential.Either => true
      }
      if (!served) F.fail(CallerRefused(CallerRefusal.CredentialKindNotServed))
      else if (browser && route.actor == ActorRule.Required) {
        val offered = request.actors
        if (offered.size != 1 || !offered.head.matches(ActorPattern)) F.fail(CallerRefused(CallerRefusal.ActorRequired))
        else if (!Secrets.equal(offered.head, AccountJson.actor(identified.authority.userId))) F.fail(CallerRefused(CallerRefusal.ActorMismatch))
        else F.pure(caller)
      } else F.pure(caller)
    }

    def recheck[C](request: CallerRequest[F, C], route: CallerRoute, admitted: Captured): F[AccessFailure, C] =
      identify(request, route).flatMap { current =>
        if (sameCaller(request.captured(current), admitted)) F.pure(current)
        else F.fail(AccountRefused(AccountRefusal.AuthorityChanged))
      }
  }

  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[CallerPolicy[F]].from[Impl[F]]
  }
}
