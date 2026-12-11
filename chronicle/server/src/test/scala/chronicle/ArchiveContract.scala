package chronicle
import chronicle.api.*
import java.util.UUID
import java.time.Instant
import scala.collection.mutable

/** What the in-memory archive keeps of a claimed attempt: the resume hint its claim handed out (`resumeRange`: the part
  * of a publication's last phase in which its job's last transient failure stopped), the part it stops in itself, and
  * whether it committed progress. */
final class MemoryAttempt(val resumeRange: Option[Int]) extends ClaimAttempt {
  private val advanced=new java.util.concurrent.atomic.AtomicBoolean(false)
  private val stopped=new java.util.concurrent.atomic.AtomicReference[Option[Int]](None)
  def advance(): Unit = advanced.set(true)
  def progressed: Boolean = advanced.get
  def stoppedAt(range: Int): Unit = { stopped.compareAndSet(None,Some(range)); () }
  def stoppedRange: Option[Int] = stopped.get
  override def toString: String = "MemoryAttempt"
}
/** The in-memory archive: one object and one lock for every port of the archive, as the PostgreSQL adapters share one
  * database. `clock` is the store's clock: leases and holds are judged by it alone, as PostgreSQL judges them by the
  * database's. It stands as the first start of `config` with `built` left it: the users `config` declares, each with
  * the catalog's preferred profile as its target, and the catalog's profiles registered. It is one process at a time:
  * the profiles it executes are those of `built` until a start, and from a start on those of that start's declaration
  * (`catalog`; ContractStore.under), as a process that starts under another configuration executes that one's. Part
  * uploads are `uploads`' (MemoryUploads), over the same state and under the same lock: their commit is this
  * archive's head switch. */
