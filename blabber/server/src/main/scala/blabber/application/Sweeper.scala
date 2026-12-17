package blabber.application

import izumi.functional.bio.{Error2, F}

/** A background pass has no request to fail. Its supervisor also observes defects, by class name only, without
  * turning them into retryable store failures or intercepting cancellation. */
final case class SweepFailure(name: String)
trait SweepSupervisor[F[+_, +_]] {
  def observe(pass: F[ChatFailure, Swept]): F[SweepFailure, Swept]
}

/** The retention loop: one pass of [[ChatService.sweepRooms]] after every interval. A pass that changed something is
  * reported with its counts. Rooms the pass left to the next one, because the store refused their unit of work, are
  * reported by their number and the store's code: that is no failure of the pass. A failed pass is reported by the
  * store's code or else by its class name only, and the loop goes on; the next pass deletes what this one left. */
trait Sweeper[F[+_, +_]] {
  def run: F[Nothing, Nothing]
}
object Sweeper {
  final class Impl[F[+_, +_]: Error2](service: ChatService[F], time: ChatClock[F], settings: ChatSettings, notices: ChatNotices[F],
    supervisor: SweepSupervisor[F]) extends Sweeper[F] {
    private def report(swept: Swept): F[Nothing, Unit] =
      F.when(swept.expired.changed)(notices.report(s"sweep messages=${swept.expired.messages} participants=${swept.expired.participants} absent=${swept.expired.absent}")) *>
        F.traverse_(swept.left.groupBy(_._2).toVector.sortBy(_._1.code)) { (refusal, rooms) =>
          notices.report(s"sweep left rooms=${rooms.size} code=${refusal.code}")
        }

    def run: F[Nothing, Nothing] = time.sleep(settings.sweepInterval).flatMap { _ =>
      supervisor.observe(service.sweepRooms).redeem(error => notices.report("sweep failed error=" + error.name), report)
    }.flatMap(_ => run)
  }
}
