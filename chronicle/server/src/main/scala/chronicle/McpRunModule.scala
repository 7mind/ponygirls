package chronicle

import cats.effect.{FiberIO,IO,Outcome,Ref,Resource}
import cats.effect.std.Supervisor
import cats.syntax.all.*
import distage.{Lifecycle,ModuleDef,TagKK}
import io.circe.Json
import java.time.Instant
import java.util.UUID
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.FiniteDuration
import McpRunService.{Clock,Exit,Failure,Faults,Model,Poll,Registry,State,Tools,Winner,Worker,Workers}

private[chronicle] object McpRunModule extends ModuleDef {
  include(logic[CheckedIO])
  make[McpRunInstanceIds].fromEffect((tools: McpRunTools) => McpRunInstanceIds.prepare(tools,IO(UUID.randomUUID())))
  make[McpRunRuntime].fromResource[McpRunRuntimeResource]
  make[State[CheckedIO]].using[McpRunRuntime]
  make[Workers[CheckedIO]].using[McpRunRuntime]
  make[Faults[CheckedIO]].from[CatsRunFaults]
  make[Clock[CheckedIO]].from[CatsRunClock]
  make[McpRunAuthorization.Snapshots[CheckedIO]].from[CatsRunSnapshots]
  make[Model[CheckedIO]].from[CatsRunModel]
  make[Tools[CheckedIO]].from[CatsRunTools]
  make[McpTestRuns].fromResource[McpTestRunsResource]

  private def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[McpRunAuthorization[F]].from[McpRunAuthorization.Impl[F]]
    make[McpRunService[F]].from[McpRunService.Impl[F]]
  }

  def lift[A](action: => IO[A]): CheckedIO[Failure,A] = IO.defer(action).map[Either[Failure,A]](Right(_)).recover {
    case refused: DomainError => Left(refused)
    case failed: StorageFailure => Left(failed)
    case failed: ponygirls.storage.StorageFailure => Left(failed)
  }
}

private final class CatsRunSnapshots(store: RunAuthorization) extends McpRunAuthorization.Snapshots[CheckedIO] {
  def capture(identity: Identity): CheckedIO[Failure,RunAuthority] = McpRunModule.lift(store.capture(identity))
  def verify(authority: RunAuthority): CheckedIO[Failure,Identity] = McpRunModule.lift(store.verify(authority))
}

private final class CatsRunModel(model: McpTestModel) extends Model[CheckedIO] {
  def metadata: McpRunModel = model.metadata
  def request(messages: Vector[Json],tools: List[McpRunToolDefinition]): Either[DomainError,Json] =
    McpRunService.checked(model.request(messages,tools))
  def complete(owner: String,request: Json,tools: List[McpRunToolDefinition],used: Set[String],beforeDispatch: CheckedIO[Failure,Unit]): CheckedIO[Failure,McpModelReply] =
    McpRunModule.lift(model.completeGuarded(owner,request,tools,used,beforeDispatch.flatMap(IO.fromEither)))
}

private final class CatsRunTools(tools: McpRunTools) extends Tools[CheckedIO] {
  def definitions: List[McpRunToolDefinition] = tools.definitions
  def invoke(recheck: () => CheckedIO[Failure,Identity],call: McpModelCall,maximumSourceBytes: Long): CheckedIO[Failure,Json] = McpRunModule.lift {
    ReadAdmission.limited(maximumSourceBytes).flatMap { admission =>
      val access=new McpRunAccess { def fresh: IO[Identity] = recheck().flatMap(IO.fromEither) }
      tools.invoke(access,call.name,call.arguments,admission)
    }
  }
}

private final class CatsRunClock(clock: McpRunClock) extends Clock[CheckedIO] {
  def monotonic: CheckedIO[Nothing,FiniteDuration] = clock.monotonic.map(Right(_))
  def now: CheckedIO[Nothing,Instant] = clock.now.map(Right(_))
  def sleep(duration: FiniteDuration): CheckedIO[Nothing,Unit] = clock.sleep(duration).map(Right(_))
}

private final class CatsRunFaults extends Faults[CheckedIO] {
  def onDefect[E,A](task: CheckedIO[E,A])(cleanup: => CheckedIO[Nothing,Unit]): CheckedIO[E,A] =
    task.handleErrorWith(error => cleanup *> IO.raiseError(error))
  def recoverDefect[E](task: CheckedIO[E,Unit])(recovery: => CheckedIO[Nothing,Unit]): CheckedIO[E,Unit] =
    task.handleErrorWith(_ => recovery)
}

