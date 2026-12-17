package chronicle.plugins

import cats.effect.IO
import chronicle.{CollectorProgress,CollectorProgressStore,DomainError,StorageFailure}
import chronicle.api.{CollectorProgressAck,CollectorProgressUpdate}
import distage.{ModuleDef,TagKK}
import java.time.{Clock,Instant}
import ponygirls.runtime.CheckedIO

private[chronicle] object CollectorProgressModule extends ModuleDef {
  include(logic[CheckedIO])
  make[CollectorProgress.Reports[CheckedIO]].from[BlockingCollectorReports]
  make[CheckedIO[Nothing,Instant]].from((clock: Clock) => now(clock))

  private def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[CollectorProgress[F]].from[CollectorProgress.Impl[F]]
  }

  def now(clock: Clock): CheckedIO[Nothing,Instant] = IO(Right(clock.instant()))
}

/** All store choices supply the same synchronous port. Preserve both vocabularies of classified failure for
  * the request's retry and response policy; an unclassified failure stays in IO. */
private[chronicle] final class BlockingCollectorReports(store: CollectorProgressStore) extends CollectorProgress.Reports[CheckedIO] {
  private def blocking[A](action: => A): CheckedIO[CollectorProgress.Failure,A] = IO.blocking {
    try Right(action) catch {
      case refused: DomainError => Left(refused)
      case failed: StorageFailure => Left(failed)
      case failed: ponygirls.storage.StorageFailure => Left(failed)
    }
  }
  def update(owner: String,report: CollectorProgressUpdate,receivedAt: Instant): CheckedIO[CollectorProgress.Failure,CollectorProgressAck] =
    blocking(store.update(owner,report,receivedAt))
  def status(owner: String): CheckedIO[CollectorProgress.Failure,List[(CollectorProgressUpdate,Instant)]] =
    blocking(store.status(owner))
}
