package chronicle

import cats.effect.IO
import chronicle.api.*
import java.util.UUID
import ponygirls.runtime.CheckedIO

/** Lift only declared refusals, outside the store call so its rollback and conflict handling see the original
  * exception. Storage reports from either vocabulary reach the transport unchanged. */
private[chronicle] object ArchiveIO {
  def checked[A](action: IO[A]): CheckedIO[ArchiveFailure,A] = action.map[Either[ArchiveFailure,A]](Right(_)).recover {
    case refused: DomainError => Left(refused)
    case failed: StorageFailure => Left(failed)
    case failed: ponygirls.storage.StorageFailure => Left(failed)
  }
  def access(fresh: IO[Identity],budget: ReadBudget): ReadAccess[CheckedIO] = ReadAccess[CheckedIO](checked(fresh),budget)
  def blocking[A](action: => A): CheckedIO[ArchiveFailure,A] = checked(IO.blocking(action))
  def command[A](action: IO[A]): CheckedIO[ArchiveCommandFailure,A] =
    checked(action).recover[Either[ArchiveCommandFailure,A]] { case limited: JobLimitReached => Left(limited) }

  /** The Archive operand protocol has one failure outcome, including a transport failure. Constrain that
    * conversion to the provider call alone: neither the preparation nor any subsequent store read is covered. */
  def operand(action: => IO[List[Double]]): CheckedIO[ArchiveModels.OperandFailed.type,List[Double]] =
    IO.defer(action).attempt.map(_.left.map(_ => ArchiveModels.OperandFailed))
}

private[chronicle] final class BlockingArchiveSources(archive: SessionReads,rawArchive: RawStore,searchIndex: SearchIndex,
    epochs: AccessEpochs,archiveIndex: ArchiveIndex,activityIndex: ActivityIndex,expressions: ExpressionHintIndex) extends ArchiveSources[CheckedIO] {
  import ArchiveIO.blocking
  def sessions[A](read: SessionReads => A): CheckedIO[ArchiveFailure,A] = blocking(read(archive))
  def search[A](read: SearchIndex => A): CheckedIO[ArchiveFailure,A] = blocking(read(searchIndex))
  def activity[A](read: ActivityIndex => A): CheckedIO[ArchiveFailure,A] = blocking(read(activityIndex))
  def raw(reader: String,id: UUID,revision: Option[Int]): CheckedIO[ArchiveFailure,RawResult] = blocking(rawArchive.raw(reader,id,revision))
  def hints(reader: String,query: ExpressionHintQuery): CheckedIO[ArchiveFailure,ExpressionHintsResult] = blocking(expressions.hints(reader,query))
  def producerSessions(reader: String,id: String,budget: ReadBudget): CheckedIO[ArchiveFailure,List[ProducerSession]] =
    blocking(archiveIndex.producerSessions(reader,id,budget))
  def planBrowse(reader: String,q: ArchiveQuery): CheckedIO[DomainError,ArchivePage[ArchiveResult]] =
    IO(ArchiveCheck(ArchivePage.browse(archiveIndex,reader,q)))
  def planSearch(reader: String,q: ArchiveQuery,budget: ReadBudget): CheckedIO[DomainError,ArchivePage[ArchiveSearchResult]] =
    IO(ArchiveCheck(ArchivePage.search(archiveIndex,reader,q,budget)))
  def select[A](plan: ArchivePage[A],reader: String,vectors: List[ArchiveVector]): CheckedIO[ArchiveFailure,A] = blocking(plan.execute(reader,vectors))
  def security: CheckedIO[ArchiveFailure,Long] = blocking(epochs.security())
  def indexing: CheckedIO[ArchiveFailure,Long] = blocking(epochs.indexing())
  def admit(budget: ReadBudget,bytes: => Long): CheckedIO[DomainError,Unit] = IO(ArchiveCheck(budget.admit(bytes)))
}

private[chronicle] final class BlockingArchiveAccounts(auth: Auth) extends ArchiveAccounts[CheckedIO] {
  import ArchiveIO.{blocking,command}
  def currentBrowser(expected: Identity): CheckedIO[ArchiveFailure,Identity] = blocking(auth.currentBrowser(expected))
  def tokens(i: Identity): CheckedIO[ArchiveFailure,TokensResult] = blocking(auth.tokens(i))
  def groups(i: Identity): CheckedIO[ArchiveFailure,GroupsResult] = blocking(auth.groups(i))
  def receipt(i: Identity,id: UUID): CheckedIO[ArchiveFailure,Result] = blocking(auth.receipt(i,id))
  def previewRetryFailed(i: Identity): CheckedIO[ArchiveFailure,RetryFailedPlan] = blocking(auth.previewRetryFailed(i))
  def previewMassRetry(i: Identity): CheckedIO[ArchiveFailure,MassRetryPlan] = blocking(auth.previewMassRetry(i))
  def previewOwnerReindex(i: Identity): CheckedIO[ArchiveFailure,OwnerReindexPlan] = blocking(auth.previewOwnerReindex(i))
  def reindexStatus(i: Identity,id: UUID): CheckedIO[ArchiveFailure,ReindexStatusResult] = blocking(auth.reindexStatus(i,id))
  def mutate(i: Identity,e: ClientEnvelope,repeats: Option[StoreUnits.Repeats]): CheckedIO[ArchiveCommandFailure,Result] = {
    val unit=IO.blocking(auth.mutate(i,e))
    command(repeats.fold(unit)(policy => StoreUnits.unrefused(policy)(unit)))
  }
  def charge(owner: String,operation: JobOperation): CheckedIO[JobLimitReached,Unit] = IO.blocking {
    try Right(auth.jobs.charge(owner,operation)) catch { case limited: JobLimitReached => Left(limited) }
  }
  def operateJob(i: Identity,e: ClientEnvelope): CheckedIO[ArchiveCommandFailure,Receipted] = command(IO.blocking(auth.operateJob(i,e)))
}

private[chronicle] final class ArchiveModelCalls(embedder: Embedder,view: ModelUsageView) extends ArchiveModels[CheckedIO] {
  def usage(i: Identity): CheckedIO[DomainError,ModelUsageResult] =
    view.read(i).map[Either[DomainError,ModelUsageResult]](Right(_)).recover { case refused: DomainError => Left(refused) }
  def query(owner: String,text: String): CheckedIO[ArchiveFailure,List[Double]] = ArchiveIO.checked(IO.defer(embedder.query(owner,text)))
  def operand(owner: String,text: String): CheckedIO[ArchiveModels.OperandFailed.type,List[Double]] = ArchiveIO.operand(embedder.query(owner,text))
}