private[chronicle] object McpRunCancellation {
  def handoff[A](transition: IO[List[A]],cancel: A => IO[Unit]): IO[Unit] =
    IO.uncancelable(_ => transition.flatMap(_.traverse_(cancel)))
  def race[A,B](work: IO[A],deadline: IO[A])(adopt: (Winner,Outcome[IO,Throwable,A],FiberIO[A]) => IO[B]): IO[B] =
    IO.uncancelable { poll => poll(IO.racePair(work,deadline)).flatMap {
      case Left((outcome,timer)) => adopt(Winner.Work,outcome,timer)
      case Right((worker,outcome)) => adopt(Winner.Deadline,outcome,worker)
    }}
}

private[chronicle] final case class McpRunInstanceIds(initial: UUID,next: IO[UUID])
private[chronicle] object McpRunInstanceIds {
  def prepare(tools: McpRunTools,next: IO[UUID]): IO[McpRunInstanceIds] =
    IO(McpToolModelCodec.catalog(tools.definitions)) *> next.map(McpRunInstanceIds(_,next))
}

private final class McpRunRuntimeResource(ids: McpRunInstanceIds) extends Lifecycle.FromPair[IO,McpRunRuntime] {
  def acquire: IO[(McpRunRuntime,IO[Unit])] = (for {
    state <- Resource.eval(Ref.of[IO,Registry[CheckedIO]](Registry(ids.initial,Map.empty,Set.empty,Map.empty,0L)))
    supervisor <- Supervisor[IO](await=false)
  } yield new McpRunRuntime(ids,state,supervisor)).allocated
}

/** One local registry and one supervisor per runner. The registry holds only cancellation capabilities,
  * never the concrete fibers, and the worker and timer run on the same runtime as the caller. */
private[chronicle] final class McpRunRuntime(ids: McpRunInstanceIds,registry: Ref[IO,Registry[CheckedIO]],val supervisor: Supervisor[IO])
    extends State[CheckedIO] with Workers[CheckedIO] {
  def componentId: UUID = ids.initial
  def newInstanceId: CheckedIO[Nothing,UUID] = ids.next.map(Right(_))
  def connectionToken: CheckedIO[Nothing,UUID] = IO(Right(UUID.randomUUID()))
  def get: CheckedIO[Nothing,Registry[CheckedIO]] = registry.get.map(Right(_))
  def modify[E,A](change: Registry[CheckedIO] => Either[E,(Registry[CheckedIO],A)]): CheckedIO[E,A] = registry.modify { state =>
    change(state) match {
      case Left(error) => state -> Left(error)
      case Right((next,value)) => next -> Right(value)
    }
  }

  def protect[E,A](body: Poll[CheckedIO] => CheckedIO[E,A]): CheckedIO[E,A] = IO.uncancelable { poll =>
    body(new Poll[CheckedIO] { def apply[X,Y](task: CheckedIO[X,Y]): CheckedIO[X,Y] = poll(task) })
  }
  private def handle[A](fiber: FiberIO[A]): Worker[CheckedIO] = new Worker[CheckedIO] {
    def signal: CheckedIO[Nothing,Unit] = supervisor.supervise(fiber.cancel).as(Right(()))
  }
  def supervise(work: CheckedIO[Nothing,Unit]): CheckedIO[Nothing,Worker[CheckedIO]] =
    supervisor.supervise(work).map(fiber => Right(handle(fiber)))
  def handoff(transition: CheckedIO[Nothing,List[Worker[CheckedIO]]]): CheckedIO[Nothing,Unit] =
    McpRunCancellation.handoff(transition.flatMap(IO.fromEither),_.signal.void).as(Right(()))
  def race[E](work: CheckedIO[E,Unit],deadline: CheckedIO[Nothing,Unit])(adopt: (Winner,Exit[CheckedIO[E,Unit]],Worker[CheckedIO]) => CheckedIO[E,Unit]): CheckedIO[E,Unit] =
    McpRunCancellation.race(work,deadline) { (winner,outcome,loser) =>
      val exit=outcome match {
        case Outcome.Succeeded(result) => Exit.Finished(result)
        case Outcome.Errored(error) => Exit.Finished(IO.raiseError(error))
        case Outcome.Canceled() => Exit.Cancelled
      }
      adopt(winner,exit,handle(loser))
    }
}
