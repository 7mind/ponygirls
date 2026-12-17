package blabber.auth

import blabber.domain.{Caller, CallerCheck, CallerStanding, ConfigFault, Fault}
import blabber.http.{Admission, Admitted, Served}
import blabber.storage.TransferRefused
import izumi.functional.bio.{Error2, F}
import ponygirls.auth.{AccountFailure, AccountRefused, CallerRefused, Captured, Identified}
import ponygirls.auth.boundary.{BoundaryRefused, CredentialAccept, Refusal}
import ponygirls.auth.http4s.{ActorRule, CallerRoute, RouteCredential}
import ponygirls.storage.StorageFailure

private[auth] type CredentialRefusal = BoundaryRefused | AccountRefused | CallerRefused

/** A credential read under one published configuration, and a transport-only judgement with neither credential. */
private[auth] trait CredentialReads[F[+_, +_], R] {
  def admit(request: R, route: CallerRoute): F[CredentialRefusal, Identified]
  def transport(request: R): F[BoundaryRefused, Unit]
  def recheck(request: R, route: CallerRoute, credential: Captured): F[CredentialRefusal, Identified]
}

private[auth] trait CallerAdmission[F[+_, +_], R] {
  def admit(request: R, admission: Admission): F[Fault, Admitted]
  def recheck(request: R, admission: Admission, admitted: Admitted): F[Fault, Admitted]
}
private[auth] object CallerAdmission {
  private def route(admission: Admission): CallerRoute = CallerRoute(CredentialAccept.BearerOrCookie, admission.served match {
    case Served.Bearer => RouteCredential.Bearer
    case Served.BrowserSession => RouteCredential.BrowserSession
    case Served.Either => RouteCredential.Either
  }, admission.write, if (admission.actor) ActorRule.Required else ActorRule.NotRequired)

  /** The caller, read again in a chat transaction through that transaction's `standing`: the same account and
    * credential, the role now. A refusal aborts that unit. */
  private def check(captured: Captured): CallerCheck = new CallerCheck {
    def current(caller: Caller, standing: CallerStanding): Caller =
      standing.of(captured).fold(throw Fault.unauthorized)(Accounts.caller(_, this))
  }
  private def admitted(identified: Identified): Admitted = Admitted(Accounts.caller(identified, check(identified.captured)), identified.captured)

  final class Impl[F[+_, +_]: Error2, R](reads: CredentialReads[F, R]) extends CallerAdmission[F, R] {
    /** R50: the shared module may refuse ambiguity before judging transport. A refusal of the transport takes
      * precedence; otherwise, even if a reload intervened, the ambiguous request is still unauthorized. */
    def admit(request: R, admission: Admission): F[Fault, Admitted] =
      reads.admit(request, route(admission)).catchAll {
        case ambiguous @ BoundaryRefused(Refusal.AmbiguousCredentials) => reads.transport(request).flatMap(_ => F.fail(ambiguous))
        case other => F.fail(other)
      }.leftMap(Accounts.fault(_, admission.served)).map(admitted)

    def recheck(request: R, admission: Admission, before: Admitted): F[Fault, Admitted] =
      reads.recheck(request, route(admission), before.credential).leftMap(Accounts.fault(_, admission.served)).map(admitted)
  }
}

private[auth] type InstallationFailure = ConfigFault | AccountFailure | StorageFailure | TransferRefused

private[auth] trait AccountDirectory[F[+_, +_]] {
  def install(auth: BlabberAuth): F[InstallationFailure, Unit]
  def suspended(auth: BlabberAuth): F[InstallationFailure, Int]
}

/** A refused reload has already been published by the account service. Only a fixed configuration diagnostic,
  * the retirement refusal or the class name of another failure may reach the service log. */
private[auth] enum ReloadRefusal {
  case Invalid(fault: ConfigFault)
  case Retired
  case Unavailable(kind: String)

  def description: String = this match {
    case Invalid(fault) => fault.message
    case Retired => TransferRefused.RetiredWrite.text
    case Unavailable(kind) => kind
  }
}

private[auth] trait AccountConfiguration[F[+_, +_]] {
  def install(auth: BlabberAuth): F[InstallationFailure, Int]
  def reloads(waitForNext: F[Nothing, Unit], reload: F[ReloadRefusal, BlabberAuth]): F[Nothing, Nothing]
}
private[auth] object AccountConfiguration {
  final class Impl[F[+_, +_]: Error2](directory: AccountDirectory[F], notice: String => F[Nothing, Unit]) extends AccountConfiguration[F] {
    def install(auth: BlabberAuth): F[InstallationFailure, Int] = directory.install(auth).flatMap(_ => directory.suspended(auth))

    /** Wait before every attempt. Log a transition once, after publication and notification, never the input. */
    def reloads(waitForNext: F[Nothing, Unit], reload: F[ReloadRefusal, BlabberAuth]): F[Nothing, Nothing] = {
      def loop(refused: Option[String]): F[Nothing, Nothing] = waitForNext.flatMap { _ =>
        reload.attempt.flatMap { result =>
          val now = result.left.toOption.map(_.description)
          F.when(now != refused)(now.fold(notice("accounts: configuration reload applied"))(text => notice(s"accounts: configuration reload refused: $text")))
            .flatMap(_ => loop(now))
        }
      }
      loop(None)
    }
  }
}
