package blabber.application

import cats.effect.IO
import java.time.Instant
import scala.concurrent.duration.FiniteDuration

/** The service's only source of time: timestamps, limiter windows, presence, retention and every wait. */
trait TimeSource {
  def now: IO[Instant]
  def sleep(duration: FiniteDuration): IO[Unit]
}
object TimeSource {
  val system: TimeSource = new TimeSource {
    def now: IO[Instant] = IO.realTimeInstant
    def sleep(duration: FiniteDuration): IO[Unit] = IO.sleep(duration)
  }
}
