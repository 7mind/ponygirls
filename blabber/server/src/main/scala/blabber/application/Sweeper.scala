package blabber.application

import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.FiniteDuration

/** The retention loop: one pass of [[ChatService.sweep]] after every `interval`. A pass that changed something is reported
  * with its counts; a failed pass is reported by its class name only and the loop goes on; the next pass deletes what
  * this one left. */
final class Sweeper(service: ChatService, time: TimeSource, interval: FiniteDuration, report: String => IO[Unit]) {
  val run: IO[Nothing] = (time.sleep(interval) *> service.sweep.attempt.flatMap {
    case Right(expired) =>
      IO.whenA(expired.changed)(report(s"sweep messages=${expired.messages} participants=${expired.participants} absent=${expired.absent}"))
    case Left(error) => report("sweep failed error=" + error.getClass.getSimpleName)
  }).foreverM
}
