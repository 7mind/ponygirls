package chronicle

import cats.effect.{IO,Resource}
import cats.effect.std.Supervisor
import izumi.distage.model.definition.Lifecycle
import scala.concurrent.duration.*

/** The background upkeep of the archive: a pass of the steps of [[StorageMaintenance]], one after another, after every
  * `interval`. Reads of a session and of raw files never depend on it, and no hit of a search does; on PostgreSQL a
  * semantic search can be refused `unavailable` until a pass has removed what earlier publications left
  * ([[StorageMaintenance]], ''Search''). A pass ends at its first step that fails, so a step that fails every time
  * keeps the steps after it from running. A failed pass is logged and the next one runs an interval later, so a
  * failure never ends the server. */
final class EpochMaintenance private (maintenance: StorageMaintenance,logger: logstage.IzLogger,val interval: FiniteDuration) {
  private def pass: IO[Unit] = maintenance.pruneCandidates *> maintenance.deletePurged *> maintenance.sweepUploads *> maintenance.tune *> maintenance.sweepStaged *> maintenance.retire *> maintenance.collectIndex
  /** A pass whose failure is logged: it ends only that pass. */
  private def attempt: IO[Unit] = pass.handleErrorWith { failure =>
    val error=StorageFailure.reported(failure)
    IO(logger.warn(s"epoch maintenance pass failed, next pass in $interval: $error"))
  }
}
object EpochMaintenance {
  val interval: FiniteDuration = 60.seconds
  /** What a loop waits between two passes, and how it waits: the process's own value, so that a graph can be driven
    * turn by turn without a clock. */
  final case class Schedule(interval: FiniteDuration,sleep: FiniteDuration => IO[Unit])
  object Schedule {
    val production: Schedule = Schedule(EpochMaintenance.interval,IO.sleep)
  }
  /** Runs a pass after every `interval` (waited by `sleep`) until released. */
  def resource(maintenance: StorageMaintenance,logger: logstage.IzLogger,interval: FiniteDuration,sleep: FiniteDuration => IO[Unit]): Resource[IO,EpochMaintenance] = for {
    supervisor <- Supervisor[IO](await=false)
    loop = new EpochMaintenance(maintenance,logger,interval)
    _ <- Resource.make(supervisor.supervise((sleep(interval) *> loop.attempt).foreverM))(_.cancel)
  } yield loop
}
/** The server's maintenance loop, over the port the graph binds (PostgreSQL: long background work, every transaction
  * behind the publication gate; restart-robustness spec §5). */
final class EpochMaintenanceResource(maintenance: StorageMaintenance,logger: logstage.IzLogger,schedule: EpochMaintenance.Schedule) extends Lifecycle.FromPair[IO,EpochMaintenance] {
  def acquire: IO[(EpochMaintenance,IO[Unit])] = EpochMaintenance.resource(maintenance,logger,schedule.interval,schedule.sleep).allocated
}
