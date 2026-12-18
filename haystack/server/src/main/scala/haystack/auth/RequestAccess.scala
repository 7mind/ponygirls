package haystack.auth

import haystack.domain.Fault
import izumi.functional.bio.{Error2, F}
import ponygirls.auth.AccountFailure
import ponygirls.storage.StorageFailure

type AccessFailure = Fault | AccountFailure | StorageFailure

/** The credential and session operations used by Haystack outside the shared account plane. */
trait SessionCalls[F[+_, +_]] {
  def resolve(headers: RequestHeaders, mutate: Boolean): F[AccessFailure, Authenticated]
  def logout(captured: Authenticated): F[AccessFailure, Unit]
}

/** A bearer may identify the caller for the access log, but cannot open a live session. */
final case class LiveCaller(authenticated: Option[Authenticated]) {
  def session: Option[Authenticated] = authenticated.filter(_.cookie)
}

trait RequestAccess[F[+_, +_]] {
  def browser(caller: Authenticated): F[Fault, Unit]
  def liveCaller(headers: RequestHeaders): F[AccessFailure, LiveCaller]
  def logout(headers: RequestHeaders): F[AccessFailure, Authenticated]
  def afterWait[A](outcome: F[Nothing, A])(recheck: => F[AccessFailure, Authenticated]): F[AccessFailure, (A, Authenticated)]
}
object RequestAccess {
  final class Impl[F[+_, +_]: Error2](sessions: SessionCalls[F]) extends RequestAccess[F] {
    def browser(caller: Authenticated): F[Fault, Unit] =
      F.ifThenFail(!caller.cookie)(AccountService.fault(ponygirls.auth.AccountRefusal.BrowserSessionRequired))

    /** Missing or revoked credentials get the authoritative socket close, not a failed upgrade. Outages still fail. */
    def liveCaller(headers: RequestHeaders): F[AccessFailure, LiveCaller] =
      sessions.resolve(headers, mutate = false).map(caller => LiveCaller(Some(caller))).catchAll {
        case fault: Fault if fault.code == "unauthorized" || fault.code == "ambiguous-credentials" => F.pure(LiveCaller(None))
        case failure: AccountFailure if failure.code == "unauthorized" => F.pure(LiveCaller(None))
        case other => F.fail(other)
      }

    /** The transaction's decision is final: no recheck after ending the session. */
    def logout(headers: RequestHeaders): F[AccessFailure, Authenticated] = for {
      caller <- sessions.resolve(headers, mutate = true)
      _ <- sessions.logout(caller)
    } yield caller

    /** A check follows a completed wait even when it failed. Only a successful check releases its outcome, which
      * stays opaque to this policy: the transport alone knows how to render either kind of answer. */
    def afterWait[A](outcome: F[Nothing, A])(recheck: => F[AccessFailure, Authenticated]): F[AccessFailure, (A, Authenticated)] =
      outcome.flatMap(value => recheck.map(current => value -> current))
  }
}
