package blabber.application

import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.FiniteDuration

/** The retention loop: one pass of [[ChatService.sweepRooms]] after every `interval`. A pass that changed something is
  * reported with its counts. Rooms the pass left to the next one, because the store refused their unit of work, are
  * reported by their number and the store's code: that is no failure of the pass. A failed pass is reported by the
  * store's code or else by its class name only, and the loop goes on; the next pass deletes what this one left. */
final class Sweeper(service: ChatService, time: TimeSource, interval: FiniteDuration, report: String => IO[Unit]) {
  val run: IO[Nothing] = (time.sleep(interval) *> service.sweepRooms.attempt.flatMap {
    case Right(swept) =>
      IO.whenA(swept.expired.changed)(report(s"sweep messages=${swept.expired.messages} participants=${swept.expired.participants} absent=${swept.expired.absent}")) *>
        swept.left.groupBy(_._2).toVector.sortBy(_._1.code).traverse_((refusal, rooms) => report(s"sweep left rooms=${rooms.size} code=${refusal.code}"))
    case Left(error) => report("sweep failed error=" + StoreFailures.name(error))
  }).foreverM
}
