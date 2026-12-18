package chronicle

import cats.effect.{IO,Resource}
import cats.effect.std.Supervisor
import distage.{Activation,Axis,Lifecycle,ModuleDef,TagKK}
import izumi.functional.bio.SyncSafe2
import logstage.{IzLogger,LogIO2}
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.*

/** The background upkeep of the archive: a pass of the steps of [[StorageMaintenance]], one after another, after every
  * `interval`. Reads of a session and of raw files never depend on it, and no hit of a search does; on PostgreSQL a
  * semantic search can be refused `unavailable` until a pass has removed what earlier publications left
  * ([[StorageMaintenance]], ''Search''). A pass ends at its first step that fails, so a step that fails every time
  * keeps the steps after it from running. A failed pass is logged and the next one runs an interval later, so a
  * failure never ends the server. */
final class EpochMaintenance private (val interval: FiniteDuration)
object EpochMaintenance {
  val interval: FiniteDuration = 60.seconds
  /** What a loop waits between two passes, and how it waits: the process's own value, so that a graph can be driven
    * turn by turn without a clock. */
  final case class Schedule(interval: FiniteDuration,sleep: FiniteDuration => IO[Unit])
  object Schedule {
    val production: Schedule = Schedule(EpochMaintenance.interval,IO.sleep)
  }
  /** Runs a pass after every `interval` (waited by `sleep`) until released. */
  def resource(maintenance: StorageMaintenance,logger: IzLogger,interval: FiniteDuration,sleep: FiniteDuration => IO[Unit]): Resource[IO,EpochMaintenance] =
    ChronicleInjector().produceGet[EpochMaintenance](EpochMaintenanceModule ++ new ModuleDef {
      include(EpochTicks.withManual(Schedule(interval,sleep)))
      make[StorageMaintenance].fromValue(maintenance)
      make[IzLogger].fromValue(logger)
    },Activation(EpochTicks -> EpochTicks.Manual)).toCats[IO]

  private[chronicle] def running(loop: MaintenanceLoop[CheckedIO]): Resource[IO,EpochMaintenance] = for {
    supervisor <- Supervisor[IO](await=false)
    _ <- Resource.make(supervisor.supervise(loop.run.void))(_.cancel)
  } yield new EpochMaintenance(loop.interval)
}

/** Serving has only the real wait. A caller that drives the loop turn by turn supplies the other choice. */
private[chronicle] object EpochTicks extends Axis {
  case object Real extends AxisChoiceDef
  case object Manual extends AxisChoiceDef

  val production: ModuleDef = new ModuleDef {
    make[EpochMaintenance.Schedule].tagged(Real).fromValue(EpochMaintenance.Schedule.production)
  }
  def withManual(schedule: EpochMaintenance.Schedule): ModuleDef = new ModuleDef {
    include(production)
    make[EpochMaintenance.Schedule].tagged(Manual).fromValue(schedule)
  }
}

private[chronicle] object EpochMaintenanceModule extends ModuleDef {
  include(application[CheckedIO])
  make[LogIO2[CheckedIO]].from((logger: IzLogger) => logging(logger))
  make[MaintenanceLoop.Steps[CheckedIO]].from[MaintenanceSteps]
  make[MaintenanceLoop.Schedule[CheckedIO]].from[MaintenanceSchedule]
  make[EpochMaintenance].fromResource[EpochMaintenanceResource]

  private def application[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[MaintenanceLoop[F]].from[MaintenanceLoop.Impl[F]]
  }

  def logging(logger: IzLogger): LogIO2[CheckedIO] = {
    given SyncSafe2[CheckedIO] with {
      def syncSafe[A](action: => A): CheckedIO[Nothing,A] = IO(Right(action))
    }
    LogIO2.fromLogger[CheckedIO](logger)
  }
}

private final class MaintenanceSteps(maintenance: StorageMaintenance) extends MaintenanceLoop.Steps[CheckedIO] {
  import MaintenanceLoop.Step
  def perform(step: Step): CheckedIO[StoreUnits.Failure,Unit] = StoreUnits.checked(step match {
    case Step.PruneCandidates => maintenance.pruneCandidates
    case Step.DeletePurged => maintenance.deletePurged
    case Step.SweepUploads => maintenance.sweepUploads
    case Step.Tune => maintenance.tune
    case Step.SweepStaged => maintenance.sweepStaged
    case Step.Retire => maintenance.retire
    case Step.CollectIndex => maintenance.collectIndex
  })
}

private final class MaintenanceSchedule(schedule: EpochMaintenance.Schedule) extends MaintenanceLoop.Schedule[CheckedIO] {
  def interval: FiniteDuration = schedule.interval
  def next: CheckedIO[Nothing,Unit] = schedule.sleep(interval).map(Right(_))
  // The supervisor logs even a defect of a pass. Neither cancellation nor a failed sleep is a failed pass.
  def reportDefects(pass: CheckedIO[StoreUnits.Failure,Unit],log: LogIO2[CheckedIO]): CheckedIO[StoreUnits.Failure,Unit] =
    pass.handleErrorWith(error => MaintenanceLoop.failed(log,interval,error))
}
/** The server's maintenance loop, over the port the graph binds (PostgreSQL: long background work, every transaction
  * behind the publication gate; restart-robustness spec §5). */
private[chronicle] final class EpochMaintenanceResource(loop: MaintenanceLoop[CheckedIO]) extends Lifecycle.FromPair[IO,EpochMaintenance] {
  def acquire: IO[(EpochMaintenance,IO[Unit])] = EpochMaintenance.running(loop).allocated
}
