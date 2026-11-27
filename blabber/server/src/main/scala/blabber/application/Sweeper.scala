package blabber.application

import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.FiniteDuration

/** The retention loop: one pass of [[ChatService.sweep]] after every `interval`. A failed pass is reported by its class
  * name only and the loop goes on; the next pass deletes what this one left. */
final class Sweeper(service: ChatService, time: TimeSource, interval: FiniteDuration, report: String => IO[Unit]) {
  val run: IO[Nothing] = (time.sleep(interval) *> service.sweep.attempt.flatMap {
    case Right(expired) => IO.whenA(expired.messages > 0 || expired.participants > 0)(report(s"sweep messages=${expired.messages} participants=${expired.participants}"))
    case Left(error) => report("sweep failed error=" + error.getClass.getSimpleName)
  }).foreverM
}