final class DummyArchive(config: Config,built: IndexProfileCatalog,clock: java.time.Clock,val form: SpaceForm) extends SessionArchive with OwnerReindex with MemorySessionReads with MemorySearch with AccessEpochs with StorageMaintenance with ArchiveLifecycle {
  /** The profiles that this archive's process executes (above). */
  private var catalog: IndexProfileCatalog = built
  /** The embedding space that the configuration of this archive's process states: its profile's, which
    * IndexProfileCatalog.current makes from the `embedding` block of a process's configuration, so that the space's
    * dimensions are that block's. A process judges the width of a vector by them, as PostgreSQL's adapters judge it
    * by `config.embedding.dimensions` of their own process: of the pieces that it publishes
    * (PostgresArchive.writePieces), and of a query and of the pieces that its semantic legs rank (SearchPolicy.vector
    * and SearchPolicy.dimensions, in PostgresSearch and PostgresArchiveIndex). So a start under a space of other
    * dimensions changes the width that this archive takes, and nothing of the first configuration decides it. */
  private def space: EmbeddingSpaceDescriptor = catalog.preferred.embedding
  def retireGeneration(id: UUID): Unit = synchronized { retired+=id; () }
  // The epochs (AccessEpochs): advanced by hand at every write that PostgreSQL's triggers advance them at (migrations
  // 009, 014, 020, 032), by one for each row those count.
  private var securityEpoch=0L
  private var indexingEpoch=0L
  def security(): Long = synchronized(securityEpoch)
  def indexing(): Long = synchronized(indexingEpoch)
  /** A change of the security epoch's list took effect, `rows` times. */
  private def secured(rows: Int=1): Unit = securityEpoch+=rows
  /** An owner's indexing epoch changed (migration 032's trigger): both counters. */
  private def switched(): Unit = { securityEpoch+=1; indexingEpoch+=1 }
  def readMessageContext(reader: String,id: UUID,view: ContentView,anchor: Span,beforeBytes: Int,afterBytes: Int,budget: ReadBudget): MessageContextResult = synchronized {
    MessageContextPolicy.validate(anchor,beforeBytes,afterBytes)
    val bounded=MessageContextPolicy.budget(budget)
    bounded.admit(viewBytes(reader,id))
    val selected=selectView(reader,id,Some(view))
    DummyMessageContext.read(id,selected,revisions((id,selected.revision)).messages,anchor,beforeBytes,afterBytes,bounded)
  }
  /** What a read of a session's content charges first: the session's current view, a derived value (JsonUtf8Size). */
  private def viewBytes(reader: String,id: UUID): Long = viewBytes(head(reader,id))
  private def viewBytes(current: Head): Long = {
    val generation=indexedView(current).flatMap(_._1.generationId)
    JsonUtf8Size(io.circe.Json.obj("revision"->io.circe.Json.fromInt(current.revision),"published"->generation.map(id => io.circe.Json.fromString(id.toString)).getOrElse(io.circe.Json.Null),"indexed"->indexedRevision(current).map(io.circe.Json.fromInt).getOrElse(io.circe.Json.Null)))
  }
  private val messageSearchCursors=new MessageSearchCursors
  def searchSessionMessages(reader: String,id: UUID,selector: ContentView,literal: String,cursor: Option[String],limit: Int,budget: ReadBudget): SessionMessageSearchResult = synchronized {
    SessionMessageSearchPolicy.validate(literal,cursor,limit)
    budget.admit(viewBytes(reader,id))
    val view=selectView(reader,id,Some(selector))
    val after=messageSearchCursors.decode(reader,id,view,literal,cursor)
    val selected=revisions((id,view.revision)).messages.iterator.zipWithIndex
      .filter { (message,position) => position>after && SessionMessageSearchPolicy.matches(message.text,literal) }
      .take(limit+1).map { (message,position) => MessageSearchHit(message.id,position) }.toList
    // Every selected locator, the lookahead included, is a row of the selection: charged by the read budget's measure.
    val bytes=selected.map(hit => ReadBudget.bytes(Wire.encode(MessageSearchHit.codecJson,hit))).sum
    SessionMessageSearchPolicy.locatorBytes(bytes); budget.admit(bytes)
    val hits=selected.take(limit)
    val next=if(selected.size>limit) hits.lastOption.map(hit => messageSearchCursors.encode(reader,id,view,literal,hit.position)) else None
    SessionMessageSearchResult(view,hits,next)
  }
  private final case class Head(id: UUID,owner: String,var request: IngestRequest,var revision: Int,var indexed: Option[Int])
  /** A job as the queue keeps it. `until`: the end of its lease while Running, of its hold while Queued (None: no hold);
    * `error`: the code of its last recorded failure; `consecutive`: its failures in a row without progress; `range`: the
    * resume hint its next claim hands out (ClaimAttempt). */
  private final case class Job(var claim: Claim,var state: JobState,var attempts: Int,var until: Option[Instant],var completed: Int,var total: Option[Int],var error: Option[String],var consecutive: Int,var range: Option[Int]=None)
  /** The hint a hold leaves (PostgresArchive's `transient_range`): the part the attempt stopped in; without one the
    * job's earlier hint, unless the attempt committed progress. */
  private def stopped(j: Job,attempt: MemoryAttempt): Option[Int] = attempt.stoppedRange.orElse(if(attempt.progressed) None else j.range)
  private def now: Instant = clock.instant()
  /** A valid lease (ClaimRule.leased): Running before the lease's end. */
  private def leased(j: Job): Boolean = ClaimRule.leased(j.state,j.until,now)
  /** The attempt this archive handed out with a claim that is current. */
  private def attemptOf(c: Claim): MemoryAttempt = c.attempt match {
    case own: MemoryAttempt => own
    case _ => throw DomainError("internal","the claim's attempt was not handed out by this archive")
  }
  /** Ends a job superseded (Jobs.supersede): Failed under a new fence, and without the partial answers and the chain markers
    * of its windows, which no claim reads again. */
  private def supersede(j: Job): Unit = {
    j.state=JobState.Failed; j.error=Some(Jobs.supersededRevision); j.claim=j.claim.copy(fence=j.claim.fence+1); j.until=None; failedStages.remove(j.claim.jobId)
    partials.filterInPlace((slot,_) => slot._1!=j.claim.jobId); activeChains.filterInPlace((slot,_) => slot._1!=j.claim.jobId); ()
  }
  private def headRevision(c: Claim): Int = sources.values.find(_.id==c.sessionId).map(_.revision).getOrElse(0)
  private val sources = mutable.Map.empty[(String,String),Head]
  private val receipts = mutable.Map.empty[(String,String,UUID),(String,IngestReceipt)]
  private val targets=mutable.Map.empty[String,OwnerTarget]
  private val jobs=mutable.LinkedHashMap.empty[UUID,Job]
  /** Since when each job waits and its class (JobClaims), and the owners' indexing choices with their epochs (none: the
    * configured default at epoch 0). A job's own indexing epoch is its claim's. */
  private val waiting=mutable.Map.empty[UUID,(Option[Instant],Option[Boolean])]
  private val indexingChoices=mutable.Map.empty[String,(Boolean,Long)]
  private def eligibility(owner: String): (Boolean,Long) = indexingChoices.getOrElse(owner,(config.indexingPolicy.defaultEnabled,0L))
  /** Whether the owner's indexing admits the claim: on, in the claim's indexing epoch. */
  private def admitted(c: Claim): Boolean = eligibility(c.owner)==(true,c.indexingEpoch)
  /** The instant at which an operation judges the ends of leases and holds: after the clock's reading, as every statement
    * of PostgreSQL reads a clock that has run on since the ends it judges were written (so a lease of no seconds has
    * ended for the next claim, while the clock stands). */
  private def reading: Instant = now.plusNanos(1)
  /** The queue as it stands (ContractStore.queue), and as the claim's rule reads it. */
  def queueSnapshot: QueueSnapshot = synchronized {
    val heads=sources.values.map(h => h.id -> h).toMap
    val rows=jobs.values.toList.map { j =>
      val h=heads(j.claim.sessionId); val (since,bulk)=waiting(j.claim.jobId)
      QueueSnapshot.Row(ClaimRule.Job(j.claim.jobId,h.id,j.claim.revision,j.claim.profile,j.state,j.attempts,j.until,j.claim.indexingEpoch,j.total,since,bulk),h.owner,h.revision,removed(h.id))
    }
    // This archive's own order of owners is Scala's order of strings: its claims ask them in it (MemoryClaims, over this
    // snapshot's pairs), and its Activity counts the ranks of today's order in it (MemoryActivity, over the same pairs).
    QueueSnapshot(reading,rows,users.keys.toList.map { id => val (allowed,epoch)=eligibility(id); val selected=target(id); id -> QueueSnapshot.Owner(id,enabled(id),selected.profile,selected.epoch,allowed,epoch) }.toMap,Ordering.String)
  }
  /** What the claim's rule changes of the queue (MemoryClaims). */
  private val queue=new MemoryQueue {
    def snapshot: QueueSnapshot = queueSnapshot
    def supersede(job: UUID): Unit = DummyArchive.this.supersede(jobs(job))
    def exhaust(job: UUID): Unit = { val j=jobs(job); j.state=JobState.Failed; j.error=Some("lease-exhausted"); j.until=None; j.claim=j.claim.copy(fence=j.claim.fence+1); failedStages.remove(job); () }
    // The job's last failure and its count stay.
    def take(job: UUID,pair: ClaimRule.Pair,charge: Int,leaseSeconds: Int,facts: Option[ClaimFacts]): Claim = {
      val j=jobs(job)
      j.state=JobState.Running; j.attempts+=charge; j.claim=j.claim.copy(fence=j.claim.fence+1,targetEpoch=pair.targetEpoch,attempt=new MemoryAttempt(j.range),indexingEpoch=pair.indexingEpoch,facts=facts)
      j.until=Some(now.plusSeconds(leaseSeconds)); j.completed=0; j.total=None; j.claim
    }
  }
  def queueRow(jobId: UUID): QueueRow = synchronized {
    val j=jobs(jobId); val (since,bulk)=waiting(jobId)
    QueueRow(j.state,j.attempts,j.claim.fence,j.until,j.claim.indexingEpoch,since,bulk,j.total,j.completed,j.error,j.consecutive)
  }
  def plant(jobId: UUID,row: QueueRow): Unit = synchronized {
    val j=jobs(jobId)
    j.state=row.state; j.attempts=row.attempts; j.claim=j.claim.copy(fence=row.fence,indexingEpoch=row.indexingEpoch); j.until=row.until; j.total=row.total; j.completed=row.completed
    j.error=row.error; j.consecutive=row.consecutive; waiting(jobId)=(row.waitingSince,row.bulk)
  }
  def setTargetEpoch(owner: String,epoch: Long): Unit = synchronized { targets(owner)=target(owner).copy(epoch=epoch) }
  /** The preference row written as given (QueueHooks.indexing): the counters advance when its epoch is another than the
    * row's before, or than 0 for a first row. */
  def setIndexing(owner: String,allowed: Boolean,epoch: Long): Unit = synchronized { if(indexingChoices.get(owner).fold(0L)(_._2)!=epoch) switched(); indexingChoices(owner)=(allowed,epoch) }
  /** The account's preference (IndexingPreferences): the epoch advances exactly when the choice turns indexing on or off. */
  def chooseIndexing(owner: String,on: Boolean): Unit = synchronized { val (allowed,epoch)=eligibility(owner); if(on!=allowed) setIndexing(owner,on,epoch+1) else indexingChoices(owner)=(on,epoch) }
  private val acceptedWork=mutable.Map.empty[(UUID,UUID,IndexingStage,Int,Int),(String,io.circe.Json)]
  private val annotationEpochs=mutable.Map.empty[UUID,Long]
  private final case class Attempt(inputHash: String,fence: Long,reason: Option[String],keptHash: Option[String]=None,chain: Option[UUID]=None,accepted: Option[Int]=None)
  private val annotationAttempts=mutable.Map.empty[(UUID,UUID,Long,Int,Int),Attempt]
  private val failedStages=mutable.Map.empty[UUID,IndexingStage]
  private val partials=mutable.Map.empty[(UUID,UUID,Long,Int),(Int,AnnotationPartial)]
  private val activeChains=mutable.Map.empty[(UUID,UUID,Long,Int),Option[UUID]]
  /** The fault a case asked for (ContractStore.failing) and how many of its failures are still to come. */
  private var fault=Option.empty[StoreFault]
  private var faultsLeft=0
  def failing(value: StoreFault): Unit = synchronized {
    // A part of a publication is refused whole: its reply is not lost (PostgresFaults.state refuses the same).
    Check(value.effect==FaultEffect.Refused || !StoreOperation.staged(value.operation),"test",s"the in-memory archive fails no ${value.operation} ${value.effect}")
    fault=Some(value); faultsLeft=value.times
  }
  /** What the operations a fault can fail write. */
  private def written = (jobs.toList.map((id,job) => id -> job.copy()),failedStages.toMap,annotationAttempts.toMap,activeChains.toMap,partials.toMap)
  /** `run` as the store's `operation` under the armed fault: when it wrote (`took`: by its result, else by what it
    * changed), it is failed with the fault's class, a refused one undone first. One that wrote nothing fails nothing, as a
    * statement that changes no row. */
  private def faulted[A](operation: StoreOperation,took: A => Option[Boolean]=(_: A) => None)(run: => A): A = fault.filter(value => value.operation==operation && faultsLeft>0) match {
    case None => run
    case Some(value) =>
      val before=written
      val result=run
      if(!took(result).getOrElse(written!=before)) result else {
        if(value.effect==FaultEffect.Refused) {
          before._1.foreach { (id,was) => val job=jobs(id); job.claim=was.claim; job.state=was.state; job.attempts=was.attempts; job.until=was.until; job.completed=was.completed; job.total=was.total; job.error=was.error; job.consecutive=was.consecutive; job.range=was.range }
          failedStages.clear(); failedStages++=before._2; annotationAttempts.clear(); annotationAttempts++=before._3; activeChains.clear(); activeChains++=before._4
          partials.clear(); partials++=before._5
        }
        faultsLeft-=1; throw StorageFailure(value.failureClass,None,new MemoryFault(operation))
      }
  }
  /** The rows the ledger keeps of a job's window, by budget epoch and authorization (ContractStore.ledger). */
  def ledgerRecords(jobId: UUID,window: Int): List[LedgerRecord] = synchronized {
    annotationAttempts.iterator.collect { case ((job,_,epoch,ordinal,attempt),value) if job==jobId && ordinal==window => (epoch,attempt) -> LedgerRecord(value.reason,value.keptHash.nonEmpty,value.accepted) }
      .toList.sortBy(_._1).map(_._2)
  }
  def partialRecords(jobId: UUID): List[PartialRecord] = synchronized {
    partials.iterator.collect { case ((job,run,epoch,window),(attempt,partial)) if job==jobId =>
      (run.toString,epoch,window) -> PartialRecord(window,partial.covered,partial.continuations,partial.stops.toList,partial.chain,attempt)
    }.toList.sortBy(_._1).map(_._2)
  }
  def chainMarkers(jobId: UUID): List[Option[UUID]] = synchronized(activeChains.iterator.collect { case ((job,_,_,window),chain) if job==jobId => window -> chain }.toList.sortBy(_._1).map(_._2))
  /** Everything kept of a job: the job as it is queued, then its ledger, partials, chain markers and accepted parts (ContractStore.written). */
  def writtenOf(jobId: UUID): List[String] = synchronized {
    val job=jobs(jobId)
    def rows[K](kept: Iterator[(K,Any)])(of: K => UUID): List[String] = kept.collect { case (slot,value) if of(slot)==jobId => s"$slot|$value" }.toList.sorted
    s"${job.state}|${job.attempts}|${job.claim.fence}|${job.claim.runId}|${job.error}|${failedStages.get(jobId)}|${job.consecutive}|${job.range}|${job.until}|${job.completed}|${job.total}"::
      rows(annotationAttempts.iterator)(_._1):::rows(partials.iterator)(_._1):::rows(activeChains.iterator)(_._1):::
      rows(acceptedWork.iterator.map((slot,work) => slot -> (work._1,IndexCheckpoints.hash(work._2))))(_._1)
  }
  def failureStage(jobId: UUID): Option[IndexingStage] = synchronized(failedStages.get(jobId))
  def acceptedParts(jobId: UUID,stage: IndexingStage): Int = synchronized(acceptedWork.keys.count(slot => slot._1==jobId && slot._3==stage))
  def workerEvidence(jobId: UUID): WorkerEvidence = synchronized {
    val rows=annotationAttempts.iterator.collect { case ((id,_,_,_,_),value) if id==jobId => value }.toList
    WorkerEvidence(jobs(jobId).attempts,rows.size,rows.count(_.reason.nonEmpty))
  }
  def jobRecord(jobId: UUID): JobRecord = synchronized { val job=jobs(jobId); JobRecord(job.state,job.attempts,job.error,failedStages.get(jobId),job.consecutive,job.until) }
  def retryJob(jobId: UUID): Unit = synchronized {
    val job=jobs(jobId)
    // Jobs.retry: for an enabled owner whose indexing is on.
    Check(enabled(job.claim.owner),"unauthorized","owner disabled"); Check(eligibility(job.claim.owner)._1,"forbidden","indexing is disabled for this account")
    if(job.state==JobState.Complete) { job.claim=job.claim.copy(runId=UUID.randomUUID()); failedStages.remove(jobId); job.error=None }
    job.state=JobState.Queued; job.attempts=0; job.claim=job.claim.copy(fence=job.claim.fence+1); job.until=None; job.consecutive=0; job.range=None; job.completed=0; job.total=None
    annotationEpochs(jobId)=annotationEpochs.getOrElse(jobId,0L)+1; waiting(jobId)=(Some(now),Some(false))
    partials.filterInPlace((slot,_) => slot._1!=jobId)
  }
  /** The owner's retry of one job in a unit of the owner's mutations (OwnerUnit.retryJob): what PostgreSQL refuses
    * there, in its order (the owner's target executable by this deployment, then Jobs.retry), then `retryJob`. */
  private def retryOwned(owner: String,jobId: UUID): Unit = {
    Check(enabled(owner),"unauthorized","owner disabled")
    val selected=target(owner); catalog.resolve(selected.profile)
    Check(eligibility(owner)._1,"forbidden","indexing is disabled for this account")
    val job=jobs.get(jobId).filter(j => j.claim.owner==owner && !removed(j.claim.sessionId)).getOrElse(throw DomainError("not-found","job not found"))
    Check(job.claim.revision==headRevision(job.claim),"conflict","job superseded by a newer archive revision")
    Check(job.claim.profile==selected.profile,"conflict","job superseded by the target model profile")
    retryJob(jobId)
  }
  /** The selection of an owner's bulk retry (RetryFailedJobs): the owner's target, the counts of the jobs of the
    * owner's sources that are not purged by revision, profile and state, the failed jobs of a current revision at the
    * target, and the hash that binds an apply to them: of the owner, the target, the owner's indexing epoch and each
    * of those jobs with its fence, in the order of the jobs' ids. The hash is this archive's own: a caller compares
    * it and reads nothing of it. */
  private final case class RetrySelection(profile: String,hash: String,counts: RetryFailedCounts,failed: List[Job])
  private def retrySelection(owner: String): RetrySelection = {
    val profile=target(owner).profile
    val owned=jobs.values.filter(j => j.claim.owner==owner && !removed(j.claim.sessionId)).toList
    def count(current: Boolean,targeted: Boolean,state: JobState): Long = owned.count(j => (headRevision(j.claim)==j.claim.revision)==current && (j.claim.profile==profile)==targeted && j.state==state).toLong
    val failed=owned.filter(j => headRevision(j.claim)==j.claim.revision && j.claim.profile==profile && j.state==JobState.Failed).sortBy(_.claim.jobId.toString)
    val selected=io.circe.Json.arr(failed.map(j => io.circe.Json.arr(io.circe.Json.fromString(j.claim.jobId.toString),io.circe.Json.fromLong(j.claim.fence)))*)
    val hash=Wire.hash(io.circe.Json.arr(io.circe.Json.fromString("memory-retry-current-failed"),io.circe.Json.fromString(owner),io.circe.Json.fromString(profile),io.circe.Json.fromLong(eligibility(owner)._2),selected).noSpaces)
    RetrySelection(profile,hash,RetryFailedCounts(count(true,true,JobState.Failed),count(false,true,JobState.Failed),count(true,false,JobState.Failed),count(false,false,JobState.Failed),
      count(true,true,JobState.Queued),count(true,true,JobState.Running),count(true,true,JobState.Complete)),failed)
  }
  /** The writes of a bulk retry: each job queued again as bulk work that waits from `applied`. */
  private def requeue(failed: List[Job],applied: Instant): Unit = failed.foreach { j =>
    j.state=JobState.Queued; j.attempts=0; j.until=None; j.consecutive=0; j.range=None; j.claim=j.claim.copy(fence=j.claim.fence+1); j.completed=0; j.total=None
    annotationEpochs(j.claim.jobId)=annotationEpochs.getOrElse(j.claim.jobId,0L)+1; waiting(j.claim.jobId)=(Some(applied),Some(true))
  }
  /** The owner's bulk retry (ContractStore.retryFailed; RetryFailedJobs): the same jobs, the same writes. */
  def retryFailed(owner: String): Long = synchronized {
    Check(enabled(owner),"unauthorized","owner disabled"); Check(eligibility(owner)._1,"forbidden","indexing is disabled for this account")
    val failed=retrySelection(owner).failed
    requeue(failed,now)
    failed.size.toLong
  }
  /** OwnerMutations.retryFailedPlan: what PostgreSQL refuses of a plan, in its order, then the selection. */
  private def retryPlan(owner: String): RetryFailedPlan = {
    Check(enabled(owner),"unauthorized","owner disabled"); catalog.resolve(target(owner).profile)
    Check(eligibility(owner)._1,"forbidden","indexing is disabled for this account")
    val selection=retrySelection(owner)
    RetryFailedPlan(selection.profile,selection.hash,selection.counts)
  }
  /** OwnerUnit.retryFailed (RetryFailedJobs.apply): what PostgreSQL refuses, in its order; the selection as it is now
    * against the one asked for; then the bulk retry's writes, and the counts the selection had before them. */
  private def retryFailedOwned(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): RetryFailedResult = {
    Check(enabled(owner),"unauthorized","owner disabled"); catalog.resolve(target(owner).profile)
    Check(targetProfile!=null && targetProfile.nonEmpty && !targetProfile.contains('\u0000') && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(targetProfile),"invalid","invalid retry identifier")
    Check(request!=null && selectionHash!=null && selectionHash.matches("[0-9a-f]{64}") && confirm,"invalid","valid retry hash and explicit confirmation required")
    Check(eligibility(owner)._1,"forbidden","indexing is disabled for this account")
    val selection=retrySelection(owner)
    Check(selection.profile==targetProfile && selection.hash==selectionHash,"conflict","retry selection changed; preview again")
    requeue(selection.failed,now)
    RetryFailedResult(request,selection.profile,selection.failed.size.toLong,selection.counts)
  }
  /** The selection of an owner's mass retry (MassRetry): the bulk retry's selection, each of its jobs with its
    * treatment (renewed where its recorded failure is the code of a decision that does not verify, re-queued
    * otherwise); the counts of the two, with the window counts that the renewed ones recorded and how many
    * recorded none; and the hash that binds an apply: of the owner, its target with its epoch, its indexing epoch
    * and each of the jobs with its fence and its treatment, in the order of the jobs' ids. The hash is this
    * archive's own, as the bulk retry's is. */
  private final case class MassSelection(profile: String,hash: String,counts: MassRetryCounts,failed: List[Job])
  private def renewedKind(j: Job): Boolean = j.error.contains(UnmatchedDecision.code)
  private def massSelection(owner: String): MassSelection = {
    val base=retrySelection(owner); val aimed=target(owner)
    val renewed=base.failed.filter(renewedKind)
    val selected=io.circe.Json.arr(base.failed.map(j => io.circe.Json.arr(io.circe.Json.fromString(j.claim.jobId.toString),io.circe.Json.fromLong(j.claim.fence),io.circe.Json.fromBoolean(renewedKind(j))))*)
    val hash=Wire.hash(io.circe.Json.arr(io.circe.Json.fromString("memory-mass-retry-current-failed"),io.circe.Json.fromString(owner),io.circe.Json.fromString(aimed.profile),io.circe.Json.fromLong(aimed.epoch),
      io.circe.Json.fromLong(eligibility(owner)._2),selected).noSpaces)
    MassSelection(aimed.profile,hash,MassRetryCounts((base.failed.size-renewed.size).toLong,renewed.size.toLong,renewed.flatMap(_.total).sum.toLong,renewed.count(_.total.isEmpty).toLong,base.counts),base.failed)
  }
  /** OwnerMutations.massRetryPlan: what PostgreSQL refuses of a plan, in its order, then the selection. */
  private def massPlan(owner: String): MassRetryPlan = {
    Check(enabled(owner),"unauthorized","owner disabled"); catalog.resolve(target(owner).profile)
    Check(eligibility(owner)._1,"forbidden","indexing is disabled for this account")
    val selection=massSelection(owner)
    MassRetryPlan(selection.profile,selection.hash,selection.counts)
  }
  /** OwnerUnit.massRetry (MassRetry.apply): what PostgreSQL refuses, in its order; the selection as it is now
    * against the one asked for; then the bulk retry's writes for every selected job, and for each renewed one
    * another run, no recorded failure and a place among the members of the request's cohort, at the owner's
    * target as it stands, which nothing here moves. A request that renews no job begins no cohort. A request id
    * under which a cohort of the owner stands already is the store's own failure, as the row's key is PostgreSQL's:
    * raised before anything is written. Answers the counts that the selection had before the writes. */
  private def massRetryOwned(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): MassRetryResult = {
    Check(enabled(owner),"unauthorized","owner disabled"); catalog.resolve(target(owner).profile)
    Check(targetProfile!=null && targetProfile.nonEmpty && !targetProfile.contains('\u0000') && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(targetProfile),"invalid","invalid retry identifier")
    Check(request!=null && selectionHash!=null && selectionHash.matches("[0-9a-f]{64}") && confirm,"invalid","valid retry hash and explicit confirmation required")
    Check(eligibility(owner)._1,"forbidden","indexing is disabled for this account")
    val selection=massSelection(owner)
    Check(selection.profile==targetProfile && selection.hash==selectionHash,"conflict","mass retry selection changed; preview again")
    val renewed=selection.failed.filter(renewedKind)
    if(renewed.nonEmpty && rebuilds.contains((owner,request))) throw StorageFailure(StorageFailureClass.Fault,None,new IllegalStateException("the in-memory archive holds one cohort under an owner's request id"))
    requeue(selection.failed,now)
    renewed.foreach { j => j.claim=j.claim.copy(runId=UUID.randomUUID()); j.error=None; failedStages.remove(j.claim.jobId) }
    if(renewed.nonEmpty) {
      val cohort=OwnerReindexOutcome(request,selection.profile,renewed.size.toLong,renewed.size.toLong,0L,0L)
      rebuilds((owner,request))=Rebuild(selection.hash,cohort,target(owner).epoch,renewed.map(j => Member(j.claim.sessionId,j.claim.revision,j.claim.jobId,j.claim.runId)).toVector,mutable.Set.empty,mutable.Set.empty)
    }
    MassRetryResult(request,selection.profile,selection.counts)
  }
  private def authorized(claim: Claim,prefix: Boolean): Unit =
    Check(valid(claim) && (!prefix || headRevision(claim)==claim.revision),"stale-claim","indexing claim is no longer current")
  private def ledger(claim: Claim,key: CheckpointKey,continuations: Boolean): (Long,Vector[(Int,Attempt)]) = {
    AnnotationAttempts.validate(key)
    val epoch=annotationEpochs.getOrElse(claim.jobId,0L)
    val previous=annotationAttempts.iterator.collect {
      case ((job,run,e,window,attempt),value) if job==claim.jobId && run==claim.runId && e==epoch && window==key.window => (attempt,value)
    }.toVector.sortBy(_._1)
    val inputs=previous.forall(_._2.inputHash==key.inputHash)
    Check(previous.size<=AnnotationAttempts.reservationLimit && previous.map(_._1)==(1 to previous.size).toVector && (continuations || inputs),"internal","annotation attempt input identity mismatch")
    if(!inputs) throw DomainError(AnnotationAttempts.inputChangedCode,"annotation window input changed")
    Check(previous.count(_._2.reason.nonEmpty)<=AnnotationAttempts.rejectionLimit,"internal","invalid annotation rejection count")
    (epoch,previous)
  }
  private def rows(previous: Vector[(Int,Attempt)]): Vector[AnnotationLedgerRow] = previous.map((attempt,value) => AnnotationLedgerRow(attempt,value.reason,value.keptHash,value.chain))
  private def reserve(claim: Claim,key: CheckpointKey,continuations: Boolean,prefix: Boolean): AnnotationReservation = {
    authorized(claim,prefix)
    val (epoch,previous)=ledger(claim,key,continuations)
    AnnotationAttempts.exhaustion(rows(previous)) match {
      case Some((reason,attempts)) => AnnotationReservation.Exhausted(reason,attempts)
      case None =>
        val attempt=previous.size+1
        annotationAttempts((claim.jobId,claim.runId,epoch,key.window,attempt))=Attempt(key.inputHash,claim.fence,None)
        if(continuations && !prefix) activeChains.updateWith((claim.jobId,claim.runId,epoch,key.window))(_.map(_ => None))
        AnnotationReservation.Reserved(attempt)
    }
  }
  def authorizeModelDispatch(claim: Claim): Unit = synchronized(authorized(claim,false))
  def reserveAnnotation(claim: Claim,key: CheckpointKey): AnnotationReservation = synchronized(faulted(StoreOperation.ReserveAnnotation)(reserve(claim,key,false,false)))
  def reserveAnnotation(claim: Claim,key: CheckpointKey,prefix: Boolean): AnnotationReservation = synchronized(faulted(StoreOperation.ReserveAnnotation)(reserve(claim,key,true,prefix)))
  private def record(claim: Claim,key: CheckpointKey,attempt: Int,update: Attempt => Option[Attempt]): Int = {
    Check(attempt>=1 && attempt<=AnnotationAttempts.reservationLimit,"internal","invalid annotation reservation")
    val slot=(claim.jobId,claim.runId,annotationEpochs.getOrElse(claim.jobId,0L),key.window,attempt)
    val stored=annotationAttempts.getOrElse(slot,throw DomainError("internal","annotation rejection reservation mismatch"))
    Check(stored.inputHash==key.inputHash && stored.fence==claim.fence,"internal","annotation rejection reservation mismatch")
    annotationAttempts(slot)=update(stored).getOrElse(throw DomainError("internal","annotation rejection reservation mismatch"))
    val rejected=annotationAttempts.iterator.count { case ((job,run,epoch,window,_),value) =>
      job==claim.jobId && run==claim.runId && epoch==slot._3 && window==key.window && value.reason.nonEmpty
    }
    Check(rejected<=AnnotationAttempts.rejectionLimit,"internal","invalid annotation rejection count")
    rejected
  }
  def rejectAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,reason: String): Int = rejectAnnotation(claim,key,attempt,reason,false)
  def rejectAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,reason: String,prefix: Boolean): Int = synchronized(faulted(StoreOperation.RejectAnnotation) {
    authorized(claim,prefix); AnnotationAttempts.validate(key); AnnotationAttempts.validateReason(reason)
    record(claim,key,attempt,stored => Option.when(stored.reason.forall(_==reason))(stored.copy(reason=Some(reason))))
  })
  def loadPartial(claim: Claim,key: CheckpointKey): PartialLoad = synchronized {
    authorized(claim,false)
    val (epoch,previous)=ledger(claim,key,true); val slot=(claim.jobId,claim.runId,epoch,key.window)
    AnnotationAttempts.exhaustion(rows(previous)) match {
      case Some((reason,attempts)) => PartialLoad.Exhausted(reason,attempts)
      case None => partials.get(slot) match {
        case None => PartialLoad.Missing(previous.count(_._2.reason.nonEmpty))
        case Some((attempt,partial)) =>
          authorized(claim,true)
          PartialLoad.Found(StoredPartial(Some(AnnotationPartials.format),Some(claim.profile),key.contentHash,Some(key.inputHash),Some(attempt.toString),Some(partial.windowFragments.toString),
            Some(partial.covered.toString),Some(partial.continuations.toString),Some(partial.stops.mkString("{",",","}")),Some(partial.chain.toString),Some(partial.keptJson.noSpaces),
            Some(partial.keptHash)),rows(previous),activeChains.get(slot).flatten)
      }
    }
  }
  def discardPartial(claim: Claim,key: CheckpointKey): Unit = synchronized {
    authorized(claim,true)
    val slot=(claim.jobId,claim.runId,annotationEpochs.getOrElse(claim.jobId,0L),key.window)
    partials-=slot; activeChains.updateWith(slot)(_.map(_ => None)); ()
  }
  def continueAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,partial: AnnotationPartial): Int = synchronized {
    authorized(claim,true); AnnotationAttempts.validate(key)
    val slot=(claim.jobId,claim.runId,annotationEpochs.getOrElse(claim.jobId,0L),key.window)
    Check(partials.get(slot).forall((_,stored) => stored.covered<partial.covered && stored.continuations==partial.continuations-1) && (partials.contains(slot) || partial.continuations==1),"internal","annotation partial does not extend its chain")
    val kept=Attempt(key.inputHash,claim.fence,Some(AnnotationAttempts.continuedReason),Some(partial.keptHash),Some(partial.chain))
    val rejected=record(claim,key,attempt,stored => Option.when(stored.reason.isEmpty || stored==kept)(kept))
    partials(slot)=(attempt,partial); activeChains(slot)=Some(partial.chain)
    attemptOf(claim).advance()
    rejected
  }
  def acceptAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: io.circe.Json): Unit = synchronized {
    authorized(claim,continuations>0)
    accepted(claim,key,value)
    record(claim,key,attempt,stored => Option.when(stored.reason.isEmpty && stored.accepted.forall(_==continuations))(stored.copy(accepted=Some(continuations))))
    attemptOf(claim).advance()
  }
  def checkpoint(claim: Claim,key: CheckpointKey): Option[io.circe.Json] = synchronized {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    acceptedWork.get((claim.jobId,claim.runId,key.stage,key.window,key.part)).map { (input,value) =>
      if(input!=key.inputHash) throw new CheckpointInputMismatch
      value
    }.orElse(publications.referenced(claim,key))
  }
  /** The run's accepted work, else another run's for the key's content, recorded as the run's reference
    * (MemoryPublications.reuse). */
  def windowWork(claim: Claim,key: CheckpointKey): Option[WindowWork] = synchronized(checkpoint(claim,key).map(WindowWork.Accepted(_)).orElse(publications.reuse(claim,key).map(WindowWork.Reused(_))))
  /** The run's accepted work, else what MemoryPublications.decision finds for the window. */
  def windowDecision(claim: Claim,key: CheckpointKey,published: Boolean): WindowDecision = synchronized {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    Check(key.stage==IndexingStage.Annotation && key.part==0,"internal","a window's decision is read by a decision's key")
    checkpoint(claim,key).fold(publications.decision(claim,key,published))(WindowDecision.Accepted(_))
  }
  def publishedContent(claim: Claim): Option[PublishedContent] = synchronized {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    publications.content(claim)
  }
  def discardCheckpoints(claim: Claim,stage: IndexingStage,window: Int): Int = synchronized {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    val slots=acceptedWork.keys.filter(slot => slot._1==claim.jobId && slot._2==claim.runId && slot._3==stage && slot._4==window).toList
    acceptedWork--=slots
    slots.size+publications.discarded(claim,stage,window)
  }
  /** An accepted part is progress of the attempt, as PostgresArchive counts it. */
  def checkpoint(claim: Claim,key: CheckpointKey,value: io.circe.Json): Unit = synchronized { accepted(claim,key,value); attemptOf(claim).advance() }
  private def accepted(claim: Claim,key: CheckpointKey,value: io.circe.Json): Unit = {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    publications.accepting(claim,key)
    val slot=(claim.jobId,claim.runId,key.stage,key.window,key.part)
    acceptedWork.get(slot).foreach { (input,stored) => Check(input==key.inputHash && IndexCheckpoints.hash(stored)==IndexCheckpoints.hash(value),"internal","immutable checkpoint output mismatch") }
    acceptedWork(slot)=(key.inputHash,value)
    if(key.stage==IndexingStage.Annotation) { partials.filterInPlace((slot,_) => !(slot._1==claim.jobId && slot._4==key.window)); activeChains.filterInPlace((slot,_) => !(slot._1==claim.jobId && slot._4==key.window)) }
  }
  /** A try that cannot end by its deadline is refused before it starts, as the store's admission refuses it. */
  private def within(operation: StoreOperation,deadline: scala.concurrent.duration.Deadline): Unit =
    if(deadline.isOverdue()) throw StorageFailure(StorageFailureClass.Unavailable,None,new MemoryFault(operation))
  /** The record of `c`'s attempt that an earlier try left, read again: the job stands under the claim's fence and run
    * as `left` says. */
  private def recorded[A](c: Claim)(left: PartialFunction[Job,A]): Option[A] = jobs.get(c.jobId).filter(_.claim==c).collect(left)
  def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: scala.concurrent.duration.Deadline): TransientOutcome = synchronized(faulted(StoreOperation.HoldTransient) {
    within(StoreOperation.HoldTransient,deadline)
    if(!valid(c)) recorded(c) {
      case j if j.state==JobState.Queued && j.error.contains(Jobs.transientCode) => TransientOutcome.Held(j.consecutive,j.until.get)
      case j if j.state==JobState.Failed && j.error.contains(Jobs.transientCode) => TransientOutcome.Exhausted(j.consecutive)
    }.getOrElse(TransientOutcome.Ended) else {
      val j=jobs(c.jobId)
      def record(consecutive: Int): Unit = { j.attempts-=1; j.error=Some(Jobs.transientCode); j.consecutive=consecutive; j.range=stopped(j,attemptOf(c)); stage.fold(failedStages.remove(c.jobId))(value => failedStages.put(c.jobId,value)); () }
      FailureRecord.transient(c.revision,headRevision(c),j.consecutive,attemptOf(c).progressed) match {
        case FailureRecord.Transient.Superseded => supersede(j); TransientOutcome.Ended
        case FailureRecord.Transient.Exhausted(consecutive) => j.state=JobState.Failed; j.until=None; record(consecutive); TransientOutcome.Exhausted(consecutive)
        case FailureRecord.Transient.Held(consecutive,delay) =>
          val end=now.plusNanos(delay.toNanos)
          j.state=JobState.Queued; j.until=Some(end); j.completed=0; j.total=None; record(consecutive); TransientOutcome.Held(consecutive,end)
      }
    }
  })
  def holdProvider(c: Claim,failure: ProviderFailure,deadline: scala.concurrent.duration.Deadline): ProviderOutcome = synchronized(faulted(StoreOperation.HoldProvider) {
    within(StoreOperation.HoldProvider,deadline)
    val code=failure.code.take(64)
    if(targeted(c) && !admitted(c)) { if(park(c)) ProviderOutcome.Parked else ProviderOutcome.Ended }
    else if(!valid(c)) recorded(c) {
      case j if j.state==JobState.Queued && j.until.nonEmpty && j.error.contains(code) => ProviderOutcome.Held(j.consecutive,j.until.get)
      case j if j.state==JobState.Failed && j.error.contains(code) => ProviderOutcome.Failed(j.consecutive,None)
    }.getOrElse(ProviderOutcome.Ended) else {
      val j=jobs(c.jobId)
      def record(consecutive: Int,refund: Int): Unit = { j.attempts-=refund; j.error=Some(code); j.consecutive=consecutive; j.range=stopped(j,attemptOf(c)); failedStages.put(c.jobId,failure.stage); () }
      FailureRecord.provider(c.revision,headRevision(c),j.attempts,j.consecutive,attemptOf(c).progressed,failure) match {
        case FailureRecord.Provider.Failed(consecutive,limit,refund) => j.state=JobState.Failed; j.until=None; record(consecutive,refund); ProviderOutcome.Failed(consecutive,Some(limit))
        case FailureRecord.Provider.Superseded => supersede(j); ProviderOutcome.Ended
        case FailureRecord.Provider.Held(consecutive,delay,refund) =>
          val end=now.plusNanos(delay.toNanos)
          j.state=JobState.Queued; j.until=Some(end); j.completed=0; j.total=None; record(consecutive,refund); ProviderOutcome.Held(consecutive,end)
      }
    }
  })
  private val published = mutable.Map.empty[UUID,(ContentView,IngestRequest,String)]
  private final case class Publication(sessionId: UUID,view: ContentView,format: Option[PassageFormat],chunks: List[IndexedChunk],problems: Option[ProblemsPublication])
  private val revisions=mutable.Map.empty[(UUID,Int),IngestRequest]
  private val revisionIdentities=mutable.Map.empty[(UUID,Int),UUID]
  private val generations=mutable.Map.empty[UUID,Publication]
  private val retired=mutable.Set.empty[UUID]
  private final case class Member(sessionId: UUID,revision: Int,jobId: UUID,runId: UUID)
  private final case class Rebuild(hash: String,result: OwnerReindexOutcome,epoch: Long,members: Vector[Member],completed: mutable.Set[UUID],retirement: mutable.Set[UUID])
  private val rebuilds=mutable.LinkedHashMap.empty[(String,UUID),Rebuild]
  private val removed=mutable.Set.empty[UUID]
  /** The users the store knows (`ch_users`, the projection of the directory): what the last start declared, what
    * earlier starts left, disabled, and the imperative accounts that have been active. The first start, which the
    * archive runs as it is made (below), writes the users `config` declares. */
  private val users=mutable.LinkedHashMap.empty[String,MemoryAccountUnits.User]
  private val sharing=mutable.Set.empty[(String,String)]
  /** What the archive keeps of its owners' mutations: the receipts, the groups with their members, the invitations
    * (MemoryOwnerRows). A membership added or removed advances the security epoch. */
  private val owned=new MemoryOwnerRows(clock,() => secured())
  /** The receipts the archive keeps of the owner's requests (ContractStore.receipts). */
  def receiptsOf(owner: String): Int = synchronized(owned.receiptsOf(owner))
  /** The end of an invitation the archive keeps (ContractStore.endInvitation). */
  def invitationEnd(invitation: UUID): Instant = synchronized(owned.end(invitation))
  /** The archive's units over its state and under its lock: the account units, with the rows of the shared account
    * library (the sessions, the tokens, the fingerprints and the imperative accounts), and over the same units the
    * owner's mutations (MemoryAccountUnits). */
  val accounts: MemoryAccountUnits = new MemoryAccountUnits(new MemoryAccountUnits.Archive {
    def monitor: AnyRef = DummyArchive.this
    def users: mutable.LinkedHashMap[String,MemoryAccountUnits.User] = DummyArchive.this.users
    def secured(): Unit = DummyArchive.this.secured()
    def targeted(owner: String): Unit = { target(owner); () }
    def kept(): () => Unit = {
      val (rows,epoch,held)=(DummyArchive.this.users.toList,securityEpoch,targets.toMap)
      () => { DummyArchive.this.users.clear(); DummyArchive.this.users++=rows; securityEpoch=epoch; targets.clear(); targets++=held }
    }
    // Everything a unit of an owner's mutations may change: what every account unit may (`kept`), the owner's rows,
    // sharing, and the sources and jobs with all that hangs on them, which a retry, a rebuild or a purge writes. A
    // source and a job are kept as copies, since those operations change them in place; everything else they add
    // or remove whole. The publications' and the uploads' part is theirs to keep (MemoryPublications, MemoryUploads).
    def keptWhole(): () => Unit = {
      val (account,rows,staged,attempts)=(kept(),owned.kept(),publications.kept(),memoryUploads.kept())
      val held=(sources.toList.map((key,head) => key -> head.copy()),jobs.toList.map((id,job) => id -> job.copy()),waiting.toMap,annotationEpochs.toMap,failedStages.toMap,acceptedWork.toMap,
        annotationAttempts.toMap,partials.toMap,activeChains.toMap,published.toMap,revisions.toMap,revisionIdentities.toMap,generations.toMap,retired.toSet,retirementQueue.toList,removed.toSet,
        purgedContent.toMap,rebuilds.toList,sharing.toSet)
      () => {
        account(); rows(); staged(); attempts()
        sources.clear(); sources++=held._1; jobs.clear(); jobs++=held._2; waiting.clear(); waiting++=held._3; annotationEpochs.clear(); annotationEpochs++=held._4
        failedStages.clear(); failedStages++=held._5; acceptedWork.clear(); acceptedWork++=held._6; annotationAttempts.clear(); annotationAttempts++=held._7
        partials.clear(); partials++=held._8; activeChains.clear(); activeChains++=held._9; published.clear(); published++=held._10; revisions.clear(); revisions++=held._11
        revisionIdentities.clear(); revisionIdentities++=held._12; generations.clear(); generations++=held._13; retired.clear(); retired++=held._14
        retirementQueue.clear(); retirementQueue++=held._15; removed.clear(); removed++=held._16; purgedContent.clear(); purgedContent++=held._17
        rebuilds.clear(); rebuilds++=held._18; sharing.clear(); sharing++=held._19
      }
    }
    def owned: MemoryOwnerRows = DummyArchive.this.owned
    def retryJob(owner: String,job: UUID): Unit = retryOwned(owner,job)
    def retryFailedPlan(owner: String): RetryFailedPlan = retryPlan(owner)
    def retryFailed(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): RetryFailedResult = retryFailedOwned(owner,request,targetProfile,selectionHash,confirm)
    def massRetryPlan(owner: String): MassRetryPlan = massPlan(owner)
    def massRetry(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): MassRetryResult = massRetryOwned(owner,request,targetProfile,selectionHash,confirm)
    def reindexPlan(owner: String): OwnerReindexPreview = preview(owner)
    def reindex(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome = DummyArchive.this.apply(owner,request,targetProfile,selectionHash,confirm)
    def reindexStatus(owner: String,request: UUID): ReindexStatusResult = status(owner,request)
    def purge(owner: String,source: UUID): Boolean = purgeOwned(owner,source)
  },clock)
  private def enabled(owner: String): Boolean = users.get(owner).exists(_.enabled)
  def leftover(generation: UUID)(body: => Unit): Unit = {
    def label(format: PassageFormat): Unit = synchronized { generations(generation)=generations(generation).copy(format=Some(format)) }
    label(PassageFormat.LegacyAnnotations)
    try body finally label(PassageFormat.ContextAwareProblems)
  }
  // A membership added or removed, and a user row that changes, advance the security epoch; one that is as it was does not.
  def share(owner: String,reader: String): Unit = synchronized { if(sharing.add((owner,reader))) secured() }
  def revokeSharing(owner: String,reader: String): Unit = synchronized { if(sharing.remove((owner,reader))) secured() }
  /** Every membership removed at once: what `share` gave, and the members of every group of the owners' mutations
    * (MemoryOwnerRows.dissolve), whose groups and invitations stay. Each one removed advances the security epoch, as
    * its revocation does; where there is none, nothing advances. (PostgreSQL's leg of the run authority empties its
    * table of members by one TRUNCATE, whose trigger advances the epoch once for the statement, whatever the table
    * held.) */
  def revokeAllSharing(): Unit = synchronized { val held=sharing.size; sharing.clear(); secured(held); owned.dissolve() }
  def setEnabled(owner: String,value: Boolean): Unit = synchronized { users.get(owner).filter(_.enabled!=value).foreach { user => users(owner)=user.copy(enabled=value); secured() } }
  /** What a purge leaves for the maintenance: the stored content of the purged sources' revisions, by source, as the
    * number of epochs that held it (`ch_epochs` and their rows; none for a revision outside the epoch layout). */
  private val purgedContent=mutable.Map.empty[UUID,Int]
  def leftBehind(id: UUID): Int = synchronized(purgedContent.getOrElse(id,0))
  /** The owner's purge (Auth, Operation.Purge), one unit: the source tombstoned and unpublished; its generations, the
    * staged ones too, its jobs and its revisions deleted, with all that hangs on them (accepted work and references,
    * the annotation ledger, partial answers, retirements). The revisions' stored content stays for `deletePurged`. The
    * tombstone and each deleted revision and generation advance the security epoch. */
  def purge(id: UUID): Unit = synchronized {
    val ((owner,key),source)=sources.find(_._2.id==id).getOrElse(throw new NoSuchElementException("no such source"))
    // First the source's live upload, as the owner's purge does (Auth, Operation.Purge): it ends Aborted, `purged`.
    memoryUploads.purged(owner,key)
    if(removed.add(id)) secured()
    published.remove(id); source.indexed=None
    val gone=jobs.values.filter(_.claim.sessionId==id).map(_.claim.jobId).toSet
    val staged=publications.purged(id,gone)
    purgedContent(id)=purgedContent.getOrElse(id,0)+staged.epochs
    val stored=generations.filter(_._2.sessionId==id).keys.toList
    stored.foreach { generation => generations.remove(generation); retired-=generation; retirementQueue-=generation; publications.dropped(generation) }
    secured(stored.size+staged.generations)
    jobs--=gone; waiting--=gone; annotationEpochs--=gone; failedStages--=gone; continuations.filterInPlace((slot,_) => !gone(slot._1))
    acceptedWork.filterInPlace((slot,_) => !gone(slot._1)); annotationAttempts.filterInPlace((slot,_) => !gone(slot._1))
    partials.filterInPlace((slot,_) => !gone(slot._1)); activeChains.filterInPlace((slot,_) => !gone(slot._1))
    val deleted=revisions.keys.filter(_._1==id).toList
    deleted.foreach { key => revisions.remove(key); revisionIdentities.remove(key) }
    secured(deleted.size)
  }
  /** The purge of a unit of the owner's mutations (OwnerUnit.purge): whether the source is the owner's, purged or
    * not; if it is, `purge`. */
  private def purgeOwned(owner: String,id: UUID): Boolean = sources.exists((key,head) => key._1==owner && head.id==id) && { purge(id); true }
  // What the indexes (MemorySearch) take of this archive's state: each head as the session reads answer of it (the
  // owner's indexing choice, the published view and what a read through it is refused, the session's view as a read
  // charges it, a job as a status read shows it), read once for one read of an index.
  /** The first configuration under the embedding space of this archive's process ([[space]]), as ConfigFile.resolved
    * makes a process's configuration of a file's settings and the space of a manifest: of it the indexes read the
    * dimensions of a query and of a piece. */
  protected def searchConfig: Config = config.copy(embedding=EmbeddingBlock.Declared(config.embedding).access.identified(space))
  protected def searchCatalog: IndexProfileCatalog = catalog
  protected def registeredSpace(profile: String): Option[String] = registry._2.get(profile).map(_._1)
  /** The stored form of the vectors of a registered space
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R24): every space of this archive has
    * the archive's form, with the space's own dimensions. */
  private def storedForm(space: String): StoredVector = form match {
    case SpaceForm.Piece => StoredVector.Piece
    case SpaceForm.Text => StoredVector.Text(space,ponygirls.retrieval.EmbeddingSpace.verified(space,registry._1(space)).dimensions)
  }
  protected def searchStored: StoredVector = storedForm(space.id)
  /** ContractStore.textVectors: of the configured space. */
  def textVectors: Set[(String,String)] = synchronized(publications.textVectors(space.id))
  protected def reading(reader: String): MemoryReading = {
    val heads=sources.values.filter(readable(_,reader)).toList.map { h =>
      val selected=target(h.owner)
      val stored=revisions.iterator.collect { case ((session,revision),request) if session==h.id => revision -> request }.toMap
      val publication=for { (view,_,profile) <- indexedView(h); generation <- view.generationId; kept <- generations.get(generation); request <- stored.get(view.revision) }
        yield MemoryPublished(view,profile,retired(generation),kept.format.contains(PassageFormat.ContextAwareProblems),refusal(selectView(reader,h.id,Some(view))),request,
          kept.chunks.filter(indexed => publications.searchable(indexed.chunk.id)).toVector,publications.generatedTags(generation))
      val job=jobs.values.find(j => j.claim.sessionId==h.id && j.claim.revision==h.revision && j.claim.profile==selected.profile)
      MemoryHead(h.id,h.owner,h.revision,h.request,stored,eligibility(h.owner)._1,selected.profile,publication,job.map(shown),job.exists(j => annotationEpochs.getOrElse(j.claim.jobId,0L)>0),viewBytes(h))
    }
    val known=enabled(reader)
    MemoryReading(known,if(known) target(reader).profile else "",known && eligibility(reader)._1,heads)
  }
  /** What `read` is refused, if it is. */
  private def refusal(read: => Any): Option[DomainError] = try { read; None } catch { case refused: DomainError => Some(refused) }
  /** TestPublications.stored in memory (ContractStore.storePublication): `chunks` as the claim's current-format
    * publication, without the publication's validation and without a lineage, the claim's job Complete. */
  def storePublication(c: Claim,chunks: List[IndexedChunk]): Unit = synchronized {
    Check(jobs.get(c.jobId).exists(j => j.state==JobState.Running && j.claim.runId==c.runId),"test","stored publication fixture job missing")
    val h=sources.values.find(_.id==c.sessionId).getOrElse(throw DomainError("test","stored publication fixture source missing"))
    val generation=UUID.randomUUID(); val view=ContentView(c.revision,Some(generation))
    // In a space of the form `text` a chunk has its owner's vector of its text: the first that was stored for it.
    val kept=storedForm(registry._2(c.profile)._1) match {
      case StoredVector.Piece => chunks
      case text: StoredVector.Text => chunks.map(indexed => indexed.copy(vector=publications.kept(text,c.owner,indexed.chunk.id,indexed.chunk.text,indexed.vector)))
    }
    publications.planted(generation,generations.collect { case (id,value) if value.sessionId==c.sessionId => id }.toSet,kept,c.jobId,c.runId)
    h.indexed=Some(c.revision); published(h.id)=(view,c.snapshot,c.profile)
    generations(generation)=Publication(c.sessionId,view,Some(PassageFormat.ContextAwareProblems),kept,None)
    val j=jobs(c.jobId); j.state=JobState.Complete; j.error=None; j.until=None; failedStages.remove(c.jobId); ()
  }
  def knownProfiles: Set[String] = synchronized(catalog.knownProfiles)
  private def target(owner: String): OwnerTarget = targets.getOrElseUpdate(owner,OwnerTarget(catalog.preferred.profile,0))
  users.keys.foreach(target)
  /** The registered embedding spaces and profiles (`ch_embedding_spaces`, `ch_index_profiles`): immutable once written.
    * Read by a registration, and by the question whether a second embedding space of a profile's annotation identity
    * is registered (MemoryPublications.Archive.secondSpace). No declaration that a suite can build describes a
    * registered profile otherwise (a profile's name is the hash of its description): the refusal below has no case. */
  private type Registry=(Map[String,io.circe.Json],Map[String,(String,IndexPolicy,io.circe.Json)])
  /** IndexProfiles.register over a registry: the profile written when absent; one that is there must be the same. */
  private def registered(known: Registry,profile: IndexProfile): Registry = {
    val (spaces,profiles)=known
    Check(spaces.getOrElse(profile.embedding.id,profile.embedding.json)==profile.embedding.json,"config","immutable embedding space descriptor mismatch")
    val described=(profile.embedding.id,profile.policy,profile.descriptor)
    Check(profiles.getOrElse(profile.profile,described)==described,"config","immutable index profile descriptor mismatch")
    (spaces.updated(profile.embedding.id,profile.embedding.json),profiles.updated(profile.profile,described))
  }
  private var registry: Registry = catalog.profiles.foldLeft((Map.empty,Map.empty): Registry)(registered)
  /** ContractStore.register: the profiles of `declared` registered, and nothing else of a start. */
  def register(declared: IndexProfileCatalog): Unit = synchronized { registry=declared.profiles.foldLeft(registry)(registered) }
  /** The runs that a job's run continues (`ch_run_continuations`): written by a start's retargeting alone, never
    * changed, and gone with their job at a purge. */
  private val continuations=mutable.Map.empty[(UUID,UUID),(UUID,UUID)]
  def continuationRecords: Map[(UUID,UUID),(UUID,UUID)] = synchronized(continuations.toMap)
  /** The records of the retargetings (`ch_embedding_space_changes`), in their order. */
  private val spaceChanges=mutable.ListBuffer.empty[EmbeddingSpaceChange.Record]
  def spaceChangeRecords: List[EmbeddingSpaceChange.Record] = synchronized(spaceChanges.toList)
  def runOf(job: UUID): UUID = synchronized(jobs(job).claim.runId)
  def retainTarget(owner: String,profile: String): Unit = synchronized {
    Check.text(profile,256)
    targets(owner)=OwnerTarget(profile,if(sources.values.exists(_.owner==owner)) target(owner).epoch+1 else 0)
  }
  private def key(r: IngestRequest) = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson,r.source)))
  def ingest(owner: String,r: IngestRequest): IngestReceipt = ingest(owner,r,r)
  /** ContractStore.ingestLegacy: `r` stored, the rules of an ingest judged of `r` with a start of the domain. */
  def ingestLegacy(owner: String,r: IngestRequest): IngestReceipt = ingest(owner,r,LegacyStart.judged(r))
  /** `r` stored as the source's next revision, once `judged` passes the rules of an ingest. */
  private def ingest(owner: String,r: IngestRequest,judged: IngestRequest): IngestReceipt = synchronized {
    SnapshotValidation.validate(judged,config)
    Check(enabled(owner),"unauthorized","owner disabled")
    val k=key(r); val digest=Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson,r)))
    receipts.get((owner,k,r.requestId)) match {
      case Some((d,out)) => Check(d==digest,"conflict","request changed"); out
      case None =>
        // Refused while an upload attempt of the source is live (PostgresUploads.admitIngest).
        memoryUploads.refuseIngest(owner,k)
        admitTarget(owner)
        val h=sources.getOrElseUpdate((owner,k),Head(UUID.randomUUID(),owner,r,0,None))
        Check(!removed(h.id),"gone","source purged")
        Check(h.revision==r.expectedRevision,"conflict","revision mismatch")
        // An upload attempt of the source whose lease has ended is recorded Expired by the ingest that stores a revision.
        memoryUploads.ingesting(owner,k)
        switchHead(owner,k,h,SnapshotProjection(r),r.requestId,digest)(publications.ingested(h.id,h.revision,revisions.get((h.id,h.revision-1)),h.request))
    }
  }
  /** The admission of an owner's target that an ingest and an upload make alike (Database.ingestTarget): its profile
    * must be one this archive's catalog executes. */
  private def admitTarget(owner: String): Unit = { catalog.resolve(target(owner).profile); () }
  /** The head switch, an ingest's and an upload's commit alike (PostgresArchive.ingest from its switch on): `request`
    * becomes the source's next revision, `layout` records where that revision is stored (its epoch), the jobs switch,
    * and the receipt is stored under the request id with `digest`. */
  private def switchHead(owner: String,k: String,h: Head,request: IngestRequest,requestId: UUID,digest: String)(layout: => Unit): IngestReceipt = {
    val selected=target(owner)
    h.request=request; h.revision+=1
    revisions((h.id,h.revision))=h.request; revisionIdentities((h.id,h.revision))=UUID.randomUUID()
    layout
    // Jobs.switched: the unfinished jobs of older revisions end superseded, but a Running one with a valid lease; the
    // new job waits since, and in the class of, the predecessor that Jobs.successorOrder names, else from now as fresh work.
    val (ended,kept)=jobs.values.filter(j => j.claim.sessionId==h.id && j.claim.revision<h.revision && Set(JobState.Queued,JobState.Running)(j.state)).toList.partition(!leased(_))
    def predecessors(of: List[Job]): List[Jobs.Predecessor] = of.map(j => Jobs.Predecessor(j.claim.jobId,j.claim.revision,j.state==JobState.Queued,ClaimRule.invalidated(j.state,j.claim.indexingEpoch,eligibility(owner)._2)))
    val inherited=Jobs.successorOrder(predecessors(ended),predecessors(kept)).map(waiting)
    ended.foreach(supersede)
    // Like PostgresArchive.claim: indexing carries the envelope and a reader of the messages.
    val indexed=h.request.copy(messages=Nil,files=Nil); val messages=ClaimedMessages.decoded(h.request.messages)
    val claim=Claim(UUID.randomUUID(),h.id,h.revision,0L,selected.profile,indexed,owner,selected.epoch,UUID.randomUUID(),RevisionBinding.captured(revisionIdentities((h.id,h.revision)),h.id,h.revision,indexed,messages),messages)
    jobs(claim.jobId)=Job(claim,JobState.Queued,0,None,0,None,None,0)
    waiting(claim.jobId)=inherited.map((since,bulk) => (since.orElse(Some(now)),bulk.orElse(Some(false)))).getOrElse((Some(now),Some(false)))
    val out=IngestReceipt(requestId,h.id,h.revision,claim.jobId); receipts((owner,k,requestId))=(digest,out); out
  }
  // Part uploads (UploadStore): MemoryUploads over this archive's state, each operation one unit under its monitor.
  /** A case's hold of an upload's unit (ContractStore.held): armed for one unit that reaches `point`, where `hold`
    * runs inside the monitor. */
  @volatile private var holding=Option.empty[(UploadPoint,() => Unit)]
  def holdAt(point: UploadPoint,hold: () => Unit): Unit = holding=Some((point,hold))
  private val memoryUploads=new MemoryUploads(new MemoryUploads.Archive {
    def now: Instant = DummyArchive.this.now
    def reading: Instant = DummyArchive.this.reading
    def enabled(owner: String): Unit = Check(DummyArchive.this.enabled(owner),"unauthorized","owner disabled")
    def admit(owner: String): Unit = admitTarget(owner)
    def source(owner: String,key: String): Option[MemoryUploads.Source] = sources.get((owner,key)).map(h => MemoryUploads.Source(h.id,h.revision,removed(h.id)))
    def head(source: UUID,revision: Int): Option[(UUID,IngestRequest)] = for { epoch <- publications.epochOf(source,revision); request <- revisions.get((source,revision)) } yield (epoch,request)
    def receipt(owner: String,key: String,requestId: UUID): Option[String] = receipts.get((owner,key,requestId)).map(_._1)
    def switch(owner: String,key: String,session: UUID,request: IngestRequest,epoch: UUID,requestId: UUID,digest: String): IngestReceipt = {
      val h=sources.getOrElseUpdate((owner,key),Head(session,owner,request,0,None))
      switchHead(owner,key,h,request,requestId,digest)(publications.stored(h.id,h.revision,epoch,request.messages.size))
    }
    def at(point: UploadPoint): Unit = holding.filter(_._1==point).foreach { (_,hold) => holding=None; hold() }
  })
  /** The uploads' port on this archive, as a server configured with `settings` and `policy` has it: the attempts are
    * the archive's, whichever view opened them. */
  def uploads(settings: Config,policy: UploadPolicy): UploadStore = new UploadStore {
    def limits: UploadLimits = UploadPolicy.limits(settings)
    def open(owner: String,open: UploadOpen): UploadState = DummyArchive.this.synchronized(memoryUploads.open(settings,policy,owner,open))
    def status(owner: String,id: UUID): UploadState = DummyArchive.this.synchronized(memoryUploads.status(settings,owner,id))
    def appendPart(owner: String,id: UUID,part: UploadPart,bodyBytes: Long): UploadState = DummyArchive.this.synchronized(memoryUploads.appendPart(settings,policy,owner,id,part,bodyBytes))
    def commit(owner: String,id: UUID): IngestReceipt = DummyArchive.this.synchronized(memoryUploads.commit(owner,id))
    def abort(owner: String,id: UUID): UploadState = DummyArchive.this.synchronized(memoryUploads.abort(settings,owner,id))
  }
  def uploadRecord(id: UUID): Option[UploadRecord] = synchronized(memoryUploads.record(id))
  def stagedMessages(id: UUID): Int = synchronized(memoryUploads.receivedMessages(id))
  def liveUploads(owner: String): Int = synchronized(memoryUploads.liveOf(owner))
  /** The end of an attempt's lease, read without the monitor (a unit may be held inside it). */
  def leaseEnd(id: UUID): Option[Instant] = memoryUploads.leaseEnd(id)
  /** Whether `reader` may read the source (PostgresArchive.visible): its owner, a reader the hook `share` gave the
    * owner's sessions to, and a member of a group that the owner is a member of. */
  private def readable(h: Head,reader: String): Boolean = !removed(h.id) && enabled(h.owner) && enabled(reader) && (h.owner==reader || sharing((h.owner,reader)) || owned.together(h.owner,reader))
  private def head(reader: String,id: UUID): Head = sources.values.find(h => h.id==id && readable(h,reader)).getOrElse(throw DomainError("not-found","session not found"))
  /** The source's published generation as a reader finds it: none while its owner's indexing is off (SessionReads,
    * ''Views''). The publication itself stays, for when the indexing is on again. */
  private def indexedView(h: Head): Option[(ContentView,IngestRequest,String)] = published.get(h.id).filter(_ => eligibility(h.owner)._1)
  private def indexedRevision(h: Head): Option[Int] = h.indexed.filter(_ => eligibility(h.owner)._1)
  def session(reader: String,id: UUID): SessionInfo = synchronized {
    val h=head(reader,id); selectView(reader,id,None); val value=indexedView(h)
    val (view,r)=value.map(x => (x._1,x._2)).getOrElse((ContentView(h.revision,None),h.request))
    SessionInfo(view,id,h.owner,h.revision,indexedRevision(h),r.metadata,r.source,r.completion,r.redacted)
  }
  def headSnapshot(reader: String,id: UUID): IngestRequest = synchronized(head(reader,id).request)
  /** The archive as its Activity index reads it, in one reading (MemoryActivity): the queue, and what its snapshot leaves out. */
  def activityReading: ActivityReading = synchronized(ActivityReading(queueSnapshot,jobs.keys.map(id => id -> queueRow(id)).toMap,failedStages.toMap,revisions.toMap,published.map((id,value) => id -> value._1.revision).toMap))
  def claim(profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,large: LargeJobs): Option[Claim] = synchronized {
    claimable(profiles,leaseSeconds); MemoryClaims.claim(queue,profiles,scope,leaseSeconds,large)(taking)
  }
  def claimInLane(profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,lane: ClaimLane): ClaimOutcome = synchronized {
    claimable(profiles,leaseSeconds); MemoryClaims.claimInLane(queue,profiles,scope,leaseSeconds,lane)(taking)
  }
  /** The checks of a claim of either order (PostgresArchive.claim). */
  private def claimable(profiles: Set[String],leaseSeconds: Int): Unit = { Check(profiles.nonEmpty && leaseSeconds>=0,"invalid","invalid claim profiles or lease"); profiles.foreach(catalog.resolve) }
  /** A claim's second unit, which a case can make the store fail: what the claim ends `lease-exhausted`, and its take. */
  private def taking(unit: => Option[Claim]): Option[Claim] = faulted(StoreOperation.Claim,(taken: Option[Claim]) => Some(taken.nonEmpty))(unit)
  /** The claim's owner is enabled and has the claim's target (PostgresArchive.ownerIndexing), whatever its indexing. */
  private def targeted(c: Claim): Boolean = enabled(c.owner) && target(c.owner)==OwnerTarget(c.profile,c.targetEpoch)
  private def valid(c: Claim): Boolean =
    targeted(c) && admitted(c) && !removed(c.sessionId) && c.revisionBinding.matches(c) && revisionIdentities.get((c.sessionId,c.revision)).contains(c.revisionBinding.id) && sources.values.exists(h => h.id==c.sessionId && h.owner==c.owner && h.revision>=c.revision) &&
      jobs.get(c.jobId).exists(j => j.claim==c && leased(j))
  /** Parks the job of a claim that its owner's indexing no longer admits (PostgresArchive.park): Queued at once under a
    * new fence, or ended superseded under a newer head, the claim's attempt refunded, whatever its lease; true when the
    * claim still held the job. */
  private def park(c: Claim): Boolean = {
    val holds=targeted(c) && !removed(c.sessionId) && sources.values.exists(h => h.id==c.sessionId && h.owner==c.owner && h.revision>=c.revision) && jobs.get(c.jobId).exists(j => j.claim==c && j.state==JobState.Running)
    if(holds) {
      val j=jobs(c.jobId); j.attempts-=1
      if(headRevision(c)>c.revision) supersede(j) else { j.state=JobState.Queued; j.until=None; j.claim=j.claim.copy(fence=j.claim.fence+1); j.completed=0; j.total=None }
    }
    holds
  }
  def progress(c: Claim,completedWindows: Int,totalWindows: Int): Boolean = synchronized {
    Check(completedWindows>=0 && totalWindows>=completedWindows,"invalid","invalid indexing progress")
    if(!valid(c)) false else {
      val j=jobs(c.jobId)
      if(j.completed>completedWindows || j.total.exists(_!=totalWindows)) false else { j.completed=completedWindows; j.total=Some(totalWindows); true }
    }
  }
  def defer(c: Claim,totalWindows: Int): Boolean = synchronized {
    if(!valid(c)) false else if(headRevision(c)>c.revision) { val j=jobs(c.jobId); supersede(j); j.total=Some(totalWindows); false } else {
      val j=jobs(c.jobId); j.state=JobState.Queued; j.attempts-=1; j.until=None; j.claim=j.claim.copy(fence=j.claim.fence+1); j.completed=0; j.total=Some(totalWindows); true
    }
  }
  def renew(c: Claim,leaseSeconds: Int): Boolean = synchronized {
    Check(leaseSeconds>0,"invalid","invalid claim lease")
    // An attempt that committed progress ends its job's run of consecutive failures.
    if(!valid(c)) false else { val j=jobs(c.jobId); j.until=Some(now.plusSeconds(leaseSeconds)); if(attemptOf(c).progressed) j.consecutive=0; true }
  }
  def publish(c: Claim,chunks: List[IndexedChunk]): Boolean = publishProblems(c,ProblemsPublication.rows(TestPublications.from(c,chunks)))
  /** Staged in memory part by part and switched (MemoryPublications.publish): resumable by the job's run, a root or
    * the next version of the parent's lineage. */
  def publishProblems(c: Claim,rows: ProblemRows): Boolean = synchronized(valid(c) && publications.publish(c,rows,attemptOf(c)))
  /** What the switches left for retirement. Queued (`ch_generation_retirements`): the generation a root's switch
    * replaced, and the generations an explicit rebuild's publication retired (their rows, search entries and own tags
    * went at that switch). Not queued: the search entries that a switch left without a published generation to hold
    * them (the replaced generation's and its lineage's after a root's switch, the parent's superseded pieces after an
    * incremental version's); a source's retirement finds them by what its published generation holds. */
  private val retirementQueue=mutable.LinkedHashSet.empty[UUID]
  /** The source's generations, and the pieces its published generation holds: what its retirement reads. */
  private def held(session: UUID): (Set[UUID],Set[UUID]) =
    (generations.collect { case (id,value) if value.sessionId==session => id }.toSet,
      published.get(session).flatMap(_._1.generationId).flatMap(generations.get).fold(Set.empty[UUID])(_.chunks.map(_.chunk.id).toSet))
  /** What is left for retirement (ContractStore.retirements): the queued generations and the search entries a
    * retirement would remove. */
  def pendingRetirements: Int = synchronized(retirementQueue.size+sources.values.iterator.map { h => val (origins,kept)=held(h.id); publications.retiring(origins,kept) }.sum)
  /** A source's retirements, completed (PostgresArchive.retire): its generations leave the queue, the search entries of
    * its generations that its published generation does not hold are removed, and the tag counts of the lineages that
    * the queued generations were versions of and the published one is not. */
  private def retireSource(session: UUID): Unit = {
    val (origins,kept)=held(session)
    val queued=retirementQueue.filter(origins).toSet
    retirementQueue--=queued
    publications.retire(origins,kept,queued,published.get(session).flatMap(_._1.generationId))
  }
  /** A run has ended (IndexCheckpoints, ''What is kept''; PostgreSQL decides the same of its stored rows,
    * IndexCheckpoints.removeEnded): its job is gone, holds another run, is Complete, or is Failed below its source's
    * head. Every job here has its source. */
  private def ended(job: UUID,run: UUID): Boolean =
    jobs.get(job).forall(j => j.claim.runId!=run || j.state==JobState.Complete || (j.state==JobState.Failed && j.claim.revision<headRevision(j.claim)))
  /** The embedding parts of ended runs, of every run or of `run` (job, run) alone, removed with the references that
    * name them; never a part that a reference of a run that has not ended names, and never a decision. One unit: this
    * archive has no bound a call. */
  private def removeEndedParts(run: Option[(UUID,UUID)]): Unit = {
    val pinned=publications.named(referrer => !ended(referrer._1,referrer._2))
    val removable=acceptedWork.keys.filter(slot => slot._3==IndexingStage.Embedding && run.forall(_==(slot._1,slot._2)) && ended(slot._1,slot._2) && !pinned(slot)).toSet
    acceptedWork--=removable; publications.unnamed(removable)
  }
  /** The source's retirements, then the embedding parts of the claim's run if it has ended (PostgresArchive.retire). */
  def retire(c: Claim): Unit = synchronized { retireSource(c.sessionId); removeEndedParts(Some((c.jobId,c.runId))) }
  def searchRows: SearchRows = synchronized(publications.searchRows)
  /** ContractStore.vectorWidths: of the session's generations that a publication switched to, the pieces that have a
    * search entry. */
  def vectorWidths(session: UUID): Set[Int] = synchronized(generations.valuesIterator.filter(_.sessionId==session).flatMap(_.chunks).collect { case indexed if publications.searchable(indexed.chunk.id) => indexed.vector.size }.toSet)
  def publicationParent(c: Claim): Option[PublicationParent] = synchronized(publications.parent(c))
  /** What the publications read and change of this archive (MemoryPublications.Archive). */
  private val publications=new MemoryPublications(config,new MemoryPublications.Archive {
    def current(claim: Claim): Boolean = valid(claim)
    def leased(claim: Claim): Boolean = jobs.get(claim.jobId).exists(j => j.claim==claim && DummyArchive.this.leased(j))
    def requirePolicy(claim: Claim): Unit = Check(catalog.resolve(claim.profile).policy==IndexPolicy.ContextAwareProblemsV1,"invalid","publication payload does not match profile policy")
    def dimensions: Int = space.dimensions
    def stored(profile: String): StoredVector = storedForm(registry._2.getOrElse(profile,throw DomainError("internal","a publication under a profile that is not registered"))._1)
    def job(id: UUID): Option[MemoryPublications.Queued] = jobs.get(id).map(j => MemoryPublications.Queued(j.claim.sessionId,j.claim.profile,j.claim.revision,j.claim.runId,j.claim.revisionBinding.id,j.claim.snapshot.digest))
    def published(session: UUID): Option[MemoryPublications.Published] = for { (view,_,profile) <- DummyArchive.this.published.get(session); id <- view.generationId; stored <- generations.get(id) }
      yield MemoryPublications.Published(id,view.revision,profile,retired(id),stored.format.contains(PassageFormat.ContextAwareProblems))
    def content(generation: UUID): Option[ProblemsPublication] = generations.get(generation).flatMap(_.problems)
    def accepted(slot: MemoryPublications.Slot): Option[io.circe.Json] = acceptedWork.get(slot).map(_._2)
    def acceptedInput(slot: MemoryPublications.Slot): Option[String] = acceptedWork.get(slot).map(_._1)
    def secondSpace(profile: String): Boolean = registry._2.get(profile).exists { (space,policy,descriptor) =>
      registry._2.values.exists((other,held,described) => held==policy && described==descriptor && other!=space)
    }
    def identity(profile: String): Map[String,String] = registry._2.get(profile).fold(Map.empty) { (_,policy,descriptor) =>
      registry._2.collect { case (other,(space,held,described)) if held==policy && described==descriptor => other -> space }
    }
    def continued(job: UUID,run: UUID): Option[(UUID,UUID)] = continuations.get((job,run))
    def rebuilding(claim: Claim): Boolean = rebuilds.values.exists(_.members.exists(member => member.jobId==claim.jobId && member.runId==claim.runId))
    def retiring(claim: Claim): Boolean = rebuilds.exists { case ((owner,_),value) => owner==claim.owner && value.epoch==claim.targetEpoch && value.result.targetProfile==claim.profile && !value.retirement(claim.sessionId) && value.members.exists(member => member.sessionId==claim.sessionId && member.revision<=claim.revision) }
    def supersede(claim: Claim): Unit = DummyArchive.this.supersede(jobs(claim.jobId))
    def switch(claim: Claim,generation: UUID,rows: ProblemsPublication): Boolean = publishGeneration(claim,generation,rows.chunks,IndexPolicy.ContextAwareProblemsV1,PassageFormat.ContextAwareProblems,Some(rows))
    def admitted(claim: Claim): Boolean = DummyArchive.this.admitted(claim)
    def live(job: UUID,run: UUID): Boolean = jobs.get(job).exists(j => Set(JobState.Queued,JobState.Running)(j.state) && j.claim.runId==run)
    def replaced(generation: UUID): Unit = { retirementQueue+=generation; () }
    def generationDeleted(): Unit = secured()
    def refuse(part: StoreOperation => Boolean): Unit = fault.filter(value => part(value.operation) && faultsLeft>0).foreach { value => faultsLeft-=1; throw StorageFailure(value.failureClass,None,new MemoryFault(value.operation)) }
  })
  /** The generation the job's current run has staged (ContractStore.staged) and the references of that run
    * (ContractStore.references). */
  def stagedGeneration(job: UUID): Option[UUID] = synchronized(publications.stagedBy(job))
  def resumeHint(job: UUID): Option[String] = synchronized(jobs(job).range.map(_.toString))
  def referenceRecords(job: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = synchronized(publications.referencesOf(job))
  def referenceRecords(job: UUID,run: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = synchronized(publications.referencesOf(job,run))
  private def publishGeneration(c: Claim,generation: UUID,chunks: List[IndexedChunk],policy: IndexPolicy,format: PassageFormat,problems: Option[ProblemsPublication]): Boolean = synchronized {
    if(!valid(c)) false else {
      Check(catalog.resolve(c.profile).policy==policy,"invalid","publication payload does not match profile policy")
      problems.foreach(_.validate(c,space.dimensions,ProblemPassages.Source(c.messages.decoded)))
      if(!valid(c)) false else if(published.get(c.sessionId).exists(_._1.revision>c.revision)) { supersede(jobs(c.jobId)); false } else {
        val h=head(c.owner,c.sessionId); h.indexed=Some(c.revision)
        val view=ContentView(c.revision,Some(generation))
        published(h.id)=(view,c.snapshot,c.profile)
        generations(generation)=Publication(c.sessionId,view,Some(format),chunks,problems)
        val captures=rebuilds.iterator.collect { case ((owner,_),value) if owner==c.owner && value.epoch==c.targetEpoch && value.members.exists(member => member.jobId==c.jobId && member.runId==c.runId && member.revision==c.revision) => value }.toList
        captures.foreach(_.completed+=c.sessionId)
        val retirements=rebuilds.iterator.collect { case ((owner,_),value) if owner==c.owner && value.epoch==c.targetEpoch && value.result.targetProfile==c.profile && !value.retirement(c.sessionId) && value.members.exists(member => member.sessionId==c.sessionId && member.revision<=c.revision) => value }.toList
        if(retirements.nonEmpty) {
          retirements.foreach(_.retirement+=c.sessionId)
          generations.iterator.filter { (id,value) => value.sessionId==c.sessionId && id!=generation && !retired(id) }.toList.foreach { (id,value) =>
            retired+=id; generations(id)=value.copy(chunks=Nil,problems=None); publications.dropped(id); retirementQueue+=id
          }
        }
        val j=jobs(c.jobId); j.state=JobState.Complete; j.error=None; j.until=None; failedStages.remove(c.jobId); true
      }
    }
  }
  private def selectView(reader: String,id: UUID,selector: Option[ContentView]): ContentView = {
    val h=head(reader,id)
    val view=selector.getOrElse(indexedView(h).map(_._1).getOrElse(ContentView(h.revision,None)))
    Check(view.revision>0,"invalid","content revision must be positive")
    Check(revisions.contains((id,view.revision)) && view.generationId.forall(g => generations.get(g).exists(p => p.sessionId==id && p.view==view)),"not-found","content view not found")
    Check(!view.generationId.exists(retired),"indexed-view-retired","indexed content view was retired by an explicit rebuild")
    Check(view.generationId.forall(g => generations(g).format.contains(PassageFormat.ContextAwareProblems)),"unavailable","indexed content view is not in the current passage format")
    Check(view.generationId.isEmpty || eligibility(h.owner)._1,"indexed-view-disabled","indexing is off for this session")
    view
  }
  // The raw files (RawStore): a revision's files are those of its request, whole; each call is one hold of the monitor.
  // The archive holds every file in memory and measures a revision by encoding it: it has no reading of its own to put
  // the raw read bound before, so the bound's refusal, its text and its case are the port's and what it spares is not.
  private def rawFiles(id: UUID,revision: Int): List[RawFile] = revisions.getOrElse((id,revision),throw DomainError("not-found","content view not found")).files
  private def rawBytes(file: RawFile): Array[Byte] = file.content.getBytes(java.nio.charset.StandardCharsets.UTF_8)
  private def described(files: List[RawFile]): List[RawFileInfo] = files.zipWithIndex.map((file,index) => RawFileInfo(index,file.path,file.sha256,rawBytes(file).length.toLong))
  /** `raw` is a reading unit of the archive's account units, with no judgement of a session: one hold of the monitor,
    * and refused, as every unit is, when the work of an open unit begins it (it would answer from that unit's
    * unfinished rows). */
  def raw(reader: String,id: UUID,revision: Option[Int]): RawResult = accounts.read { _ =>
    val h=head(reader,id); val selected=revision.getOrElse(h.revision)
    Check(selected>0,"invalid","content revision must be positive")
    val files=rawFiles(id,selected)
    val size=files.map(file => rawBytes(file).length.toLong).sum
    Check(size<=config.maxRawReadBytes,"too-large",s"raw revision of $size bytes exceeds the raw read bound of ${config.maxRawReadBytes} bytes")
    RawResult(files,selected)
  }
  /** One call of a browser session: the judgement first, in a unit of the archive's account units that only reads,
    * and the read inside that unit. The unit holds the monitor for the whole call, and refuses a judgement that
    * begins a unit of its own (MemoryAccountUnits, ''No unit inside a unit''). */
  private def judging[A](judged: AccountReading => Unit)(read: => A): A = accounts.read { unit => judged(unit); read }
  /** The archive's pin of a raw file ([[RawStore.Pin]]): the files of the pinned revision as the pin's call found
    * them, and the store that answered it (one `raws` of this archive). The class is private to the archive: no
    * other code, of this package either, can make one, so a pin of this class that names a store as its issuer was
    * answered by that store. */
  private final class RawPin(val issuer: RawStore,val id: UUID,val revision: Int,val file: RawFileInfo,val windowBytes: Int,val files: List[RawFile]) extends RawStore.Pin
  /** The raw files in windows of `windowBytes` ([[RawStore]]), over this archive's state: the same sources, revisions,
    * users and sharing that every other port of the archive answers from. `raw` is the archive's own. Strict: it
    * refuses a window that is not within its file, a window larger than its pin's size, and a pin that this store
    * did not answer: a fabricated one, and the pin of another `raws` of the same archive. */
  def raws(windowBytes: Int): RawStore = {
    require(windowBytes>=1,"a window holds at least one byte")
    new RawStore {
      def raw(reader: String,id: UUID,revision: Option[Int]): RawResult = DummyArchive.this.raw(reader,id,revision)
      def manifest(reader: String,judged: AccountReading => Unit,id: UUID,revision: Option[Int]): RawManifest = judging(judged) {
        val h=head(reader,id); val selected=revision.getOrElse(h.revision)
        RawManifest(id,selected,described(rawFiles(id,selected)))
      }
      def pin(reader: String,judged: AccountReading => Unit,id: UUID,revision: Int,file: Int): RawStore.Pin = judging(judged) {
        head(reader,id)
        val files=rawFiles(id,revision)
        val found=described(files).find(_.index==file).getOrElse(throw DomainError("not-found","raw file not found"))
        new RawPin(this,id,revision,found,windowBytes,files)
      }
      def window(reader: String,judged: AccountReading => Unit,pin: RawStore.Pin,from: Long,until: Long): Array[Byte] = {
        val pinned=pin match {
          case own: RawPin if own.issuer eq this => own
          case _ => throw new IllegalArgumentException("a raw window of a pin that this store did not answer")
        }
        judging(judged) {
          head(reader,pinned.id)
          Check(revisions.get((pinned.id,pinned.revision)).exists(_.files==pinned.files),"not-found","content view not found")
          val bytes=rawBytes(pinned.files(pinned.file.index))
          Check(0<=from && from<until && until<=bytes.length && until-from<=pinned.windowBytes,"internal","raw window out of range")
          java.util.Arrays.copyOfRange(bytes,from.toInt,until.toInt)
        }
      }
    }
  }
  // What the session reads (MemorySessionReads) take of this archive's state.
  protected def visibleSource(reader: String,id: UUID): MemorySource = { val h=head(reader,id); MemorySource(h.owner,h.revision,indexedRevision(h)) }
  protected def viewCharge(reader: String,id: UUID): Long = viewBytes(reader,id)
  protected def selectedView(reader: String,id: UUID,selector: Option[ContentView]): ContentView = selectView(reader,id,selector)
  protected def revisionOf(id: UUID,revision: Int): IngestRequest = revisions((id,revision))
  protected def chunksOf(generation: UUID): List[Chunk] = generations(generation).chunks.map(_.chunk)
  protected def visibleJobs(reader: String): List[JobInfo] = jobs.values.filter(j => sources.values.exists(h => h.id==j.claim.sessionId && readable(h,reader))).toList.map(shown)
  /** A job as a read shows it: as it is kept, but a Running attempt that its owner's indexing no longer admits as its
    * parking would leave it (IndexedJobRead.effective). */
  private def shown(j: Job): JobInfo = {
    val stage=failedStages.get(j.claim.jobId).flatMap(stage => IndexingFailureStage.parse(stage.toString))
    if(j.state==JobState.Running && !admitted(j.claim)) JobInfo(j.claim.jobId,j.claim.sessionId,j.claim.revision,JobState.Queued,math.max(j.attempts-1,0),j.error,0,None,stage)
    else JobInfo(j.claim.jobId,j.claim.sessionId,j.claim.revision,j.state,j.attempts,j.error,j.completed,j.total,stage)
  }
  def passages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView]): PassagesResult = synchronized {
    Check.contentPage(offset,limit); val view=selectView(reader,id,selector)
    view.generationId match {
      case None => PassagesResult(view,PassageFormat.Unindexed,Nil,0,offset)
      case Some(generation) =>
        val stored=generations(generation); val values=stored.problems.map(_.passages).getOrElse(Vector.empty)
        PassagesResult(view,PassageFormat.ContextAwareProblems,values.drop(offset).take(limit).map(ProblemsPublication.info).toList,values.size.toLong,offset)
    }
  }
  def passageSpans(reader: String,id: UUID,passageId: UUID,offset: Int,limit: Int,selector: Option[ContentView]): PassageSpansResult = synchronized {
    Check.contentPage(offset,limit); val view=selectView(reader,id,selector)
    val generation=view.generationId.getOrElse(throw DomainError("invalid","passage spans require an indexed content view"))
    val stored=generations(generation)
    val publication=stored.problems.getOrElse(throw DomainError("not-found","passage not found"))
    val passage=publication.passages.find(_.id==passageId).getOrElse(throw DomainError("not-found","passage not found"))
    val spans=publication.spans.iterator.filter(_.passageOrdinal==passage.ordinal).drop(offset).take(limit).map { span =>
      val s=span.source; PassageSourceSpan(s.messageId,s.messagePosition,s.start,s.end)
    }.toList
    PassageSpansResult(view,passageId,spans,passage.spanCount,offset)
  }
  private def failed(c: Claim,code: String,stage: Option[IndexingStage]): Unit = if(targeted(c) && !admitted(c)) { park(c); () } else if(valid(c)) {
    val j=jobs(c.jobId)
    FailureRecord.failure(c.revision,headRevision(c),j.attempts,code) match {
      case FailureRecord.Failure.Superseded => supersede(j)
      case decided =>
        val queued=decided==FailureRecord.Failure.Queued
        j.state=if(queued) JobState.Queued else JobState.Failed; j.until=None; j.error=Some(code.take(64)); j.consecutive=0; j.range=None
        if(queued) { j.completed=0; j.total=None }
        stage.fold(failedStages.remove(c.jobId))(value => failedStages.put(c.jobId,value)); ()
    }
  }
  def fail(c: Claim,code: String): Unit = synchronized(faulted(StoreOperation.Fail)(failed(c,code,None)))
  def fail(c: Claim,code: String,stage: IndexingStage): Unit = synchronized(faulted(StoreOperation.Fail)(failed(c,code,Some(stage))))
  private def ownerHeads(owner: String): List[Head] = sources.values.filter(h => h.owner==owner && !removed(h.id)).toList.sortBy(_.id.toString)
  private def ready(h: Head,profile: String): Boolean = published.get(h.id).exists(p => p._1.revision==h.revision && p._3==profile)
  /** The plan of a rebuild. Its selection is bound to the owner's indexing epoch, as PostgreSQL's is
    * (ReindexCohort.selection): a plan made before the owner's indexing was turned off or on is no longer the
    * selection. At epoch 0 the hashed text names no epoch, as PostgreSQL's does not. */
  def preview(owner: String): OwnerReindexPreview = synchronized {
    Check(enabled(owner),"unauthorized","owner disabled")
    val (allowed,indexingEpoch)=eligibility(owner)
    Check(allowed,"forbidden","indexing is disabled for this account")
    val current=target(owner); val destination=catalog.preferred
    val heads=ownerHeads(owner)
    val versions=heads.map(h => s"${h.id}:${h.revision}:${published.get(h.id).map(_._1)}")++jobs.values.filter(_.claim.owner==owner).toList.map(j => s"${j.claim}:${j.state}:${j.attempts}:${j.until}:${j.completed}:${j.total}")
    val bound=if(indexingEpoch==0) "" else s"indexing-epoch:$indexingEpoch:"
    OwnerReindexPreview(current.profile,destination.profile,Wire.hash(s"$owner:$current:${destination.profile}:$bound"+versions.mkString("|")),heads.size.toLong,0L,heads.size.toLong)
  }
  /** The apply of a rebuild, judged in PostgreSQL's order and refused with its texts (ReindexCohort.apply): the
    * request's validity; the owner enabled; the request id's earlier rebuild, which is answered again whatever the
    * owner's indexing is by then; and only for a request id that began none the owner's indexing, with the plan. */
  def apply(owner: String,requestId: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome = synchronized {
    Check(confirm && requestId!=null && selectionHash!=null && selectionHash.matches("[0-9a-f]{64}"),"invalid","valid rebuild selection and explicit confirmation required")
    Check(enabled(owner),"unauthorized","owner disabled")
    rebuilds.get((owner,requestId)) match {
      case Some(replay) =>
        Check(replay.hash==selectionHash && replay.result.targetProfile==targetProfile,"conflict","rebuild request ID bound to another selection")
        replay.result
      case None =>
        val plan=preview(owner)
        Check(plan.targetProfile==targetProfile && plan.selectionHash==selectionHash,"conflict","owner reindex selection changed; preview again")
        val epoch=target(owner).epoch+1; targets(owner)=OwnerTarget(targetProfile,epoch)
        val heads=ownerHeads(owner).toVector; var invalidated=0L
        jobs.values.filter(j => j.claim.owner==owner && Set(JobState.Running,JobState.Queued)(j.state)).foreach { j =>
          if(j.state==JobState.Running) invalidated+=1
          j.state=JobState.Failed; j.error=Some("explicit-rebuild-superseded"); j.claim=j.claim.copy(fence=j.claim.fence+1); j.until=None; failedStages.remove(j.claim.jobId)
        }
        val applied=now
        val members=heads.map { h =>
          val current=jobs.values.find(j => j.claim.sessionId==h.id && j.claim.revision==h.revision && j.claim.profile==targetProfile) match {
            // Written again under another run, its retry number 0 (ReindexCohort.apply).
            case Some(j) =>
              j.state=JobState.Queued; j.attempts=0; j.claim=j.claim.copy(fence=j.claim.fence+1,targetEpoch=epoch,runId=UUID.randomUUID()); j.until=None; j.completed=0; j.total=None; j.error=None; j.consecutive=0; j.range=None; failedStages.remove(j.claim.jobId)
              annotationEpochs.remove(j.claim.jobId); j.claim
            case None =>
              val indexed=h.request.copy(messages=Nil,files=Nil); val messages=ClaimedMessages.decoded(h.request.messages)
              val claim=Claim(UUID.randomUUID(),h.id,h.revision,0,targetProfile,indexed,owner,epoch,UUID.randomUUID(),RevisionBinding.captured(revisionIdentities((h.id,h.revision)),h.id,h.revision,indexed,messages),messages)
              jobs(claim.jobId)=Job(claim,JobState.Queued,0,None,0,None,None,0); claim
          }
          waiting(current.jobId)=(Some(applied),Some(true))
          Member(h.id,h.revision,current.jobId,current.runId)
        }
        val result=OwnerReindexOutcome(requestId,targetProfile,plan.heads,heads.size.toLong,0L,invalidated)
        rebuilds((owner,requestId))=Rebuild(selectionHash,result,epoch,members,mutable.Set.empty,mutable.Set.empty)
        result
    }
  }
  def status(owner: String,id: UUID): ReindexStatusResult = synchronized {
    Check(enabled(owner),"unauthorized","owner disabled")
    val rebuild=rebuilds.getOrElse((owner,id),throw DomainError("not-found","rebuild request not found"))
    val outcomes=rebuild.members.map { member =>
      if(rebuild.completed(member.sessionId)) "complete"
      else if(!sources.values.exists(h => h.id==member.sessionId && (h.revision==member.revision || jobs.get(member.jobId).exists(leased)) && !removed(h.id)) || target(owner)!=OwnerTarget(rebuild.result.targetProfile,rebuild.epoch) || !jobs.get(member.jobId).exists(_.claim.runId==member.runId)) "superseded"
      else if(jobs(member.jobId).state==JobState.Failed) "failed" else "pending"
    }
    ReindexStatusResult(id,rebuild.result.targetProfile,outcomes.size.toLong,outcomes.count(_=="complete").toLong,outcomes.count(_=="superseded").toLong,outcomes.count(_=="failed").toLong,outcomes.count(_=="pending").toLong)
  }
  def completed(owner: String): Boolean = synchronized {
    rebuilds.keysIterator.filter(_._1==owner).toList.lastOption.exists { (_,id) => val result=status(owner,id); result.complete==result.total }
  }

  // StorageMaintenance. Each step is one unit under the archive's lock. The in-memory archive keeps no literal-search
  // aids and nothing to tune: those steps find nothing to do.
  private def step(work: => Unit): cats.effect.IO[Unit] = cats.effect.IO(synchronized(work))
  def pruneCandidates: cats.effect.IO[Unit] = step(())
  /** The stored content of purged sources goes; the tombstone stays (`removed`). */
  def deletePurged: cats.effect.IO[Unit] = step { publications.erase(); purgedContent.clear() }
  /** Part uploads (MemoryUploads.sweep): ended leases recorded, what ended attempts received removed, old ended
    * attempts forgotten. */
  def sweepUploads: cats.effect.IO[Unit] = step(memoryUploads.sweep())
  def tune: cats.effect.IO[Unit] = step(())
  def sweepStaged: cats.effect.IO[Unit] = step(publications.sweep())
  /** Every source's retirements, completed, and the embedding parts of every ended run (StorageMaintenance.retire). */
  def retire: cats.effect.IO[Unit] = step { sources.values.foreach(h => retireSource(h.id)); publications.erase(); removeEndedParts(None) }

  // ArchiveLifecycle. The first phase of PostgresLifecycle.start, statement for statement where a port can tell; the
  // later phases are PostgreSQL's own. The users, the sessions, the configured tokens and the imperative accounts are
  // reconciled by the shared account library's installation over its in-memory rows (MemoryAccountUnits.install).
  private def unfinished(j: Job): Boolean = j.state==JobState.Queued || j.state==JobState.Running
  /** ClaimOrderSeed.bulkSql (D-i): a member of its owner's current rebuild cohort, with the member's run and the owner's
    * target epoch, a job that a retry took since a start or a rebuild last wrote it, or a job whose source has an
    * earlier publication: its published generation is of a registered profile of the policy and the descriptor of the
    * job's profile on another embedding space. */
  private def bulkWork(j: Job): Boolean =
    rebuilds.exists { case ((owner,_),rebuild) => owner==j.claim.owner && rebuild.epoch==target(owner).epoch && rebuild.members.exists(member => member.jobId==j.claim.jobId && member.runId==j.claim.runId) } ||
      annotationEpochs.getOrElse(j.claim.jobId,0L)>0 ||
      registry._2.get(j.claim.profile).exists { (space,policy,descriptor) =>
        published.get(j.claim.sessionId).flatMap(publication => registry._2.get(publication._3)).exists((held,of,described) => of==policy && described==descriptor && held!=space)
      }
  /** EmbeddingSpaceChange.retarget over this archive's state, part for part
    * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R1, U7.R3 to U7.R5, U7.R30, U7.R8), for
    * the deployment's profile `deployment`, which is registered. Every part is of the state as it was before: the
    * selection, the heads and the jobs to end and to close are read before anything is written. Not written here,
    * because no state of this archive reaches it: an unfinished job without its claim-order values, which the
    * start's fill has given every such job before the retargeting (one without them fails the start, `internal`,
    * before the retargeting writes). */
  private def retarget(deployment: String): Unit = {
    val (space,policy,descriptor)=registry._2(deployment)
    /** A registered profile of the deployment's annotation identity. */
    def identity(profile: String): Boolean = registry._2.get(profile).exists((_,held,described) => held==policy && described==descriptor)
    // U7.R1: the owners whose target is a registered profile of that identity on another embedding space.
    val moved=targets.toList.collect { case (owner,OwnerTarget(earlier,_)) if earlier!=deployment && identity(earlier) && registry._2(earlier)._1!=space => owner -> earlier }.toMap
    if(moved.nonEmpty) {
      val at=now
      val live=sources.values.filter(h => moved.contains(h.owner) && !removed(h.id)).toList
      // The job of each head under its owner's earlier target, unless the source is published under the deployment's
      // profile at its head: as it is before the retargeting, and whether the head revision is published under the
      // deployment's annotation identity.
      final case class Earlier(head: Head,job: UUID,run: UUID,state: JobState,attempts: Int,error: Option[String],stage: Option[IndexingStage],since: Option[Instant],bulk: Option[Boolean],published: Boolean)
      val heads=live.flatMap { h =>
        val atHead=published.get(h.id).filter(_._1.revision==h.revision).map(_._3)
        jobs.values.find(j => j.claim.sessionId==h.id && j.claim.revision==h.revision && j.claim.profile==moved(h.owner)).filterNot(_ => atHead.contains(deployment)).map { j =>
          val (since,bulk)=waiting(j.claim.jobId)
          Check(!unfinished(j) || (since.nonEmpty && bulk.nonEmpty),"internal","an unfinished job without its claim-order values after the start's fill")
          Earlier(h,j.claim.jobId,j.claim.runId,j.state,j.attempts,j.error,failedStages.get(j.claim.jobId),since,bulk,atHead.exists(identity))
        }
      }
      val others=jobs.values.filter(j => live.exists(_.id==j.claim.sessionId) && j.claim.profile!=deployment).toList
      val (ended,closed)=(others.filter(unfinished),others.filter(j => j.state==JobState.Failed && j.claim.revision==headRevision(j.claim)))
      // U7.R3: each target at its next epoch.
      moved.keys.foreach(owner => targets(owner)=OwnerTarget(deployment,targets(owner).epoch+1))
      // U7.R4: unfinished jobs of other profiles end, with another run and without their partial answers and chain
      // markers; jobs of other profiles that had failed at their source's head get another run.
      ended.foreach { j =>
        j.state=JobState.Failed; j.error=Some(EmbeddingSpaceChange.superseded); j.claim=j.claim.copy(fence=j.claim.fence+1,runId=UUID.randomUUID()); j.until=None; failedStages.remove(j.claim.jobId)
      }
      val gone=ended.map(_.claim.jobId).toSet
      val chains=partials.keys.count(slot => gone(slot._1))
      partials.filterInPlace((slot,_) => !gone(slot._1)); activeChains.filterInPlace((slot,_) => !gone(slot._1))
      closed.foreach(j => j.claim=j.claim.copy(runId=UUID.randomUUID()))
      // U7.R5: the job of each head under the deployment's profile, by the earlier job's state and the publication.
      val made=heads.filterNot(earlier => earlier.state==JobState.Complete && !earlier.published).map { earlier =>
        val h=earlier.head
        val carried=earlier.state==JobState.Failed && !earlier.published
        val (state,attempts,error,stage)=if(carried) (JobState.Failed,earlier.attempts,earlier.error,earlier.stage) else (JobState.Queued,0,None,None)
        val order=if(earlier.state==JobState.Queued || earlier.state==JobState.Running) (earlier.since,earlier.bulk) else (Some(at),Some(true))
        val job=jobs.values.find(j => j.claim.sessionId==h.id && j.claim.revision==h.revision && j.claim.profile==deployment) match {
          // Written again, as an owner's rebuild writes such a row: a new fence, another run, its progress cleared, its
          // retry number 0.
          case Some(j) =>
            j.state=state; j.attempts=attempts; j.claim=j.claim.copy(fence=j.claim.fence+1,runId=UUID.randomUUID()); j.until=None; j.completed=0; j.total=None; j.error=error; j.consecutive=0; j.range=None
            annotationEpochs.remove(j.claim.jobId); j
          case None =>
            val indexed=h.request.copy(messages=Nil,files=Nil); val messages=ClaimedMessages.decoded(h.request.messages)
            val claim=Claim(UUID.randomUUID(),h.id,h.revision,0L,deployment,indexed,h.owner,targets(h.owner).epoch,UUID.randomUUID(),RevisionBinding.captured(revisionIdentities((h.id,h.revision)),h.id,h.revision,indexed,messages),messages)
            val j=Job(claim,state,attempts,None,0,None,error,0); jobs(claim.jobId)=j; j
        }
        stage.fold(failedStages.remove(job.claim.jobId))(value => failedStages.put(job.claim.jobId,value))
        waiting(job.claim.jobId)=order
        (earlier,job)
      }
      // U7.R30: a job in the place of an unfinished or a failed one continues the run that job had.
      val continued=made.filter(_._1.state!=JobState.Complete)
      continued.foreach((earlier,job) => continuations((job.claim.jobId,job.claim.runId))=(earlier.job,earlier.run))
      // U7.R8: the record.
      spaceChanges+=EmbeddingSpaceChange.Record(at,deployment,space,moved.values.toSet.size,moved.size,ended.size,made.count(_._2.state==JobState.Queued),made.count(_._2.state==JobState.Failed),continued.size,chains)
      ()
    }
  }
  def start(declaration: ArchiveDeclaration,report: String => Unit): Unit = {
    val line=synchronized {
      // One atomic phase: a refusal at any point of it leaves the archive as it was. What the phase changes before its
      // last point of refusal (the installation) is put back, the library's rows by `accounts.phase`; the registry and
      // the targets are written after it.
      val before=(jobs.toList.map((id,job) => id -> job.copy()),waiting.toMap,partials.toMap,activeChains.toMap,users.toList,securityEpoch,failedStages.toMap)
      try accounts.phase {
        // 001.sql: the unfinished jobs of older revisions end superseded, whatever their lease. 010_index_checkpoints.sql,
        // at every start: a job that ended so has no stage of a last failure (every other supersession here removes it
        // as it ends the job).
        jobs.values.filter(j => unfinished(j) && j.claim.revision<headRevision(j.claim)).foreach { j =>
          j.state=JobState.Failed; j.error=Some(Jobs.supersededRevision); j.claim=j.claim.copy(fence=j.claim.fence+1); j.until=None; failedStages.remove(j.claim.jobId)
        }
        // ClaimOrderSeed.startFill: only what is missing, all from one time.
        val at=now
        val filled=jobs.values.filter(j => unfinished(j) && { val (since,bulk)=waiting(j.claim.jobId); since.isEmpty || bulk.isEmpty }).toList
        filled.foreach { j => val (since,bulk)=waiting(j.claim.jobId); waiting(j.claim.jobId)=(since.orElse(Some(at)),bulk.orElse(Some(bulkWork(j)))) }
        // AnnotationPartials.supersededAtStart.
        val superseded=jobs.values.filter(j => j.state==JobState.Failed && j.error.contains(Jobs.supersededRevision)).map(_.claim.jobId).toSet
        partials.filterInPlace((slot,_) => !superseded(slot._1)); activeChains.filterInPlace((slot,_) => !superseded(slot._1))
        // The declaration's profiles, checked against the registry here and registered when the phase ends.
        val registering=declaration.profiles.profiles.foldLeft(registry)(registered)
        val declared=declaration.users
        // The declaration's rule, before a user is written: as PostgresLifecycle applies it.
        DeclaredDirectoryRule(declared.map(user => user.id -> user.login))
        // The installation, the library's: it reads the switch of the imperative accounts and the tokens (a
        // declaration that cannot be read refuses the start there, before a user is written), refuses what it
        // refuses, and in its `installing` writes the users: all disabled, then the declared ones written, then,
        // with the imperative accounts on, the active ones enabled again; a row that a write changes advances the
        // security epoch, at each of the writes (a new row does not: it is no change of a user), and so does each
        // session the installation removes. A login is unique among the users (`ch_users.login`): the store refuses
        // a second one.
        accounts.install(declared,declaration.accountsEnabled,declaration.tokens)
        // Nothing refuses the phase from here on. The process that started executes the declaration's profiles.
        registry=registering
        catalog=declaration.profiles
        users.keys.foreach(owner => targets.getOrElseUpdate(owner,OwnerTarget(declaration.profiles.preferred.profile,0)))
        retarget(declaration.profiles.preferred.profile)
        ArchiveLifecycle.startFillLine(filled.size)
      } catch { case refused: Throwable =>
        before._1.foreach { (id,was) => val job=jobs(id); job.claim=was.claim; job.state=was.state; job.until=was.until; job.error=was.error }
        waiting.clear(); waiting++=before._2
        partials.clear(); partials++=before._3; activeChains.clear(); activeChains++=before._4
        users.clear(); users++=before._5
        securityEpoch=before._6
        failedStages.clear(); failedStages++=before._7
        throw refused
      }
    }
    report(line)
  }
  /** ClaimOrderSeed.reseed: every unfinished job waits from one time and is filed by `bulkWork`. */
  def reseedClaimOrder(): ClaimOrderReseed = synchronized {
    val at=now; val seeded=jobs.values.filter(unfinished).toList
    seeded.foreach(j => waiting(j.claim.jobId)=(Some(at),Some(bulkWork(j))))
    ClaimOrderReseed(seeded.size,seeded.count(j => waiting(j.claim.jobId)._2.contains(true)))
  }
  /** The imperative accounts are the shared account library's rows: its count of the active ones. */
  def activeImperativeAccounts(): Int = accounts.activeImperative()
  /** Refused: the library reads no account's second-factor key for a caller, and this archive keeps none. */
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int =
    throw new UnsupportedOperationException("the in-memory archive keeps no key of an imperative account's second factor: the accounts sealed by another key are not counted here")
  // The first start of `config`, as the class states: the declared users with their fingerprints, the configured
  // tokens, the targets. Last in the class: every part of the archive's state is made by now.
  start(ArchiveDeclaration.of(config,catalog),_ => ())
}
abstract class ArchiveContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case's archive and configuration, and its store for what the archive's port does not read. */
  def withArchive(f: (SessionArchive,Config,ContractStore) => Unit): Unit = adapter.store(Fixtures.config())(store => f(store.archive,store.config,store))
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("B-Atomic/GoodCommunication regression: display NUL projection preserves raw fidelity and binds the original request") { withArchive { (a,c,s) =>
    val original=Fixtures.snapshot(); val value="\u0000start\u0000middle\u0000\t\nend\u0000😀"
    val raw=io.circe.Json.obj("id"->io.circe.Json.fromString("u"),"text"->io.circe.Json.fromString(value)).noSpaces+"\n"
    val metadata=original.metadata.copy(title=value,project=Some(value),gitRemote=Some(value),gitBranch=Some(value),gitCommit=Some(value),producer=value,model=Some(value),tags=List(value))
    val request=original.copy(metadata=metadata,messages=List(Message("u",None,"user",value,None,0)),files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val receipt=a.ingest("a",request); val stored=s.headSnapshot("a",receipt.sessionId)
    val display=value.replace("\u0000","\\u0000")
    assertEquals(stored.messages.head.text,display)
    assertEquals(stored.metadata,metadata.copy(title=display,project=Some(display),gitRemote=Some(display),gitBranch=Some(display),gitCommit=Some(display),producer=display,model=Some(display),tags=List(display)))
    assertEquals(stored.files,request.files); assertEquals(stored.digest,request.digest)
    assertEquals(a.ingest("a",request),receipt)
    assertEquals(intercept[DomainError](a.ingest("a",request.copy(messages=stored.messages,metadata=stored.metadata))).code,"conflict")
    val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assertEquals((claim.snapshot,claim.messages.decoded),(stored.copy(messages=Nil,files=Nil),stored.messages)); assert(a.publish(claim,Nil))
    assertEquals(a.session("a",receipt.sessionId).metadata,stored.metadata)
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication regression: scalar and repeated display NULs terminate fragment derivation") { withArchive { (a,c,s) =>
    List("\u0000","\u0000\u0000","\u0000start","end\u0000","mid\u0000dle").foreach { text =>
      val original=Fixtures.snapshot()
      val raw=io.circe.Json.obj("id"->io.circe.Json.fromString("u"),"text"->io.circe.Json.fromString(text)).noSpaces+"\n"
      val request=original.copy(messages=List(Message("u",None,"user",text,None,0)),files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
      val receipt=a.ingest("a",request); val stored=s.headSnapshot("a",receipt.sessionId)
      val fragments=Fragments.split(stored.messages)
      assertEquals(fragments.map(_.text).mkString,text.replace("\u0000","\\u0000"))
      assertEquals(fragments.last.spans.last.end,stored.messages.head.text.length)
      assertEquals(stored.files,request.files)
    }
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication regression: metadata tags obey the length bound after display projection") { withArchive { (a,c,s) =>
    val original=Fixtures.snapshot()
    List(123,127).foreach { count =>
      val overflow=original.copy(metadata=original.metadata.copy(tags=List("a"*count+"\u0000")))
      assertEquals(intercept[DomainError](a.ingest("a",overflow)).code,"invalid")
    }
    List("a"*128,"a"*122+"\u0000","a"*126+"\t\n").foreach { tag =>
      val request=Fixtures.snapshot().copy(metadata=original.metadata.copy(tags=List(tag)))
      val receipt=a.ingest("a",request)
      val stored=s.headSnapshot("a",receipt.sessionId)
      assertEquals(stored.metadata.tags,List(tag.replace("\u0000","\\u0000")))
      assertEquals(stored.metadata.tags.head.length,128)
      assertEquals(stored.files,request.files)
    }
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication regression: unsupported structured NUL and non-scalar Unicode are domain errors") { withArchive { (a,c,s) =>
    val r=Fixtures.snapshot()
    val invalid: List[IngestRequest => IngestRequest]=List(
      r => r.copy(source=r.source.copy(collectorNamespace="bad\u0000")),
      r => r.copy(source=r.source.copy(discoveryRootId="bad\u0000")),
      r => r.copy(source=r.source.copy(producerSessionId="bad\u0000")),
      r => r.copy(source=r.source.copy(subagentId=Some("bad\u0000"))),
      r => r.copy(files=r.files.map(_.copy(path="bad\u0000"))),
      r => r.copy(files=r.files.map(_.copy(sha256="bad\u0000"))),
      r => r.copy(digest="bad\u0000"),
      r => r.copy(metadata=r.metadata.copy(workdir=Some("bad\u0000"))),
      r => r.copy(metadata=r.metadata.copy(startedAt=Some("bad\u0000"))),
      r => r.copy(metadata=r.metadata.copy(endedAt=Some("bad\u0000"))),
      r => r.copy(messages=r.messages.map(_.copy(id="bad\u0000"))),
      r => r.copy(messages=r.messages.map(_.copy(parentId=Some("bad\u0000")))),
      r => r.copy(messages=r.messages.map(_.copy(role="bad\u0000"))),
      r => r.copy(messages=r.messages.map(_.copy(timestamp=Some("bad\u0000")))),
      r => r.copy(messages=r.messages.map(_.copy(text="bad"+0xd800.toChar))),
      r => r.copy(metadata=r.metadata.copy(title="bad"+0xdc00.toChar)),
      r => r.copy(files=r.files.map(_.copy(path="bad"+0xd800.toChar))),
      r => r.copy(source=r.source.copy(collectorNamespace="bad"+0xdc00.toChar))
    )
    invalid.foreach(change => assertEquals(intercept[DomainError](a.ingest("a",change(r))).code,"invalid"))
  }}
  on(StorePart.Content,StorePart.Jobs)("an ingest refuses a start that the time rule of search does not place as `invalid` and stores nothing of the request; a start at the ends of the rule's domain is stored as it is written, and the end of a session is not bound by the rule") { withArchive { (a,c,s) =>
    def started(text: String,request: IngestRequest=Fixtures.snapshot()): IngestRequest = request.copy(metadata=request.metadata.copy(startedAt=Some(text)))
    // The year 0000 and a year with a sign; an offset of 16 hours or more; a second 60 with a fraction of a microsecond or more.
    val outside=List("0000-01-01T00:00:00Z","0000-12-31T24:00:00Z","+10000-01-01T00:00:00Z","+09999-12-31T00:00:00Z","-0001-01-01T00:00:00Z","+1000000000-12-31T23:59:59.999999999Z",
      "2026-01-01T00:00:00+16:00","2026-01-01T00:00:00+17:00","2026-01-01T00:00:00-16:00","2026-01-01T00:00:00-18:00","2026-02-03T23:59:60.5Z","2026-02-03T23:59:60.000000501Z")
    val request=Fixtures.snapshot()
    def refusal(ingest: => Any): Option[String] = try { ingest; None } catch { case refused: DomainError => Some(refused.code) }
    val admitted=outside.filter(text => !refusal(a.ingest("a",started(text,request))).contains("invalid"))
    assertEquals(admitted,Nil,"starts outside the domain that an ingest did not refuse `invalid`")
    // Nothing of the refused requests is kept: no job waits, and the request is ingested under its id as the source's first revision.
    assertEquals(a.claim(Set(c.profile),ClaimScope.Owner("a"),300),None)
    val receipt=a.ingest("a",request); assertEquals(receipt.revision,1); assertEquals(s.headSnapshot("a",receipt.sessionId).metadata.startedAt,request.metadata.startedAt)
    val inside=List("0001-01-01T00:00:00Z","9999-12-31T23:59:59.999999999Z","9999-12-31T24:00:00Z","2026-01-01T00:00:00+15:59:59","2026-01-01T00:00:00-15:59","2026-02-03T23:59:60Z","2026-02-03T23:59:60.0000005Z","2026-02-03t00:00:00.z")
    inside.foreach(text => assertEquals(s.headSnapshot("a",a.ingest("a",started(text)).sessionId).metadata.startedAt,Some(text)))
    val ended=Fixtures.snapshot(); val end=Some("0000-01-01T00:00:00+17:00")
    assertEquals(s.headSnapshot("a",a.ingest("a",ended.copy(metadata=ended.metadata.copy(endedAt=end))).sessionId).metadata.endedAt,end)
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication: supported non-NUL controls in opaque IDs paths and display text remain unchanged") { withArchive { (a,c,s) =>
    val original=Fixtures.snapshot(); val value="tab\tline\ncarriage\r"
    val r=original.copy(source=original.source.copy(collectorNamespace=value,discoveryRootId=value,producerSessionId=value,subagentId=Some(value)),files=original.files.map(_.copy(path=value)),metadata=original.metadata.copy(title=value,workdir=Some(value)),messages=original.messages.map(_.copy(id=value,parentId=None,role=value,text=value,timestamp=Some(value))))
    val receipt=a.ingest("a",r)
    assertEquals(s.headSnapshot("a",receipt.sessionId),r)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG/GoodCommunication specified: Historian revisions reuse source identity, durable receipts, CAS and generic indexing jobs") { withArchive { (a,c,s) =>
    val original=HistorianFixtures.snapshot(); val first=a.ingest("a",original)
    assertEquals(a.ingest("a",original),first)
    assertEquals(s.headSnapshot("a",first.sessionId),original)
    assertEquals(intercept[DomainError](a.ingest("a",original.copy(metadata=original.metadata.copy(title="changed replay")))).code,"conflict")
    val older=a.claim(Set(c.profile),ClaimScope.Owner("a"),300).get
    val revised=HistorianFixtures.next(original); val second=a.ingest("a",revised)
    assertEquals(second.sessionId,first.sessionId); assertEquals(second.revision,2); assert(second.jobId!=first.jobId)
    assertEquals(a.ingest("a",original),first); assertEquals(a.ingest("a",revised),second)
    assertEquals(intercept[DomainError](a.ingest("a",original.copy(requestId=UUID.randomUUID()))).code,"conflict")
    assertEquals(s.headSnapshot("a",first.sessionId),revised)
    assert(a.publishProblems(older,ProblemPublicationFixtures.oneProblem(older)))
    val current=a.claim(Set(c.profile),ClaimScope.Owner("a"),300).get
    assertEquals(current.jobId,second.jobId); assertEquals((current.snapshot,current.messages.decoded),(revised.copy(messages=Nil,files=Nil),revised.messages))
    assertEquals(current.messages.decoded.head.role,"historian")
    val publication=ProblemPublicationFixtures.oneProblem(current)
    assertEquals(publication.chunks.map(_.chunk.text).mkString,revised.messages.head.text)
    assert(a.publishProblems(current,publication))
    assertEquals(a.session("a",first.sessionId).indexedRevision,Some(2))
    assertEquals(a.session("a",first.sessionId).source,original.source)
    assertEquals(intercept[DomainError](s.headSnapshot("b",first.sessionId)).code,"not-found")
  }}
  on(StorePart.Content)("B-Atomic/GoodCommunication: durable replay binding CAS and raw retention") { withArchive { (a,c,s) =>
    val r=Fixtures.snapshot(); val out=a.ingest("a",r)
    assertEquals(a.ingest("a",r),out)
    assertEquals(s.headSnapshot("a",out.sessionId),r)
    assertEquals(intercept[DomainError](a.ingest("a",r.copy(metadata=r.metadata.copy(title="different")))).code,"conflict")
    assertEquals(intercept[DomainError](a.ingest("a",r.copy(requestId=UUID.randomUUID()))).code,"conflict")
    assertEquals(a.ingest("a",r.copy(requestId=UUID.randomUUID(),expectedRevision=1)).revision,2)
    assertEquals(intercept[DomainError](s.headSnapshot("b",out.sessionId)).code,"not-found")
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("B-Atomic/GoodCommunication: discovery binds published source while head remains explicitly readable") { withArchive { (a,c,s) =>
    val r=Fixtures.snapshot(); val out=a.ingest("a",r)
    assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil))
    a.ingest("a",r.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=r.metadata.copy(title="new-head")))
    val selected=a.session("a",out.sessionId)
    assertEquals(selected.view.revision,1); assert(selected.view.generationId.isDefined)
    assertEquals(selected.revision,2); assertEquals(selected.metadata.title,r.metadata.title)
    assertEquals(s.headSnapshot("a",out.sessionId).metadata.title,"new-head")
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("B-Atomic/GoodCommunication: a worker whose lease expired cannot publish over newer archive head") { withArchive { (a,c,s) =>
    val r=Fixtures.snapshot(); val out=a.ingest("a",r); val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,0).get
    a.ingest("a",r.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assert(!a.publish(claim,Nil)); assertEquals(a.session("a",out.sessionId).indexedRevision,None)
    val fresh=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assert(a.publish(fresh,Nil)); assertEquals(a.session("a",out.sessionId).indexedRevision,Some(2))
    assert(!a.publish(fresh,Nil))
  }}
}
final class ArchiveDummyTest extends ArchiveContract(MemoryAdapter)
final class ArchivePostgresTest extends ArchiveContract(PostgresAdapter)
/** The same cases on a space of the form `text` (SV.R26: the purge's legs), on PostgreSQL. */
final class ArchivePostgresPieceTest extends ArchiveContract(new PostgresFormAdapter(SpaceForm.Piece))
final class ArchiveClickHouseTest extends ArchiveContract(chronicle.storage.clickhouse.ClickHouseAdapter)
