package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.HeldSearchVerify

/** Keep the neutral two-look verdict; the joined MongoDB lane supplies its physical evidence. */
private[mongodb] final class MongoHeldSearchVerify(lane: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit]) {
  def run(report: HeldSearchVerify.Finding => Unit): IO[Boolean] = IO.defer {
    new HeldSearchVerify(MongoHeldReading.forRun(lane), beforeSecondLook).run(report)
  }
}
