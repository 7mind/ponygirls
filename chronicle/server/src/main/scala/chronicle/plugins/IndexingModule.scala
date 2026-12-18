package chronicle.plugins

import cats.effect.{IO,Resource}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import chronicle.*
import chronicle.IndexingService.{Cause,Failure,StagedFailure,WorkerFault}
import distage.{ModuleDef,TagKK}
import izumi.functional.bio.SyncSafe2
import java.time.Instant
import java.util.UUID
import logstage.{IzLogger,LogIO2}
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.{Deadline,FiniteDuration}

/** WorkerArchive, the model clients, their admission and their telemetry are the ones selected for
  * this process. In particular a PostgreSQL worker must not use the foreground SessionArchive. */
private[chronicle] object IndexingModule extends ModuleDef {
  include(logic[CheckedIO])
  make[Worker.CoolDown].fromValue(Worker.CoolDown.production)
  make[StoreUnits.Repeats].fromValue(StoreUnits.Repeats.production)
  make[IndexingService.Archive[CheckedIO]].from[BlockingArchive]
  make[IndexingService.Models[CheckedIO]].from[GuardedModels]
  make[IndexingService.Admission[CheckedIO]].from[ModelPermits]
  make[IndexingService.Runtime[CheckedIO]].from[WorkerRuntime]
  make[LogIO2[CheckedIO]].from((logger: IzLogger,runtime: IndexingService.Runtime[CheckedIO]) => log(logger,runtime))
  make[Worker]

  private def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[IndexingService[F]].from[IndexingWorker[F]]
  }

  private def log(logger: IzLogger,sync: SyncSafe2[CheckedIO]): LogIO2[CheckedIO] =
    LogIO2.fromLogger[CheckedIO](logger)(using sync)
}

/** Errors cross in both directions. In particular a failed dispatch guard must *fail* its model
  * call, not look like a successful value to a mark or a telemetry finalizer. A typed failure of
  * one infinite lane must likewise fail the parallel join, not wait forever for its siblings. */
private object WorkerBoundary {
  def cause(error: Throwable): Cause = error match {
    case known: Cause => known
    case fault => new WorkerFault(fault)
  }
  def run[E <: Throwable,A](work: CheckedIO[E,A]): IO[A] = work.flatMap {
    case Left(fault: WorkerFault) => IO.raiseError(fault.original)
    case result => IO.fromEither(result)
  }
  def tried[A](work: IO[A]): CheckedIO[Cause,A] = work.attempt.map(_.left.map(cause))
  def staged[A](work: IO[A]): CheckedIO[Failure,A] = work.attempt.map(_.left.map {
    case failure: StagedFailure => failure
    case error => cause(error)
  })
}

private final class BlockingArchive(selected: WorkerArchive,config: Config,snapshots: SnapshotAdmission) extends IndexingService.Archive[CheckedIO] {
  def apply[A](operation: SessionArchive => A): CheckedIO[Cause,A] = read(operation(selected.archive))
  def read[A](source: => A): CheckedIO[Cause,A] = WorkerBoundary.tried(IO.blocking(source))
  def fetching(use: MessageFetch => CheckedIO[Failure,Unit]): CheckedIO[Failure,Unit] =
    WorkerBoundary.staged(Dispatcher.sequential[IO](await=true).use { dispatcher =>
      WorkerBoundary.run(use(Worker.messageFetch(config,snapshots,dispatcher)))
    })
}

private final class GuardedModels(annotator: ProblemPassageAnnotator,embedder: Embedder) extends IndexingService.Models[CheckedIO] {
  def onHold: CheckedIO[DomainError,Boolean] = embedder.onHold.attemptNarrow[DomainError]
  def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry],authorize: CheckedIO[Failure,Unit]): CheckedIO[Failure,ProblemPassages.Decision] =
    WorkerBoundary.staged(IO.defer(annotator.annotateGuarded(owner,window,previous,WorkerBoundary.run(authorize))))
  def documents(owner: String,text: List[String],authorize: CheckedIO[Cause,Unit]): CheckedIO[Cause,List[List[Double]]] =
    WorkerBoundary.tried(IO.defer(embedder.documentsGuarded(owner,text,WorkerBoundary.run(authorize))))
  def tailRequestFits(window: ProblemPassages.Window,covered: Int,previous: Option[ProblemPassages.Carry]): Boolean =
    annotator.tailRequestFits(window,covered,previous)
}

private final class ModelPermits(admission: ModelAdmission) extends IndexingService.Admission[CheckedIO] {
  private def permit[A,B](resource: Resource[IO,A])(use: A => CheckedIO[DomainError,B]): CheckedIO[DomainError,B] =
    resource.use(value => WorkerBoundary.run(use(value))).attemptNarrow[DomainError]
  def session[A](use: => CheckedIO[DomainError,A]): CheckedIO[DomainError,A] = permit(admission.annotationSession)(_ => use)
  def tryLarge[A](use: Boolean => CheckedIO[DomainError,A]): CheckedIO[DomainError,A] = permit(admission.largeJob)(use)
  def ownLarge[A](use: CheckedIO[DomainError,A]): CheckedIO[DomainError,A] = permit(admission.largeJobOwned)(_ => use)
}

private final class WorkerRuntime extends IndexingService.Runtime[CheckedIO] {
  def syncSafe[A](action: => A): CheckedIO[Nothing,A] = IO(Right(action))
  def deadline: CheckedIO[Nothing,Deadline] = syncSafe(Deadline.now)
  def wall: CheckedIO[Nothing,Instant] = syncSafe(Instant.now())
  def chainId: CheckedIO[Nothing,UUID] = syncSafe(UUID.randomUUID())
  def sleep(delay: FiniteDuration): CheckedIO[Nothing,Unit] = IO.sleep(delay).as(Right(()))
  def timed[E,A](work: CheckedIO[E,A]): CheckedIO[E,(FiniteDuration,A)] = work.timed.map((elapsed,result) => result.map(elapsed -> _))
  def contained[E,A](work: => CheckedIO[E,A]): CheckedIO[E | Cause,A] = IO.defer(work).handleError(error => Left(WorkerBoundary.cause(error)))
  def race(work: CheckedIO[Failure,Unit],renew: CheckedIO[Cause,Nothing]): CheckedIO[Failure,Unit] =
    WorkerBoundary.staged(IO.race(WorkerBoundary.run(work),WorkerBoundary.run(renew)).void)
  def parallel(lanes: List[CheckedIO[DomainError,Nothing]]): CheckedIO[DomainError,Nothing] =
    lanes.map(lane => WorkerBoundary.run(lane)).parSequence.map(_.head).attemptNarrow[DomainError]
}
