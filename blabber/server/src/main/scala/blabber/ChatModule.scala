package blabber

import blabber.application.*
import blabber.domain.{CallerStanding, Fault}
import blabber.retrieval.MessageIndexer
import blabber.storage.{ChatReads, ChatStore, ChatTransaction, Pending, SessionPull, TransferRefused}
import cats.effect.IO
import cats.syntax.all.*
import distage.{ModuleDef, TagKK}
import izumi.distage.model.definition.Axis
import java.time.{Duration, Instant}
import ponygirls.retrieval.RetrievalError
import ponygirls.runtime.CheckedIO
import ponygirls.storage.StorageFailure
import scala.concurrent.duration.FiniteDuration

type ChatApi = ChatService[CheckedIO]
type SweepApi = Sweeper[CheckedIO]

/** Independent of storage and provider choices: even a developer process on dummies has a running clock.
  * A controlled scene supplies its own [[ManualTime]] and can advance it between operations. */
object ChatTiming extends Axis {
  case object System extends AxisChoiceDef
  case object Manual extends AxisChoiceDef
}

/** Both admissions belong to the same storage already opened by the selected store module, including in memory. */
final case class ChatAdmissions(request: ChatStore, background: ChatStore)

final class ChatModule(stores: ChatAdmissions, signals: RoomSignals, settings: ChatSettings, listener: CommitListener[CheckedIO],
  indexer: MessageIndexer, notice: String => IO[Unit]) extends ModuleDef {
  private val projection: ChatProjection = (transaction, room, message) => indexer.stored(transaction, room, message)
  private val notices: ChatNotices[CheckedIO] = line => notice(line).as(Right(()))

  include(ChatModule.logic[CheckedIO])
  make[ChatAdmissions].fromValue(stores)
  make[ChatSettings].fromValue(settings)
  make[ChatProjection].fromValue(projection)
  make[ChatNotices[CheckedIO]].fromValue(notices)
  make[PullSignals[CheckedIO]].fromValue(signals)
  make[CommitListener[CheckedIO]].fromValue(listener)
  make[TimeSource].tagged(ChatTiming.System).fromValue(TimeSource.system)
  make[TimeSource].tagged(ChatTiming.Manual).from((clock: ManualTime) => clock)
  make[ChatClock[CheckedIO]].from[ChatTime]
  make[ChatUnits[CheckedIO]].from[ChatStoreUnits]
  make[CommitScope[CheckedIO]].from[ChatCommitScope]
  make[SweepSupervisor[CheckedIO]].from[BackgroundSweep]
  make[PostLimiter.Settings].from((cfg: ChatSettings) =>
    PostLimiter.Settings(cfg.limits.postsPerMinute, Duration.ofMillis(cfg.limits.duplicateWindow.toMillis), cfg.limiterCapacity))
  make[PostLimiter]
  make[PostCounts[CheckedIO]].from[LocalCounts]
}
object ChatModule {
  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[ChatService[F]].from[ChatService.Impl[F]]
    make[Sweeper[F]].from[Sweeper.Impl[F]]
  }
}

/** Never catch inside the synchronous callback: the store must abort before a refusal becomes a value. */
private final class ChatStoreUnits(stores: ChatAdmissions) extends ChatUnits[CheckedIO] {
  private def checked[A](unit: IO[A]): CheckedIO[ChatFailure, A] =
    unit.map[Either[ChatFailure, A]](Right(_)).recover {
      case refused: Fault => Left(refused)
      case failed: StorageFailure => Left(failed)
      case retired: TransferRefused if retired == TransferRefused.RetiredWrite => Left(retired)
      case failed: RetrievalError => Left(failed)
    }
  private def orAbort[V, A](work: V => Either[Fault, A]): V => A = view => work(view).fold(throw _, identity)
  def transaction[A](work: ChatTransaction => Either[Fault, A]): CheckedIO[ChatFailure, A] = checked(stores.request.transaction(orAbort(work)))
  def read[A](work: ChatReads => Either[Fault, A]): CheckedIO[ChatFailure, A] = checked(stores.request.read(orAbort(work)))
  def pull(request: SessionPull, judge: CallerStanding => Unit): CheckedIO[ChatFailure, Option[Pending]] = checked(stores.request.pull(request, judge))
  def backgroundRead[A](work: ChatReads => Either[Fault, A]): CheckedIO[ChatFailure, A] = checked(stores.background.read(orAbort(work)))
  def backgroundTransaction[A](work: ChatTransaction => Either[Fault, A]): CheckedIO[ChatFailure, A] = checked(stores.background.transaction(orAbort(work)))
}

private final class ChatTime(time: TimeSource) extends ChatClock[CheckedIO] {
  def now: CheckedIO[Nothing, Instant] = time.now.map(Right(_))
  def sleep(duration: FiniteDuration): CheckedIO[Nothing, Unit] = time.sleep(duration).as(Right(()))
}

private final class LocalCounts(limiter: PostLimiter) extends PostCounts[CheckedIO] {
  export limiter.{admit, held}
  def refund(charge: PostLimiter.Charge): CheckedIO[Nothing, Unit] = IO(Right(limiter.refund(charge)))
  def forget(held: Vector[PostLimiter.Held]): CheckedIO[Nothing, Unit] = IO(Right(held.foreach(limiter.forget)))
  def prune(now: Instant): CheckedIO[Nothing, Unit] = IO(Right(limiter.prune(now)))
}

/** Both paths run the finalizer on the caller's fiber, without reclassifying a defect or masking a pull. */
private final class ChatCommitScope extends CommitScope[CheckedIO] {
  def uninterrupted[A](write: => CheckedIO[ChatFailure, A]): CheckedIO[ChatFailure, A] = IO.uncancelable(_ => write)
  def onFailure[A](work: CheckedIO[ChatFailure, A])(cleanup: Option[ChatFailure] => CheckedIO[Nothing, Unit]): CheckedIO[ChatFailure, A] =
    work.onError { case _ => cleanup(None).void }.flatTap {
      case Left(failure) => cleanup(Some(failure)).void
      case Right(_) => IO.unit
    }
}

private final class BackgroundSweep extends SweepSupervisor[CheckedIO] {
  def observe(pass: CheckedIO[ChatFailure, Swept]): CheckedIO[SweepFailure, Swept] =
    pass.map(_.left.map(error => SweepFailure(StoreFailures.name(error))))
      .handleError(defect => Left(SweepFailure(StoreFailures.name(defect))))
}
