package ponygirls.auth

import distage.{ModuleDef, TagKK}
import izumi.functional.bio.{F, Monad2}
import java.time.Duration

/** A slot belongs to the window in which it was taken, even when the attempt outlives that window. */
private[auth] final case class SignInSlot[F[+_, +_]](attempt: LoginAttempt, refund: F[Nothing, Unit])

private[auth] trait SignInSlots[F[+_, +_]] {
  def take(address: String): F[Duration, SignInSlot[F]]
}

/** Only the supplied attempt is interruptible between reservation and settlement. The mask ends after settlement,
  * even if cancellation arrives after the attempt completed but before its result was lifted. */
private[auth] trait SignInAttempt[F[+_, +_], E, A] {
  def masked(run: (LoginAttempt => F[E, A]) => F[E | Duration, A]): F[E | Duration, A]
}

private[auth] trait SignInWindow[F[+_, +_]] {
  def run[E, A](address: String)(attempt: SignInAttempt[F, E, A])(established: A => Boolean): F[E | Duration, A]
}
private[auth] object SignInWindow {
  final class Impl[F[+_, +_]: Monad2](slots: SignInSlots[F]) extends SignInWindow[F] {
    def run[E, A](address: String)(attempt: SignInAttempt[F, E, A])(established: A => Boolean): F[E | Duration, A] =
      attempt.masked { run =>
        slots.take(address).flatMap { slot =>
          run(slot.attempt).flatMap(result => F.when(established(result))(slot.refund).as(result))
        }
      }
  }

  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[SignInWindow[F]].from[Impl[F]]
  }
}
