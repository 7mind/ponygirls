package chronicle

import chronicle.api.*
import cats.effect.IO
import io.circe.Json
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.storage.StorageFailure as CommonFailure
import scala.concurrent.duration.Deadline

/** An operation of a storage port that a case makes its store fail (StoreFailureContract): one name for each
  * operation of the archive's ports ([[SessionArchive]] with [[JobClaims]] and [[IndexCheckpoints]]), of
  * [[StorageMaintenance]], of [[ArchiveLifecycle]], of [[UploadStore]] and of [[CollectorProgressStore]]. The two
  * forms of an operation that has two (a reservation with and without a prefix, a failure with and without a stage,
  * both claim orders) are one operation. */
enum PortOperation {
  case Ingest,Session,Claim,Renew,AuthorizeModelDispatch,Defer,Progress,PublishProblems,PublicationParent,Retire,Fail,HoldTransient,HoldProvider
  case ReserveAnnotation,RejectAnnotation,LoadPartial,DiscardPartial,ContinueAnnotation,AcceptAnnotation,CheckpointRead,CheckpointWrite,WindowWork,WindowDecision,PublishedContent,DiscardCheckpoints
  case PruneCandidates,DeletePurged,SweepUploads,Tune,SweepStaged,RetireLeftovers
  case Start,ReseedClaimOrder
  case UploadOpen,UploadStatus,UploadPart,UploadCommit,UploadAbort
  case CollectorReport
}
/** How a store raises a failure of a class of the one vocabulary ([[StorageFailureClass]]): as its adapter classified
  * it, or, for a class of the stores' common vocabulary, as the common type itself, which the ClickHouse engine
  * raises and its adapters pass on as it is. The callers do the same for both. */
enum RaisedAs {
  case Classified,Common
  def failure(failureClass: StorageFailureClass): Throwable = this match {
    case Classified => StorageFailure(failureClass,None,new StoreRefusal(failureClass))
    case Common => CommonFailure(failureClass.common.getOrElse(throw DomainError("test",s"$failureClass is no class of the stores' common vocabulary")),None)
  }
}
/** What a failing store reports as the origin of a failure it classified itself. */
final class StoreRefusal(failureClass: StorageFailureClass) extends RuntimeException(s"synthetic: the store failed the unit, $failureClass")

/** The failures a case armed for its store, and what the caller then asked of it: the next executions of an armed
  * operation fail, one for each time armed, with the failure the case gave; the ones after them run as usual.
  * A failure is raised in the operation's place (`refused`: the store underneath is not asked, so nothing of the
  * unit exists, as after every class but an unknown outcome) or after the operation took effect underneath (`lost`:
  * all of it exists and the caller is told that it failed; an unknown outcome alone can follow a commit). `asked`
  * counts every execution the caller asked for, the failed ones included. */
final class ArmedFailures {
  private val armed=new AtomicReference(Vector.empty[(PortOperation,() => Throwable,Boolean)])
  private val counts=new java.util.concurrent.ConcurrentHashMap[PortOperation,java.util.concurrent.atomic.AtomicInteger]
  def refuse(operation: PortOperation,failure: () => Throwable,times: Int=1): Unit = { armed.updateAndGet(_++Vector.fill(times)((operation,failure,false))); () }
  def lose(operation: PortOperation,failure: () => Throwable): Unit = {
    Check(StorageFailure.classOf(failure()).contains(StorageFailureClass.OutcomeUnknown),"test","only an unknown outcome can follow a commit")
    armed.updateAndGet(_:+((operation,failure,true))); ()
  }
  /** How many armed failures are still to come. */
  def pending: Int = armed.get.size
  def asked(operation: PortOperation): Int = Option(counts.get(operation)).fold(0)(_.get)
  private def take(operation: PortOperation): Option[(() => Throwable,Boolean)] = {
    counts.computeIfAbsent(operation,_ => new java.util.concurrent.atomic.AtomicInteger).incrementAndGet()
    var taken=Option.empty[(() => Throwable,Boolean)]
    armed.updateAndGet { plans =>
      val at=plans.indexWhere(_._1==operation)
      if(at<0) { taken=None; plans } else { taken=Some((plans(at)._2,plans(at)._3)); plans.patch(at,Nil,1) }
    }
    taken
  }
  /** `run`, the operation of the store underneath, as the armed failures let it be. */
  def at[A](operation: PortOperation)(run: => A): A = take(operation) match {
    case Some((failure,false)) => throw failure()
    case Some((failure,true)) => run; throw failure()
    case None => run
  }
  def effect[A](operation: PortOperation)(run: IO[A]): IO[A] = IO.defer(take(operation) match {
    case Some((failure,false)) => IO.raiseError(failure())
    case Some((failure,true)) => run *> IO.raiseError(failure())
    case None => run
  })
}
/** An archive that fails where a case says: every operation is the archive's underneath, the real one of its store,
  * but for the armed failures (`failures`). Tests only. */
