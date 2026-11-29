package manure

import cats.effect.IO
import java.time.{Clock,Instant,ZoneOffset}
import ponygirls.auth.{AttemptLimiter,LoginAttempt}

/** An admission for a test that calls a verifying function directly, from a window of its own on a fixed clock. */
object SignInAdmission:
  private val Client = "192.0.2.1"
  def run[A](attempt: LoginAttempt => IO[A]): IO[A] =
    new AttemptLimiter(AttemptLimiter.Capacity,AttemptLimiter.RequestsPerAddress,Clock.fixed(Instant.EPOCH,ZoneOffset.UTC))
      .signIn(Client)(attempt)(_ => false).flatMap(_.fold(_ => IO.raiseError(new IllegalStateException("a fresh sign-in window refused")),IO.pure))