final class FailingArchive(inner: SessionArchive,val failures: ArmedFailures=new ArmedFailures) extends SessionArchive {
  import PortOperation.*
  def knownProfiles: Set[String] = inner.knownProfiles
  def ingest(owner: String,r: IngestRequest): IngestReceipt = failures.at(Ingest)(inner.ingest(owner,r))
  def session(reader: String,id: UUID): SessionInfo = failures.at(Session)(inner.session(reader,id))
  def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = failures.at(Claim)(inner.claim(profiles,scope,lease,large))
  def claimInLane(profiles: Set[String],scope: ClaimScope,lease: Int,lane: ClaimLane): ClaimOutcome = failures.at(Claim)(inner.claimInLane(profiles,scope,lease,lane))
  def renew(c: Claim,lease: Int): Boolean = failures.at(Renew)(inner.renew(c,lease))
  def authorizeModelDispatch(c: Claim): Unit = failures.at(AuthorizeModelDispatch)(inner.authorizeModelDispatch(c))
  def defer(c: Claim,total: Int): Boolean = failures.at(Defer)(inner.defer(c,total))
  def handoff(c: Claim,next: IndexLane): Boolean = inner.handoff(c,next)
  export inner.{offerPrefix,claimPrefix,authorizePrefix,prefixCheckpoint,savePrefix,renewPrefix,finishPrefix}
  def progress(c: Claim,done: Int,total: Int): Boolean = failures.at(Progress)(inner.progress(c,done,total))
  def publishProblems(c: Claim,p: ProblemRows): Boolean = failures.at(PublishProblems)(inner.publishProblems(c,p))
  def publicationParent(c: Claim): Option[PublicationParent] = failures.at(PublicationParent)(inner.publicationParent(c))
  def retire(c: Claim): Unit = failures.at(Retire)(inner.retire(c))
  def fail(c: Claim,code: String): Unit = failures.at(Fail)(inner.fail(c,code))
  def fail(c: Claim,code: String,stage: IndexingStage): Unit = failures.at(Fail)(inner.fail(c,code,stage))
  def checkpoint(c: Claim,key: CheckpointKey): Option[Json] = failures.at(CheckpointRead)(inner.checkpoint(c,key))
  def checkpoint(c: Claim,key: CheckpointKey,value: Json): Unit = failures.at(CheckpointWrite)(inner.checkpoint(c,key,value))
  def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = failures.at(WindowWork)(inner.windowWork(c,key))
  def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = failures.at(WindowDecision)(inner.windowDecision(c,key,published))
  def publishedContent(c: Claim): Option[PublishedContent] = failures.at(PublishedContent)(inner.publishedContent(c))
  def discardCheckpoints(c: Claim,stage: IndexingStage,window: Int): Int = failures.at(DiscardCheckpoints)(inner.discardCheckpoints(c,stage,window))
  def reserveAnnotation(c: Claim,key: CheckpointKey): AnnotationReservation = failures.at(ReserveAnnotation)(inner.reserveAnnotation(c,key))
  def rejectAnnotation(c: Claim,key: CheckpointKey,attempt: Int,reason: String): Int = failures.at(RejectAnnotation)(inner.rejectAnnotation(c,key,attempt,reason))
  def reserveAnnotation(c: Claim,key: CheckpointKey,prefix: Boolean): AnnotationReservation = failures.at(ReserveAnnotation)(inner.reserveAnnotation(c,key,prefix))
  def rejectAnnotation(c: Claim,key: CheckpointKey,attempt: Int,reason: String,prefix: Boolean): Int = failures.at(RejectAnnotation)(inner.rejectAnnotation(c,key,attempt,reason,prefix))
  def loadPartial(c: Claim,key: CheckpointKey): PartialLoad = failures.at(LoadPartial)(inner.loadPartial(c,key))
  def discardPartial(c: Claim,key: CheckpointKey): Unit = failures.at(DiscardPartial)(inner.discardPartial(c,key))
  def continueAnnotation(c: Claim,key: CheckpointKey,attempt: Int,partial: AnnotationPartial): Int = failures.at(ContinueAnnotation)(inner.continueAnnotation(c,key,attempt,partial))
  def acceptAnnotation(c: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: Json): Unit = failures.at(AcceptAnnotation)(inner.acceptAnnotation(c,key,attempt,continuations,value))
  def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = failures.at(HoldTransient)(inner.holdTransient(c,stage,deadline))
  def holdProvider(c: Claim,failure: ProviderFailure,deadline: Deadline): ProviderOutcome = failures.at(HoldProvider)(inner.holdProvider(c,failure,deadline))
}
/** The store's maintenance, failing where a case says. Tests only. */
final class FailingMaintenance(inner: StorageMaintenance,val failures: ArmedFailures=new ArmedFailures) extends StorageMaintenance {
  import PortOperation.*
  def pruneCandidates: IO[Unit] = failures.effect(PruneCandidates)(inner.pruneCandidates)
  def deletePurged: IO[Unit] = failures.effect(DeletePurged)(inner.deletePurged)
  def sweepUploads: IO[Unit] = failures.effect(SweepUploads)(inner.sweepUploads)
  def tune: IO[Unit] = failures.effect(Tune)(inner.tune)
  def sweepStaged: IO[Unit] = failures.effect(SweepStaged)(inner.sweepStaged)
  def retire: IO[Unit] = failures.effect(RetireLeftovers)(inner.retire)
  def collectIndex: IO[Unit] = inner.collectIndex
}
object FailingMaintenance {
  /** The legacy steps monitored by StoreFailureTest, in pass order. */
  val steps: List[PortOperation] = { import PortOperation.*; List(PruneCandidates,DeletePurged,SweepUploads,Tune,SweepStaged,RetireLeftovers) }
}
/** The archive's lifecycle, failing where a case says. Tests only. */
final class FailingLifecycle(inner: ArchiveLifecycle,val failures: ArmedFailures=new ArmedFailures) extends ArchiveLifecycle {
  def start(declaration: ArchiveDeclaration,report: String => Unit): Unit = failures.at(PortOperation.Start)(inner.start(declaration,report))
  def reseedClaimOrder(): ClaimOrderReseed = failures.at(PortOperation.ReseedClaimOrder)(inner.reseedClaimOrder())
  def activeImperativeAccounts(): Int = inner.activeImperativeAccounts()
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int = inner.imperativeAccountsSealedByAnotherKey(keyId)
}
/** The part uploads' store, failing where a case says. Tests only. */
final class FailingUploads(inner: UploadStore,val failures: ArmedFailures=new ArmedFailures) extends UploadStore {
  def limits: UploadLimits = inner.limits
  def open(owner: String,open: UploadOpen): UploadState = failures.at(PortOperation.UploadOpen)(inner.open(owner,open))
  def status(owner: String,id: UUID): UploadState = failures.at(PortOperation.UploadStatus)(inner.status(owner,id))
  def appendPart(owner: String,id: UUID,part: UploadPart,bodyBytes: Long): UploadState = failures.at(PortOperation.UploadPart)(inner.appendPart(owner,id,part,bodyBytes))
  def commit(owner: String,id: UUID): IngestReceipt = failures.at(PortOperation.UploadCommit)(inner.commit(owner,id))
  def abort(owner: String,id: UUID): UploadState = failures.at(PortOperation.UploadAbort)(inner.abort(owner,id))
}
/** The collectors' reports, failing where a case says. Tests only. */
final class FailingCollectors(inner: CollectorProgressStore,val failures: ArmedFailures=new ArmedFailures) extends CollectorProgressStore {
  def update(owner: String,report: CollectorProgressUpdate,receivedAt: Instant): CollectorProgressAck = failures.at(PortOperation.CollectorReport)(inner.update(owner,report,receivedAt))
  def status(owner: String): List[(CollectorProgressUpdate,Instant)] = inner.status(owner)
}
