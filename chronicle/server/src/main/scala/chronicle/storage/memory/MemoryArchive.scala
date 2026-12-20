package chronicle.storage.memory

import chronicle.*

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.time.Instant
import java.util.concurrent.TimeUnit.{MICROSECONDS,NANOSECONDS,SECONDS}
import java.util.concurrent.locks.ReentrantLock
import scala.concurrent.duration.Deadline
import scala.collection.mutable
import ponygirls.auth.{AccountFailure,IndexingChoice,IndexingPolicy,IndexingPreference,IndexingPreferences}
import ponygirls.retrieval.RetrievalUnit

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
  private[memory] def kept(): () => Unit = {
    val progress=advanced.get(); val range=stopped.get()
    () => { advanced.set(progress); stopped.set(range) }
  }
  override def toString: String = "MemoryAttempt"
}
/** The in-memory archive: one object and one lock for every port of the archive, as the PostgreSQL adapters share one
  * database. `clock` is the store's clock: leases and holds are judged by it alone, as PostgreSQL judges them by the
  * database's. It starts with no users; [[start]] installs the declaration before any request is served. It is one
  * process at a time: the profiles and indexing default are those of the current deployment.
  * Part uploads use the same state and lock: their commit is this archive's head switch. */
private[chronicle] class MemoryArchive(config: Config,built: IndexProfileCatalog,clock: java.time.Clock,vectorForm: MemoryVectorForm,placement: MemoryFilePlacement.Selection) extends SessionArchive with OwnerReindex with MemorySessionReads with MemorySearch with AccessEpochs with StorageMaintenance with ArchiveLifecycle {
  def this(config: Config,built: IndexProfileCatalog,clock: java.time.Clock,vectorForm: MemoryVectorForm) =
    this(config,built,clock,vectorForm,MemoryFilePlacement.Native)
  import chronicle.storage.files.{EraseClaim,OwnerIdentity,OwnerScope,Shard}
  private val externalFiles=placement match {
    case MemoryFilePlacement.Native => None
    case selected: MemoryFilePlacement.OnBytes => Some(new MemoryFilePlacement.External(selected))
  }
  protected def afterRawEraseAck(): Unit = ()
  private val lock=new ReentrantLock()
  private val units=new MemoryUnit.Scope
  private lazy val searchState=new MemorySearchUnits.State
  private[memory] def searchUnits(profile: IndexProfile): MemorySearchUnits = new MemorySearchUnits(this,profile,clock,searchState,afterSearchMutation,piecesView)
  private lazy val ingestSearchUnits=searchUnits(built.preferred)
  protected def afterHeadWrite(): Unit = ()
  protected def afterSearchMutation(namespace: String,operation: String): Unit = ()
  protected def afterPiecesPreparationUnit(): Unit = ()
  protected def piecesView(unit: RetrievalUnit): RetrievalUnit = unit
  protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = lane
  protected def piecesCountLimit: Int = RetrievalUnit.MaxManifestPieces
  protected def afterPiecesSwitchUnit(): Unit = ()
  protected def installPreparedPieces(work: => Unit): Unit = work
  protected def beforePiecesSwitchCompletion(): Unit = ()
  private[chronicle] def publicationSearchUnits: MemorySearchUnits = searchUnits(catalog.preferred)
  private def writeHead[A](work: RetrievalUnit => A): A = HeadDualWrite.boundary {
    ingestSearchUnits.writeJoined((_,_,_,heads) => work(heads))
  }
  private def withLock[A](work: => A): A = {
    lock.lock()
    try work finally lock.unlock()
  }
  protected[chronicle] final def locked[A](work: => A): A = withLock {
    accounts.refuseArchiveCallDuringWrite()
    work
  }
  private[memory] def committed[A](work: => A): A = locked {
    units.requireCommitted()
    work
  }
  private[chronicle] def waitingForLock(thread: Thread): Boolean = lock.hasQueuedThread(thread)
  protected def readingIndexed[A](indexed: Boolean)(work: => A): A = locked {
    val before=indexingEpoch
    val answer=work
    if(indexed) Check(indexingEpoch==before,"unavailable",AccessEpochs.indexingChanged)
    answer
  }
  private var started=false
  /** The profiles that this archive's process executes (above). */
  private var catalog: IndexProfileCatalog = built
  private var indexingPolicy=config.indexingPolicy
  /** The embedding space that the configuration of this archive's process states: its profile's, which
    * IndexProfileCatalog.current makes from the `embedding` block of a process's configuration, so that the space's
    * dimensions are that block's. A process judges the width of a vector by them, as PostgreSQL's adapters judge it
    * by `config.embedding.dimensions` of their own process: of the pieces that it publishes
    * (PostgresArchive.writePieces), and of a query and of the pieces that its semantic legs rank (SearchPolicy.vector
    * and SearchPolicy.dimensions, in PostgresSearch and PostgresArchiveIndex). So a start under a space of other
    * dimensions changes the width that this archive takes, and nothing of the first configuration decides it. */
  protected def space: EmbeddingSpaceDescriptor = catalog.preferred.embedding
  // The epochs (AccessEpochs): advanced by hand at every write that PostgreSQL's triggers advance them at (migrations
  // 009, 014, 020, 032), by one for each row those count.
  private var securityEpoch=0L
  private var indexingEpoch=0L
  private def epoch(value: => Long): Long = accounts.read { _ => requireStarted(); value }
  def security(): Long = epoch(securityEpoch)
  def indexing(): Long = epoch(indexingEpoch)
  private def requireStarted(): Unit = if(!started)
    throw StorageFailure(StorageFailureClass.Fault,None,new IllegalStateException("the in-memory archive has not started"))
  /** A change of the security epoch's list took effect, `rows` times. */
  protected def secured(rows: Int=1): Unit = securityEpoch+=rows
  /** An owner's indexing epoch changed (migration 032's trigger): both counters. */
  protected def switched(): Unit = { securityEpoch+=1; indexingEpoch+=1 }
  def readMessageContext(reader: String,id: UUID,view: ContentView,anchor: Span,beforeBytes: Int,afterBytes: Int,budget: ReadBudget): MessageContextResult = readingIndexed(view.generationId.nonEmpty) {
    MessageContextPolicy.validate(anchor,beforeBytes,afterBytes)
    val bounded=MessageContextPolicy.budget(budget)
    val (selected,messages)=chargedView(reader,id,Some(view),bounded)(selected => (selected,revisions((id,selected.revision)).messages))
    MemoryMessageContext.read(id,selected,messages,anchor,beforeBytes,afterBytes,bounded)
  }
  /** What a read of a session's content charges first: the session's current view, a derived value (JsonUtf8Size). */
  private def viewBytes(reader: String,id: UUID): Long = viewBytes(head(reader,id))
  private def viewBytes(current: Head): Long = {
    val generation=indexedView(current).flatMap(_._1.generationId)
    JsonUtf8Size(io.circe.Json.obj("revision"->io.circe.Json.fromInt(current.revision),"published"->generation.map(id => io.circe.Json.fromString(id.toString)).getOrElse(io.circe.Json.Null),"indexed"->indexedRevision(current).map(io.circe.Json.fromInt).getOrElse(io.circe.Json.Null)))
  }
  private val messageSearchCursors=new MessageSearchCursors
  def searchSessionMessages(reader: String,id: UUID,selector: ContentView,literal: String,cursor: Option[String],limit: Int,budget: ReadBudget): SessionMessageSearchResult = readingIndexed(selector.generationId.nonEmpty) {
    SessionMessageSearchPolicy.validate(literal,cursor,limit)
    val (view,messages)=chargedView(reader,id,Some(selector),budget)(view => (view,revisions((id,view.revision)).messages))
    val after=messageSearchCursors.decode(reader,id,view,literal,cursor)
    val selected=messages.iterator.zipWithIndex
      .filter { (message,position) => position>after && SessionMessageSearchPolicy.matches(message.text,literal) }
      .take(limit+1).map { (message,position) => MessageSearchHit(message.id,position) }.toList
    // Every selected locator, the lookahead included, is a row of the selection: charged by the read budget's measure.
    val bytes=selected.map(hit => ReadBudget.bytes(Wire.encode(MessageSearchHit.codecJson,hit))).sum
    SessionMessageSearchPolicy.locatorBytes(bytes); budget.admit(bytes)
    val hits=selected.take(limit)
    val next=if(selected.size>limit) hits.lastOption.map(hit => messageSearchCursors.encode(reader,id,view,literal,hit.position)) else None
    SessionMessageSearchResult(view,hits,next)
  }
  protected[chronicle] final case class Head(id: UUID,owner: String,var request: IngestRequest,var revision: Int,var indexed: Option[Int])
  /** A job as the queue keeps it. `until`: the end of its lease while Running, of its hold while Queued (None: no hold);
    * `error`: the code of its last recorded failure; `consecutive`: its failures in a row without progress; `range`: the
    * resume hint its next claim hands out (ClaimAttempt). */
  protected final case class Offered(first: Int,ready: Int,completed: Int,ticket: Option[PrefixLease],until: Option[Instant],security: Long)
  protected final case class Job(var claim: Claim,var state: JobState,var attempts: Int,var until: Option[Instant],var completed: Int,var total: Option[Int],var error: Option[String],var consecutive: Int,var range: Option[Int]=None,var nextStage: Option[IndexLane]=None,var offered: Option[Offered]=None)
  /** The hint a hold leaves (PostgresArchive's `transient_range`): the part the attempt stopped in; without one the
    * job's earlier hint, unless the attempt committed progress. */
  private def stopped(j: Job,attempt: MemoryAttempt): Option[Int] = attempt.stoppedRange.orElse(if(attempt.progressed) None else j.range)
  protected def now: Instant = clock.instant()
  /** A valid lease (ClaimRule.leased): Running before the lease's end. */
  private def leased(j: Job): Boolean = ClaimRule.leased(j.state,j.until,now)
  /** The attempt this archive handed out with a claim that is current. */
  private def attemptOf(c: Claim): MemoryAttempt = c.attempt match {
    case own: MemoryAttempt => own
    case _ => throw DomainError("internal","the claim's attempt was not handed out by this archive")
  }
  /** Ends a job superseded (Jobs.supersede): Failed under a new fence, and without the partial answers and the chain markers
    * of its windows, which no claim reads again. */
  private def supersede(j: Job): Unit = supersede(j,Jobs.supersededRevision)
  private def supersede(j: Job,reason: String): Unit = {
    val fence=try Math.incrementExact(j.claim.fence) catch {
      case overflow: ArithmeticException => throw StorageFailure(StorageFailureClass.Fault,None,overflow)
    }
    j.state=JobState.Failed; j.error=Some(reason); j.claim=j.claim.copy(fence=fence); j.until=None; failedStages.remove(j.claim.jobId)
    partials.filterInPlace((slot,_) => slot._1!=j.claim.jobId); activeChains.filterInPlace((slot,_) => slot._1!=j.claim.jobId); ()
  }
  private def headRevision(c: Claim): Int = sources.values.find(_.id==c.sessionId).map(_.revision).getOrElse(0)
  protected val sources = mutable.Map.empty[(String,String),Head]
  // The verifier's UUID seek is independent of the owner/source-key lookup used by writers.
  private var searchVerifyIds=scala.collection.immutable.TreeMap.empty[String,(String,String)]
  private val receipts = mutable.Map.empty[(String,String,UUID),(String,IngestReceipt)]
  private val collectorReports=mutable.Map.empty[String,Map[String,(CollectorProgressUpdate,Instant)]]
  private def reports(owner: String): List[(CollectorProgressUpdate,Instant)] =
    collectorReports.get(owner).toList.flatMap(_.toList.sortBy(_._1)(using TextOrder.codePoints).map(_._2))
  /** PostgreSQL's timestamptz cast rounds the fractional second in binary64 (SearchPolicy.microsecond). */
  private def receiptTime(at: Instant): Instant = {
    val micros=Math.rint(at.getNano.toDouble/SECONDS.toNanos(1)*SECONDS.toMicros(1)).toLong
    Instant.ofEpochSecond(at.getEpochSecond,MICROSECONDS.toNanos(micros))
  }
  val collectors: CollectorProgressStore = new CollectorProgressStore {
    def update(owner: String,report: CollectorProgressUpdate,receivedAt: Instant): CollectorProgressAck = committed {
      units.run(MemoryUnit.entries(collectorReports,List(owner))) {
        Check(enabled(owner),"unauthorized","owner disabled")
        val current=collectorReports.getOrElse(owner,Map.empty)
        val old=current.get(report.collectorId).map(_._1.sequence)
        Check(old.nonEmpty || current.size<CollectorProgress.maxCollectors,"invalid","collector identity limit")
        old match {
          case Some(sequence) if sequence>=report.sequence => CollectorProgressAck(sequence,false)
          case _ =>
            collectorReports(owner)=current.updated(report.collectorId,(report,receiptTime(receivedAt)))
            CollectorProgressAck(report.sequence,true)
        }
      }
    }
    def status(owner: String): List[(CollectorProgressUpdate,Instant)] = committed(reports(owner))
  }
  protected val targets=mutable.Map.empty[String,OwnerTarget]
  protected val jobs=mutable.LinkedHashMap.empty[UUID,Job]
  /** Since when each job waits and its class (JobClaims), and the owners' indexing choices with their epochs (none: the
    * configured default at epoch 0). A job's own indexing epoch is its claim's. */
  protected val waiting=mutable.Map.empty[UUID,(Option[Instant],Option[Boolean])]
  protected val indexingChoices=mutable.Map.empty[String,IndexingPreference]
  private[chronicle] def preference(owner: String): IndexingPreference = indexingChoices.getOrElse(owner,IndexingPreference.inherited)
  protected def eligibility(owner: String): (Boolean,Long) = {
    val current=preference(owner)
    (current.enabled(indexingPolicy),current.epoch)
  }
  private[memory] def searchIndexingEpoch: Long = { requireStarted(); indexingEpoch }
  private[memory] def searchManifestPolicy: ponygirls.retrieval.MemoryRetrieval.ManifestPolicy = {
    import ponygirls.retrieval.MemoryRetrieval.{ManifestPolicy,OwnerPolicy}
    requireStarted()
    ManifestPolicy(OwnerPolicy(indexingPolicy.defaultEnabled,0L),indexingChoices.iterator.map { (owner,preference) =>
      owner -> OwnerPolicy(preference.enabled(indexingPolicy),preference.epoch)
    }.toMap)
  }
  /** The account unit holds the archive lock and saves the choices and epochs together. */
  private def indexingPreferences: IndexingPreferences = new IndexingPreferences {
    def lock(owner: String): Unit = if(!UTF_8.newEncoder().canEncode(owner)) throw AccountFailure("invalid")
    def get(owner: String): IndexingPreference = { lock(owner); preference(owner) }
    def setChoice(owner: String,choice: IndexingChoice): IndexingPreference = change(owner,_.copy(choice=choice))
    def setOverride(owner: String,choice: IndexingChoice): IndexingPreference = change(owner,_.copy(overrideChoice=choice))
    private def change(owner: String,select: IndexingPreference => IndexingPreference): IndexingPreference = {
      val before=get(owner); val requested=select(before)
      if(requested==before) before else {
        val changed=before.enabled(indexingPolicy)!=requested.enabled(indexingPolicy)
        val next=if(changed) requested.copy(epoch=Math.incrementExact(before.epoch)) else requested
        indexingChoices(owner)=next
        if(changed) switched()
        next
      }
    }
  }
  /** Whether the owner's indexing admits the claim: on, in the claim's indexing epoch. */
  private def admitted(c: Claim): Boolean = eligibility(c.owner)==(true,c.indexingEpoch)
  /** The instant at which an operation judges the ends of leases and holds: after the clock's reading, as every statement
    * of PostgreSQL reads a clock that has run on since the ends it judges were written (so a lease of no seconds has
    * ended for the next claim, while the clock stands). */
  private def reading: Instant = now.plusNanos(1)
  /** The queue as the claim's rule and Activity read it. */
  def queueSnapshot: QueueSnapshot = locked(queueAt(reading))
  private def queueAt(at: Instant): QueueSnapshot = {
    val heads=sources.values.map(h => h.id -> h).toMap
    val rows=jobs.values.toList.map { j =>
      val h=heads(j.claim.sessionId); val (since,bulk)=waiting(j.claim.jobId)
      QueueSnapshot.Row(ClaimRule.Job(j.claim.jobId,h.id,j.claim.revision,j.claim.profile,j.state,j.attempts,j.until,j.claim.indexingEpoch,j.total,since,bulk),h.owner,h.revision,removed(h.id))
    }
    // This archive's own order of owners is Scala's order of strings: its claims ask them in it (MemoryClaims, over this
    // snapshot's pairs), and its Activity counts the ranks of today's order in it (MemoryActivity, over the same pairs).
    QueueSnapshot(at,rows,users.keys.toList.map { id => val (allowed,epoch)=eligibility(id); val selected=storedTarget(id); id -> QueueSnapshot.Owner(id,enabled(id),selected.profile,selected.epoch,allowed,epoch) }.toMap,Ordering.String)
  }
  /** What the claim's rule changes of the queue (MemoryClaims). */
  private val queue=new MemoryQueue {
    def snapshot: QueueSnapshot = queueSnapshot
    def excluded(scope: ClaimScope): Set[UUID] = scope match {
      case ClaimScope.ForStage(stage) => jobs.iterator.collect { case (id,job) if job.nextStage.exists(_!=stage) => id }.toSet
      case _ => Set.empty
    }
    def supersede(ids: List[UUID]): Unit = queueUnit(ids.foreach(id => MemoryArchive.this.supersede(jobs(id))))
    def exhaust(job: UUID): Unit = { val j=jobs(job); j.state=JobState.Failed; j.error=Some("lease-exhausted"); j.until=None; j.claim=j.claim.copy(fence=j.claim.fence+1); failedStages.remove(job); () }
    // The job's last failure and its count stay.
    def take(job: UUID,pair: ClaimRule.Pair,scope: ClaimScope,charge: Int,leaseSeconds: Int,facts: Option[ClaimFacts]): Claim = {
      val j=jobs(job)
      if(scope!=ClaimScope.ForStage(IndexLane.Annotation) || j.claim.indexingEpoch!=pair.indexingEpoch || j.claim.targetEpoch!=pair.targetEpoch) j.offered=None
      j.state=JobState.Running; j.attempts+=charge; j.claim=j.claim.copy(fence=j.claim.fence+1,targetEpoch=pair.targetEpoch,attempt=new MemoryAttempt(j.range),indexingEpoch=pair.indexingEpoch,facts=facts)
      j.until=Some(now.plusSeconds(leaseSeconds)); j.completed=0; j.total=None; j.claim
    }
  }
  protected val acceptedWork=mutable.Map.empty[(UUID,UUID,IndexingStage,Int,Int),(String,io.circe.Json)]
  private val annotationEpochs=mutable.Map.empty[UUID,Long]
  protected final case class Attempt(inputHash: String,fence: Long,reason: Option[String],keptHash: Option[String]=None,chain: Option[UUID]=None,accepted: Option[Int]=None)
  protected val annotationAttempts=mutable.Map.empty[(UUID,UUID,Long,Int,Int),Attempt]
  protected val failedStages=mutable.Map.empty[UUID,IndexingStage]
  protected val partials=mutable.Map.empty[(UUID,UUID,Long,Int),(Int,AnnotationPartial)]
  protected val activeChains=mutable.Map.empty[(UUID,UUID,Long,Int),Option[UUID]]
  def retryJob(jobId: UUID): Unit = locked(retry(jobId))
  private def retry(jobId: UUID): Unit = undoQueue {
    val job=jobs(jobId)
    // Jobs.retry: for an enabled owner whose indexing is on.
    Check(enabled(job.claim.owner),"unauthorized","owner disabled"); Check(eligibility(job.claim.owner)._1,"forbidden","indexing is disabled for this account")
    if(job.state==JobState.Complete) { job.claim=job.claim.copy(runId=UUID.randomUUID()); failedStages.remove(jobId); job.error=None }
    job.state=JobState.Queued; job.nextStage=None; job.offered=None; job.attempts=0; job.claim=job.claim.copy(fence=job.claim.fence+1); job.until=None; job.consecutive=0; job.range=None; job.completed=0; job.total=None
    annotationEpochs(jobId)=annotationEpochs.getOrElse(jobId,0L)+1; waiting(jobId)=(Some(now),Some(false))
    partials.filterInPlace((slot,_) => slot._1!=jobId)
  }
  /** The owner's retry of one job in a unit of the owner's mutations (OwnerUnit.retryJob): what PostgreSQL refuses
    * there, in its order (the owner's target executable by this deployment, then Jobs.retry), then `retry`. */
  private def retryOwned(owner: String,jobId: UUID): Unit = {
    Check(enabled(owner),"unauthorized","owner disabled")
    val selected=target(owner); catalog.resolve(selected.profile)
    Check(eligibility(owner)._1,"forbidden","indexing is disabled for this account")
    val job=jobs.get(jobId).filter(j => j.claim.owner==owner && !removed(j.claim.sessionId)).getOrElse(throw DomainError("not-found","job not found"))
    Check(job.claim.revision==headRevision(job.claim),"conflict","job superseded by a newer archive revision")
    Check(job.claim.profile==selected.profile,"conflict","job superseded by the target model profile")
    retry(jobId)
  }
  /** The selection of an owner's bulk retry (RetryFailedJobs): the owner's target, the counts of the jobs of the
    * owner's sources that are not purged by revision, profile and state, the failed jobs of a current revision at the
    * target, and the hash that binds an apply to them: of the owner, the target, the owner's indexing epoch and each
    * of those jobs with its fence, in the order of the jobs' ids. The hash is this archive's own: a caller compares
    * it and reads nothing of it. */
  protected final case class RetrySelection(profile: String,hash: String,counts: RetryFailedCounts,failed: List[Job])
  protected def retrySelection(owner: String): RetrySelection = {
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
  protected def requeue(failed: List[Job],applied: Instant): Unit = failed.foreach { j =>
    j.state=JobState.Queued; j.nextStage=None; j.offered=None; j.attempts=0; j.until=None; j.consecutive=0; j.range=None; j.claim=j.claim.copy(fence=j.claim.fence+1); j.completed=0; j.total=None
    annotationEpochs(j.claim.jobId)=annotationEpochs.getOrElse(j.claim.jobId,0L)+1; waiting(j.claim.jobId)=(Some(applied),Some(true))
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
  def authorizeModelDispatch(claim: Claim): Unit = locked(authorized(claim,false))
  def reserveAnnotation(claim: Claim,key: CheckpointKey): AnnotationReservation = locked(writing(MemoryWrite.ReserveAnnotation)(annotation(reserve(claim,key,false,false))))
  def reserveAnnotation(claim: Claim,key: CheckpointKey,prefix: Boolean): AnnotationReservation = locked(writing(MemoryWrite.ReserveAnnotation)(annotation(reserve(claim,key,true,prefix))))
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
  def rejectAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,reason: String,prefix: Boolean): Int = locked(writing(MemoryWrite.RejectAnnotation)(annotation {
    authorized(claim,prefix); AnnotationAttempts.validate(key); AnnotationAttempts.validateReason(reason)
    record(claim,key,attempt,stored => Option.when(stored.reason.forall(_==reason))(stored.copy(reason=Some(reason))))
  }))
  def loadPartial(claim: Claim,key: CheckpointKey): PartialLoad = locked {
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
  def discardPartial(claim: Claim,key: CheckpointKey): Unit = annotation {
    authorized(claim,true)
    val slot=(claim.jobId,claim.runId,annotationEpochs.getOrElse(claim.jobId,0L),key.window)
    partials-=slot; activeChains.updateWith(slot)(_.map(_ => None)); ()
  }
  def continueAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,partial: AnnotationPartial): Int = annotation {
    authorized(claim,true); AnnotationAttempts.validate(key)
    val slot=(claim.jobId,claim.runId,annotationEpochs.getOrElse(claim.jobId,0L),key.window)
    Check(partials.get(slot).forall((_,stored) => stored.covered<partial.covered && stored.continuations==partial.continuations-1) && (partials.contains(slot) || partial.continuations==1),"internal","annotation partial does not extend its chain")
    val kept=Attempt(key.inputHash,claim.fence,Some(AnnotationAttempts.continuedReason),Some(partial.keptHash),Some(partial.chain))
    val rejected=record(claim,key,attempt,stored => Option.when(stored.reason.isEmpty || stored==kept)(kept))
    partials(slot)=(attempt,partial); activeChains(slot)=Some(partial.chain)
    attemptOf(claim).advance()
    rejected
  }
  def acceptAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: io.circe.Json): Unit = annotation {
    authorized(claim,continuations>0)
    Check(continuations>=0 && continuations<=AnnotationAttempts.continuationLimit,"internal","invalid annotation acceptance")
    accepted(claim,key,value)
    record(claim,key,attempt,stored => Option.when(stored.reason.isEmpty && stored.accepted.forall(_==continuations))(stored.copy(accepted=Some(continuations))))
    attemptOf(claim).advance()
  }
  def checkpoint(claim: Claim,key: CheckpointKey): Option[io.circe.Json] = locked {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    readAccepted(claim,key)
  }
  private def readAccepted(claim: Claim,key: CheckpointKey): Option[io.circe.Json] = {
    acceptedWork.get((claim.jobId,claim.runId,key.stage,key.window,key.part)).map { (input,value) =>
      if(input!=key.inputHash) throw new CheckpointInputMismatch
      value
    }.orElse(publications.referenced(claim,key))
  }
  /** The run's accepted work, else another run's for the key's content, recorded as the run's reference
    * (MemoryPublications.reuse). */
  def windowWork(claim: Claim,key: CheckpointKey): Option[WindowWork] = locked(checkpoint(claim,key).map(WindowWork.Accepted(_)).orElse(publications.reuse(claim,key).map(WindowWork.Reused(_))))
  /** The run's accepted work, else what MemoryPublications.decision finds for the window. */
  def windowDecision(claim: Claim,key: CheckpointKey,published: Boolean): WindowDecision = locked {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    Check(key.stage==IndexingStage.Annotation && key.part==0,"internal","a window's decision is read by a decision's key")
    checkpoint(claim,key).fold(publications.decision(claim,key,published))(WindowDecision.Accepted(_))
  }
  def publishedContent(claim: Claim): Option[PublishedContent] = locked {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    publications.content(claim)
  }
  def discardCheckpoints(claim: Claim,stage: IndexingStage,window: Int): Int = atomic {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    val slots=acceptedWork.keys.filter(slot => slot._1==claim.jobId && slot._2==claim.runId && slot._3==stage && slot._4==window).toList
    acceptedWork--=slots
    slots.size+publications.discarded(claim,stage,window)
  }
  /** An accepted part is progress of the attempt, as PostgresArchive counts it. */
  def checkpoint(claim: Claim,key: CheckpointKey,value: io.circe.Json): Unit = annotation { accepted(claim,key,value); attemptOf(claim).advance() }
  private def accepted(claim: Claim,key: CheckpointKey,value: io.circe.Json): Unit = {
    Check(valid(claim),"stale-claim","indexing claim is no longer current")
    writeAccepted(claim,key,value)
  }
  private def writeAccepted(claim: Claim,key: CheckpointKey,value: io.circe.Json): Unit = {
    publications.accepting(claim,key)
    val slot=(claim.jobId,claim.runId,key.stage,key.window,key.part)
    acceptedWork.get(slot).foreach { (input,stored) => Check(input==key.inputHash && IndexCheckpoints.hash(stored)==IndexCheckpoints.hash(value),"internal","immutable checkpoint output mismatch") }
    acceptedWork(slot)=(key.inputHash,value)
    if(key.stage==IndexingStage.Annotation) { partials.filterInPlace((slot,_) => !(slot._1==claim.jobId && slot._4==key.window)); activeChains.filterInPlace((slot,_) => !(slot._1==claim.jobId && slot._4==key.window)) }
  }
  def offerPrefix(claim: Claim,first: Int,ready: Int): Unit = queueUnit {
    Check(first>=0 && ready>first,"invalid","invalid prefix range")
    Check(valid(claim) && headRevision(claim)==claim.revision,"stale-claim","prefix offer is no longer current")
    val job=jobs(claim.jobId)
    job.nextStage=Some(IndexLane.Annotation)
    job.offered=Some(job.offered.filter(_.first==first) match {
      case Some(old) => old.copy(ready=old.ready.max(ready))
      case None => Offered(first,ready,first,None,None,securityEpoch)
    })
  }
  private def pending(job: Job,at: Instant): Option[Offered] = {
    val c=job.claim
    job.offered.filter(p => p.completed<p.ready && job.nextStage.contains(IndexLane.Annotation) &&
      (job.state==JobState.Running || job.state==JobState.Queued && (job.until.forall(!_.isAfter(at)) ||
        failedStages.get(c.jobId).contains(IndexingStage.Annotation) && !job.error.contains(Jobs.transientCode))) &&
      targeted(c) && admitted(c) && !removed(c.sessionId) && headRevision(c)==c.revision)
  }
  def claimPrefix(profiles: Set[String],leaseSeconds: Int): Option[PrefixLease] = queueUnit {
    claimable(profiles,leaseSeconds)
    val at=now
    jobs.valuesIterator.filter(job => profiles(job.claim.profile)).flatMap { job =>
      pending(job,at).filter(p => p.until.forall(!_.isAfter(at)) || p.ticket.nonEmpty && p.security!=securityEpoch).map(job -> _)
    }.minByOption(_._1.claim.jobId)(using ClaimRule.sourceOrder).map { (job,p) =>
      val ticket=PrefixLease(job.claim.copy(fence= -1L,attempt=ClaimAttempt.unclaimed(),facts=None),UUID.randomUUID(),p.first,p.ready)
      job.offered=Some(p.copy(ticket=Some(ticket),until=Some(at.plusSeconds(leaseSeconds.toLong)),security=securityEpoch))
      ticket
    }
  }
  private def prefixOwner(ticket: PrefixLease): Option[(Job,Offered)] = {
    val at=now
    for {
      job <- jobs.get(ticket.claim.jobId)
      p <- pending(job,at) if p.security==securityEpoch && p.until.exists(_.isAfter(at)) && p.ticket.contains(ticket)
      if ticket.claim.revisionBinding.matches(ticket.claim) && ticket.claim.runId==job.claim.runId
    } yield job -> p
  }
  def authorizePrefix(ticket: PrefixLease): Unit = locked(Check(prefixOwner(ticket).nonEmpty,"stale-claim","prefix lease is no longer current"))
  def prefixCheckpoint(ticket: PrefixLease,key: CheckpointKey): Option[io.circe.Json] = locked {
    authorizePrefix(ticket); ticket.requireRead(key); readAccepted(ticket.claim,key)
  }
  def savePrefix(ticket: PrefixLease,key: CheckpointKey,value: io.circe.Json): Unit = annotation {
    authorizePrefix(ticket); ticket.requireWrite(key); writeAccepted(ticket.claim,key,value)
  }
  def renewPrefix(ticket: PrefixLease,leaseSeconds: Int): Boolean = queueUnit {
    Check(leaseSeconds>0,"invalid","invalid prefix lease")
    prefixOwner(ticket).exists { (job,p) =>
      job.offered=Some(p.copy(until=Some(now.plusSeconds(leaseSeconds.toLong))))
      true
    }
  }
  def finishPrefix(ticket: PrefixLease,completed: Boolean,delaySeconds: Int): Boolean = queueUnit {
    Check(delaySeconds>=0,"invalid","invalid prefix delay")
    prefixOwner(ticket).exists { (job,p) =>
      job.offered=Some(p.copy(completed=if(completed) ticket.ready else p.completed,ticket=None,until=Option.when(delaySeconds>0)(now.plusSeconds(delaySeconds.toLong))))
      true
    }
  }
  /** Waiting for the lock can refuse admission. Once admitted, check at the commit boundary inside
    * the undo unit: even a late write that finished under the lock has not taken effect. */
  private def within[A](operation: MemoryWrite,deadline: Deadline)(work: => A): A = {
    def expired(kind: StorageFailureClass): Nothing =
      throw StorageFailure(kind,None,new java.util.concurrent.TimeoutException(s"in-memory storage deadline: $operation"))
    def stillWithin(): Unit = if(deadline.isOverdue()) expired(StorageFailureClass.DeadlineExceeded)
    val remaining=deadline.timeLeft.toNanos
    if(remaining<=0 || !lock.tryLock(remaining,NANOSECONDS)) expired(StorageFailureClass.Unavailable)
    try {
      accounts.refuseArchiveCallDuringWrite()
      if(deadline.isOverdue()) expired(StorageFailureClass.Unavailable)
      writing(operation)(queueUnit {
        stillWithin()
        val answer=work
        stillWithin()
        answer
      })
    } finally lock.unlock()
  }
  /** The record of `c`'s attempt that an earlier try left, read again: the job stands under the claim's fence and run
    * as `left` says. */
  private def recorded[A](c: Claim)(left: PartialFunction[Job,A]): Option[A] = jobs.get(c.jobId).filter(_.claim==c).collect(left)
  def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: scala.concurrent.duration.Deadline): TransientOutcome = within(MemoryWrite.HoldTransient,deadline) {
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
  }
  def holdProvider(c: Claim,failure: ProviderFailure,deadline: scala.concurrent.duration.Deadline): ProviderOutcome = within(MemoryWrite.HoldProvider,deadline) {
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
  }
  protected val published = mutable.Map.empty[UUID,(ContentView,IngestRequest,String)]
  protected final case class Publication(sessionId: UUID,view: ContentView,format: Option[PassageFormat],chunks: List[IndexedChunk],problems: Option[MemoryPublication])
  protected val revisions=mutable.Map.empty[(UUID,Int),IngestRequest]
  private val rawRevisions=mutable.Map.empty[(UUID,Int),List[MemoryFilePlacement.File]]
  private val revisionIdentities=mutable.Map.empty[(UUID,Int),UUID]
  protected val generations=mutable.Map.empty[UUID,Publication]
  protected val retired=mutable.Set.empty[UUID]
  private final case class Member(sessionId: UUID,revision: Int,jobId: UUID,runId: UUID)
  private final case class Rebuild(hash: String,result: OwnerReindexOutcome,epoch: Long,members: Vector[Member],completed: mutable.Set[UUID],retirement: mutable.Set[UUID])
  private val rebuilds=mutable.LinkedHashMap.empty[(String,UUID),Rebuild]
  protected val removed=mutable.Set.empty[UUID]
  /** The users the store knows (`ch_users`, the projection of the directory): what the last start declared, what
    * earlier starts left, disabled, and the imperative accounts that have been active. */
  protected val users=mutable.LinkedHashMap.empty[String,MemoryAccountUnits.User]
  protected def additionalSharing(owner: String,reader: String): Boolean = false
  protected def keepAdditionalSharing(): () => Unit = () => ()
  /** What the archive keeps of its owners' mutations: the receipts, the groups with their members, the invitations
    * (MemoryOwnerRows). A membership added or removed advances the security epoch. */
  protected[chronicle] val owned=new MemoryOwnerRows(clock,() => secured())
  /** The archive's units over its state and under its lock: the account units, with the rows of the shared account
    * library (the sessions, the tokens, the fingerprints and the imperative accounts), and over the same units the
    * owner's mutations (MemoryAccountUnits). */
  val accounts: MemoryAccountUnits = new MemoryAccountUnits(new MemoryAccountUnits.Archive {
    def locked[A](work: => A): A = withLock(work)
    def users: mutable.LinkedHashMap[String,MemoryAccountUnits.User] = MemoryArchive.this.users
    def secured(): Unit = MemoryArchive.this.secured()
    def indexingPreferences: IndexingPreferences = MemoryArchive.this.indexingPreferences
    def targeted(owner: String): Unit = { target(owner); () }
    def atomic[A](work: => A): A = undoArchive(work)
    private[memory] def writeOwner[A](work: PiecesPurge.Pending => A): A = ingestSearchUnits.writeOwner(work)
    def owned: MemoryOwnerRows = MemoryArchive.this.owned
    def retryJob(owner: String,job: UUID): Unit = retryOwned(owner,job)
    def retryFailedPlan(owner: String): RetryFailedPlan = retryPlan(owner)
    def retryFailed(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): RetryFailedResult = retryFailedOwned(owner,request,targetProfile,selectionHash,confirm)
    def massRetryPlan(owner: String): MassRetryPlan = massPlan(owner)
    def massRetry(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): MassRetryResult = massRetryOwned(owner,request,targetProfile,selectionHash,confirm)
    def reindexPlan(owner: String): OwnerReindexPreview = preview(owner)
    def reindex(owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome = applyReindex(owner,request,targetProfile,selectionHash,confirm)
    def reindexStatus(owner: String,request: UUID): ReindexStatusResult = status(owner,request)
    def profileSwitchPlan(owner: String): OwnerProfileSwitch.Preview = switchPlan(owner)
    def profileSwitch(owner: String,request: OwnerProfileSwitch.Apply): Unit = switchProfile(owner,request)
    def purge(owner: String,source: UUID): Boolean = purgeOwned(owner,source)
  },clock)
  private def keepAnnotation(): () => Unit = {
    import MemoryUnit.*
    together(map(acceptedWork),map(annotationEpochs),map(annotationAttempts),map(partials),map(activeChains))
  }
  private def annotation[A](work: => A): A = locked {
    units.run(MemoryUnit.together(keepAnnotation(),publications.keepCheckpointHashes()))(work)
  }
  private def keepJobs(): () => Unit = {
    val queue=jobs.iterator.map((id,job) => id -> job.copy()).toList
    () => { jobs.clear(); jobs++=queue; () }
  }
  private def queueUnit[A](work: => A): A = locked(undoQueue(work))
  private def undoQueue[A](work: => A): A = {
    import MemoryUnit.*
    units.run(together(keepJobs(),map(waiting),map(targets),map(failedStages),map(annotationEpochs),map(partials),map(activeChains)))(work)
  }
  // Immutable payloads and rows are shared by the snapshot; independently mutable rows and work markers are saved by value.
  private def keepArchive(): () => Unit = {
    import MemoryUnit.*
    val (security,indexing,profiles,registered,ready)=(securityEpoch,indexingEpoch,catalog,registry,started)
    val policy=indexingPolicy
    val verifyIds=searchVerifyIds
    val pruneNotices=piecesPruneNotices
    val headers=sources.iterator.map((key,head) => key -> head.copy()).toList
    val cohorts=rebuilds.iterator.map((key,row) => key -> row.copy(completed=mutable.Set.from(row.completed),retirement=mutable.Set.from(row.retirement))).toList
    val attempts=jobs.valuesIterator.collect { case j if j.claim.attempt.isInstanceOf[MemoryAttempt] => attemptOf(j.claim).kept() }.toList
    together(
      () => { securityEpoch=security; indexingEpoch=indexing; catalog=profiles; registry=registered; started=ready; indexingPolicy=policy },
      () => { sources.clear(); sources++=headers; rebuilds.clear(); rebuilds++=cohorts; attempts.foreach(_()) },
      () => searchVerifyIds=verifyIds,
      () => piecesPruneNotices=pruneNotices,
      keepJobs(),map(users),map(targets),map(indexingChoices),owned.kept(),keepAdditionalSharing(),
      map(receipts),map(collectorReports),map(revisions),map(revisionIdentities),map(rawRevisions),map(waiting),map(failedStages),keepAnnotation(),
      map(published),map(generations),contents(retired),contents(retirementQueue),contents(removed),map(purgedContent),
      map(continuations),contents(spaceChanges),publications.kept(),memoryUploads.kept(),externalFiles.fold(() => ())(_.kept()))
  }
  private def atomic[A](work: => A): A = locked(undoArchive(work))
  private[memory] def undoArchive[A](work: => A): A = units.run(keepArchive())(work)
  protected def enabled(owner: String): Boolean = users.get(owner).exists(_.enabled)
  // A membership added or removed, and a user row that changes, advance the security epoch; one that is as it was does not.
  /** What a purge leaves for the maintenance: the stored content of the purged sources' revisions, by source, as the
    * number of epochs that held it (`ch_epochs` and their rows; none for a revision outside the epoch layout). */
  protected val purgedContent=mutable.Map.empty[UUID,Int]
  /** The owner's purge (Auth, Operation.Purge), one unit: the source tombstoned and unpublished; its generations, the
    * staged ones too, its jobs and its revisions deleted, with all that hangs on them (accepted work and references,
    * the annotation ledger, partial answers, retirements). The revisions' stored content stays for `deletePurged`. The
    * tombstone and each deleted revision and generation advance the security epoch. */
  def purge(id: UUID): Unit = AccountAdmission.boundary {
    committed {
      undoArchive {
        ingestSearchUnits.writeOwner { pending =>
          purgeSource(id)
          pending.purge(id)
        }
      }
    }
  }
  private def purgeSource(id: UUID): Unit = {
    val ((owner,key),source)=sources.find(_._2.id==id).getOrElse(throw new NoSuchElementException("no such source"))
    // First the source's live upload, as the owner's purge does (Auth, Operation.Purge): it ends Aborted, `purged`.
    memoryUploads.purged(owner,key)
    externalFiles.foreach(_.purge(id))
    if(!removed(id)) piecesPruneNotices+=PiecesSweep.PruneKey(id,None)
    if(removed.add(id)) secured()
    published.remove(id); source.indexed=None
    source.request=source.request.copy(messages=Nil,files=Nil)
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
    deleted.foreach { key => revisions.remove(key); revisionIdentities.remove(key); rawRevisions.remove(key) }
    secured(deleted.size)
  }
  private def eraseRaw(files: MemoryFilePlacement.External,purge: Boolean): Unit = {
    def rawUnit[A](work: => A): A = committed(units.run(files.kept())(work))
    val groups=committed(files.cleanupGroups(purge))
    val busy=mutable.Set.empty[Shard]
    groups.foreach { group =>
      var batch=committed(files.batch(purge,group))
      while(batch.nonEmpty) {
        // Each group uses one shard. Leave a busy shard for the next step, not the next batch.
        val drained=batch.forall { (id,generation) =>
          val shard=id.shard
          if(busy(shard)) false
          else {
            val acquired=files.reclaim(shard) {
              rawUnit(files.claimForErase((),id,Some(generation))) match {
                case EraseClaim.Skip => ()
                case ticket: EraseClaim.Ticket =>
                  files.erase(id)
                  rawUnit { files.ackErased((),ticket); afterRawEraseAck() }
              }
            }
            if(!acquired) busy+=shard
            acquired
          }
        }
        // A drained batch's objects were acknowledged here or were already removed by a concurrent pass.
        batch=if(drained) committed(files.batch(purge,group)) else Vector.empty
      }
      rawUnit(files.finishCleanup(purge,group))
    }
  }
  /** The purge of a unit of the owner's mutations (OwnerUnit.purge): whether the source is the owner's, purged or
    * not; if it is, `purge`. */
  private def purgeOwned(owner: String,id: UUID): Boolean = sources.exists((key,head) => key._1==owner && head.id==id) && { purgeSource(id); true }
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
  protected def storedForm(space: String): StoredVector = vectorForm match {
    case MemoryVectorForm.Piece => StoredVector.Piece
    case MemoryVectorForm.Text => StoredVector.Text(space,ponygirls.retrieval.EmbeddingSpace.verified(space,registry._1(space)).dimensions)
  }
  protected def searchStored: StoredVector = storedForm(space.id)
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
  def knownProfiles: Set[String] = locked(catalog.knownProfiles)
  protected def target(owner: String): OwnerTarget = targets.getOrElseUpdate(owner,OwnerTarget(catalog.preferred.profile,0))
  users.keys.foreach(target)
  /** The registered embedding spaces and profiles (`ch_embedding_spaces`, `ch_index_profiles`): immutable once written.
    * Read by a registration, and by the question whether a second embedding space of a profile's annotation identity
    * is registered (MemoryPublications.Archive.secondSpace). No declaration that a suite can build describes a
    * registered profile otherwise (a profile's name is the hash of its description): the refusal below has no case. */
  protected type Registry=(Map[String,io.circe.Json],Map[String,(String,IndexPolicy,io.circe.Json)])
  /** IndexProfiles.register over a registry: the profile written when absent; one that is there must be the same. */
  protected def registered(known: Registry,profile: IndexProfile): Registry = {
    val (spaces,profiles)=known
    Check(spaces.getOrElse(profile.embedding.id,profile.embedding.json)==profile.embedding.json,"config","immutable embedding space descriptor mismatch")
    val described=(profile.embedding.id,profile.policy,profile.descriptor)
    Check(profiles.getOrElse(profile.profile,described)==described,"config","immutable index profile descriptor mismatch")
    (spaces.updated(profile.embedding.id,profile.embedding.json),profiles.updated(profile.profile,described))
  }
  protected var registry: Registry = catalog.profiles.foldLeft((Map.empty,Map.empty): Registry)(registered)
  /** The runs that a job's run continues (`ch_run_continuations`): written by a start's retargeting alone, never
    * changed, and gone with their job at a purge. */
  protected val continuations=mutable.Map.empty[(UUID,UUID),(UUID,UUID)]
  /** The records of the retargetings (`ch_embedding_space_changes`), in their order. */
  protected val spaceChanges=mutable.ListBuffer.empty[EmbeddingSpaceChange.Record]
  private def key(r: IngestRequest) = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson,r.source)))
  def ingest(owner: String,r: IngestRequest): IngestReceipt = ingest(owner,r,r)
  /** `r` stored as the source's next revision, once `judged` passes the rules of an ingest. */
  protected def ingest(owner: String,r: IngestRequest,judged: IngestRequest): IngestReceipt = externalFiles match {
    case None => writeHead { heads =>
      SnapshotValidation.validate(judged,config)
      Check(enabled(owner),"unauthorized","owner disabled")
      val k=key(r); val digest=Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson,r)))
      admitIngest(owner,r,k,digest) match {
        case Left(receipt) => receipt
        case Right(existing) =>
          val h=existing.getOrElse { val head=Head(UUID.randomUUID(),owner,r,0,None); sources((owner,k))=head; head }
          memoryUploads.ingesting(owner,k)
          val receipt=switchHead(heads,owner,k,h,SnapshotProjection(r),r.requestId,digest,None)(publications.ingested(h.id,h.revision,revisions.get((h.id,h.revision-1)),h.request))
          afterHeadWrite()
          receipt
      }
    }
    case Some(files) =>
      SnapshotValidation.validate(judged,config)
      val k=key(r); val digest=Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson,r)))
      val admitted=committed(admitIngest(owner,r,k,digest).map { existing =>
        val id=existing.fold(UUID.randomUUID())(_.id)
        files.fresh(OwnerIdentity(id,OwnerScope.Writer,UUID.randomUUID()))
      })
      admitted.fold(identity,token => files.staging(token) { writeHead { heads =>
        admitIngest(owner,r,k,digest) match {
          case Left(receipt) => receipt
          case Right(existing) =>
            val id=token.owner.source
            Check(existing.forall(_.id==id),"conflict","source changed")
            val projected=SnapshotProjection(r)
            val previous=existing.flatMap(h => rawRevisions.get((id,h.revision)).flatMap(_.headOption)).collect { case file: MemoryFilePlacement.Remote => file }
            val eligible=r.files.size==1 && (r.files.head.content.isEmpty || r.files.head.content.endsWith("\n"))
            val epoch=Option.when(eligible)(publications.continuing(id,r.expectedRevision,existing.map(_.request),projected)).flatten
            val (stored,continues)=files.ingest(token,projected,previous,epoch.nonEmpty)
            val envelope=projected.copy(files=Nil)
            val h=existing.getOrElse { val head=Head(id,owner,envelope,0,None); sources((owner,k))=head; head }
            memoryUploads.ingesting(owner,k)
            val receipt=switchHead(heads,owner,k,h,envelope,r.requestId,digest,Some(stored)) {
              publications.storedLayout(id,h.revision,Option.when(eligible)(if(continues) epoch.get else UUID.randomUUID()),envelope.messages.size)
            }
            afterHeadWrite()
            receipt
        }
      } })
  }
  private def admitIngest(owner: String,r: IngestRequest,k: String,digest: String): Either[IngestReceipt,Option[Head]] = {
    Check(enabled(owner),"unauthorized","owner disabled")
    receipts.get((owner,k,r.requestId)) match {
      case Some((d,out)) => Check(d==digest,"conflict","request changed"); Left(out)
      case None =>
        // Refused while an upload attempt of the source is live (PostgresUploads.admitIngest).
        memoryUploads.refuseIngest(owner,k)
        admitTarget(owner)
        val existing=sources.get((owner,k))
        Check(!existing.exists(h => removed(h.id)),"gone","source purged")
        Check(existing.fold(0)(_.revision)==r.expectedRevision,"conflict","revision mismatch")
        Right(existing)
    }
  }
  /** The admission of an owner's target that an ingest and an upload make alike (Database.ingestTarget): its profile
    * must be one this archive's catalog executes. */
  private def admitTarget(owner: String): Unit = { catalog.resolve(target(owner).profile); () }
  /** The head switch, an ingest's and an upload's commit alike (PostgresArchive.ingest from its switch on): `request`
    * becomes the source's next revision, `layout` records where that revision is stored (its epoch), the jobs switch,
    * and the receipt is stored under the request id with `digest`. */
  private def switchHead(heads: RetrievalUnit,owner: String,k: String,h: Head,request: IngestRequest,requestId: UUID,digest: String,files: Option[List[MemoryFilePlacement.Remote]])(layout: => Unit): IngestReceipt = {
    val selected=target(owner)
    if(h.revision==0) searchVerifyIds=searchVerifyIds.updated(h.id.toString,(owner,k))
    h.request=request; h.revision+=1
    revisions((h.id,h.revision))=h.request; revisionIdentities((h.id,h.revision))=UUID.randomUUID()
    rawRevisions((h.id,h.revision))=files.getOrElse(h.request.files.zipWithIndex.map((file,index) => MemoryFilePlacement.InStore.file(h.id,index,file)))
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
    val out=IngestReceipt(requestId,h.id,h.revision,claim.jobId); receipts((owner,k,requestId))=(digest,out)
    HeadDualWrite.install(heads,owner,h.id,h.revision,request,ArchiveProjection.latest(request.metadata,request.messages.iterator))
    out
  }
  // Part uploads (UploadStore): MemoryUploads over this archive's state, each operation one unit under its monitor.
  protected def makeUploads(archive: MemoryUploads.Archive): MemoryUploads = new MemoryUploads(archive)
  protected lazy val memoryUploads=makeUploads(new MemoryUploads.Archive {
    def writeHead[A](work: RetrievalUnit => A): A = MemoryArchive.this.writeHead(work)
    def afterHeadWrite(): Unit = MemoryArchive.this.afterHeadWrite()
    def external: Option[MemoryFilePlacement.External] = externalFiles
    def locked[A](work: => A): A = MemoryArchive.this.locked(work)
    def committed[A](work: => A): A = MemoryArchive.this.committed(work)
    def now: Instant = MemoryArchive.this.now
    def reading: Instant = MemoryArchive.this.reading
    def enabled(owner: String): Unit = Check(MemoryArchive.this.enabled(owner),"unauthorized","owner disabled")
    def admit(owner: String): Unit = admitTarget(owner)
    def source(owner: String,key: String): Option[MemoryUploads.Source] = sources.get((owner,key)).map(h => MemoryUploads.Source(h.id,h.revision,removed(h.id)))
    def head(source: UUID,revision: Int): Option[(UUID,IngestRequest,MemoryFilePlacement.File)] = for { epoch <- publications.epochOf(source,revision); request <- revisions.get((source,revision)); file <- rawRevisions.get((source,revision)).flatMap(_.headOption) } yield (epoch,request,file)
    def receipt(owner: String,key: String,requestId: UUID): Option[String] = receipts.get((owner,key,requestId)).map(_._1)
    def switch(heads: RetrievalUnit,owner: String,key: String,session: UUID,request: IngestRequest,epoch: UUID,requestId: UUID,digest: String,files: Option[List[MemoryFilePlacement.Remote]]): IngestReceipt = {
      val h=sources.getOrElseUpdate((owner,key),Head(session,owner,request,0,None))
      switchHead(heads,owner,key,h,request,requestId,digest,files)(publications.stored(h.id,h.revision,epoch,request.messages.size))
    }
  })
  /** The uploads' port on this archive, as a server configured with `settings` and `policy` has it: the attempts are
    * the archive's, whichever view opened them. */
  def uploads(settings: Config,policy: UploadPolicy): UploadStore = new UploadStore {
    def limits: UploadLimits = UploadPolicy.limits(settings)
    def open(owner: String,open: UploadOpen): UploadState = atomic(memoryUploads.open(settings,policy,owner,open))
    def status(owner: String,id: UUID): UploadState = MemoryArchive.this.locked(memoryUploads.status(settings,owner,id))
    def appendPart(owner: String,id: UUID,part: UploadPart,bodyBytes: Long): UploadState = memoryUploads.appendPart(settings,policy,owner,id,part,bodyBytes)
    def commit(owner: String,id: UUID): IngestReceipt = memoryUploads.commit(owner,id)
    def abort(owner: String,id: UUID): UploadState = MemoryArchive.this.locked(memoryUploads.abort(settings,owner,id))
  }
  /** Whether `reader` may read the source (PostgresArchive.visible): its owner, a reader the hook `share` gave the
    * owner's sessions to, and a member of a group that the owner is a member of. */
  private def readable(h: Head,reader: String): Boolean = !removed(h.id) && enabled(h.owner) && enabled(reader) && (h.owner==reader || additionalSharing(h.owner,reader) || owned.together(h.owner,reader))
  protected[chronicle] def head(reader: String,id: UUID): Head = sources.values.find(h => h.id==id && readable(h,reader)).getOrElse(throw DomainError("not-found","session not found"))
  /** The source's published generation as a reader finds it: none while its owner's indexing is off (SessionReads,
    * ''Views''). The publication itself stays, for when the indexing is on again. */
  private def indexedView(h: Head): Option[(ContentView,IngestRequest,String)] = published.get(h.id).filter(_ => eligibility(h.owner)._1)
  private def indexedRevision(h: Head): Option[Int] = h.indexed.filter(_ => eligibility(h.owner)._1)
  def session(reader: String,id: UUID): SessionInfo = locked {
    val h=head(reader,id); selectView(reader,id,None); val value=indexedView(h)
    val (view,r)=value.map(x => (x._1,x._2)).getOrElse((ContentView(h.revision,None),h.request))
    SessionInfo(view,id,h.owner,h.revision,indexedRevision(h),r.metadata,r.source,r.completion,r.redacted)
  }
  private def storedTarget(owner: String): OwnerTarget =
    targets.getOrElse(owner,throw DomainError("internal","missing owner target profile"))
  private def ownedHeads(owner: String): Iterator[Head] = sources.valuesIterator.filter(h => h.owner==owner && !removed(h.id))
  private def collectorAssignments(heads: Iterator[Head],reports: List[(CollectorProgressUpdate,Instant)]): Map[UUID,String] = {
    val reported=reports.map(_._1.collectorId)
    heads.map { head =>
      val namespace=revisions((head.id,head.revision)).source.collectorNamespace
      head.id -> reported.iterator.filter(id => namespace==id || namespace.startsWith(id+"/")).maxByOption(_.length).getOrElse(namespace)
    }.toMap
  }
  /** The standing projection has no search rows or view charges. Consume it under the archive's lock. */
  private[memory] def readEmbeddingStanding[A](selection: MemoryEmbeddingStanding.Selection)
      (read: Iterator[MemoryEmbeddingStanding.Row] => A): A = {
    import MemoryEmbeddingStanding.*
    val (observed,result)=committed {
      val observed=indexingEpoch
      (observed,read(embeddingStandingRows(selection)))
    }
    selection match {
      // A new lock acquisition observes a preference change that took effect after the snapshot.
      case Selection.Visible(_) => committed { Check(indexingEpoch==observed,"unavailable",AccessEpochs.indexingChanged) }
      case _ => ()
    }
    result
  }
  /** Called by joined readers under the archive's lock. */
  private[memory] def embeddingStandingRows(selection: MemoryEmbeddingStanding.Selection): Iterator[MemoryEmbeddingStanding.Row] = {
    import MemoryEmbeddingStanding.*
    requireStarted()
    val deployment=catalog.preferred
    val deploymentSpace=deployment.embedding.id
    def row(h: Head,selected: Option[String],job: Option[Job],withPublication: Boolean): Row = {
      val (allowed,epoch)=eligibility(h.owner)
      val status=EmbeddingStanding.effective(job.map(j => (j.state,j.claim.indexingEpoch)),allowed,epoch)
      val publication=if(!withPublication) None else published.get(h.id).map { (view,_,profile) =>
        Published(registeredSpace(profile),view.revision==h.revision,() => {
          val generation=view.generationId.getOrElse(throw DomainError("internal","publication missing generation"))
          generations(generation).chunks.size.toLong
        })
      }
      Row(selected.flatMap(registeredSpace).nonEmpty,deploymentSpace,selected.contains(deployment.profile),
        publication,status,job.exists(j => annotationEpochs.getOrElse(j.claim.jobId,0L)>0L))
    }
    def shownHeads(heads: Iterator[Head]): Iterator[Row] = {
      val selected=heads.filter(h => eligibility(h.owner)._1).map(h => h.id -> (h,targets.get(h.owner).map(_.profile))).toMap
      val current=jobs.valuesIterator.flatMap { j =>
        selected.get(j.claim.sessionId).collect {
          case (h,target) if j.claim.revision==h.revision && target.contains(j.claim.profile) => h.id -> j
        }
      }.toMap
      selected.valuesIterator.map((h,target) => row(h,target,current.get(h.id),true))
    }
    selection match {
      case Selection.Visible(reader) =>
        Check(enabled(reader),"unauthorized","owner disabled")
        shownHeads(sources.valuesIterator.filter(readable(_,reader)))
      case Selection.Archive => shownHeads(sources.valuesIterator.filter(h => !removed(h.id) && enabled(h.owner)))
      case Selection.Head(reader,session) =>
        val h=head(reader,session)
        val selected=targets.get(h.owner).map(_.profile)
        val job=jobs.valuesIterator.find(j => j.claim.sessionId==h.id && j.claim.revision==h.revision && selected.contains(j.claim.profile))
        Iterator.single(row(h,selected,job,false))
    }
  }

  // Manifest search authority under the joined archive lock; no nested unit and no legacy search bodies.
  private[memory] def manifestScope(reader: String,scope: SessionScope): Set[UUID] = {
    val byId=scope.sessionIds.toSet
    val names=scope.producerSessionIds.toSet
    val live=sources.valuesIterator.filter(readable(_,reader))
    val byName=live.filter(h => byId(h.id) || names(h.request.source.producerSessionId)).toList
    byName.iterator.filter(h => byId(h.id)).map(_.id).toSet ++ byName.groupBy(_.request.source.producerSessionId).iterator
      .filter((name,_) => names(name)).flatMap { (_,heads) =>
        SessionScopePolicy.named(reader,heads.map(h => ProducerSession(h.id,h.owner,h.request.source.subagentId))).map(_.id)
      }
  }
  private[memory] def manifestSemantic(reader: String): (StoredVector,Int) = {
    Check(enabled(reader),"unauthorized","owner disabled")
    if(eligibility(reader)._1) Check(targets.get(reader).flatMap(t => registeredSpace(t.profile)).nonEmpty,
      "unavailable","index profile has no verified descriptor")
    val stored=searchStored
    val standing=MemoryManifestSearch.standing(embeddingStandingRows(MemoryEmbeddingStanding.Selection.Visible(reader)))
    Check(!standing.unknown,"unavailable","visible publications or owner targets have an unknown or incompatible embedding profile")
    Check(standing.sessions.pending==0,"embedding-change",Application.embeddingChange(standing.sessions.embedded,standing.sessions.pending))
    (stored,space.dimensions)
  }
  private[memory] def manifestRequireCurrent(reader: String): Unit = {
    val old=sources.valuesIterator.filter(readable(_,reader)).flatMap(indexedView).flatMap(_._1.generationId).exists { id =>
      !retired(id) && generations.get(id).exists(!_.format.contains(PassageFormat.ContextAwareProblems))
    }
    Check(!old,"unavailable","a visible publication is not in the current passage format")
  }
  private[memory] def manifestView(reader: String,session: UUID,generation: UUID): (String,ContentView) = {
    val h=try head(reader,session) catch { case e: DomainError if e.code=="not-found" => ManifestSearch.mismatch() }
    val view=indexedView(h).map(_._1).filter(_.generationId.contains(generation)).getOrElse(ManifestSearch.mismatch())
    (h.owner,view)
  }
  private[memory] def manifestCheckView(reader: String,ref: ManifestSearch.Ref,budget: ReadBudget): Unit = {
    budget.admit(viewBytes(reader,ref.session))
    try selectView(reader,ref.session,Some(ref.view))
    catch { case e: DomainError if e.code=="not-found" || e.code=="indexed-view-disabled" => ManifestSearch.mismatch() }
    if(manifestChunk(ref).id!=ref.chunk) ManifestSearch.mismatch()
  }
  private def manifestChunk(ref: ManifestSearch.Ref): Chunk = generations(ref.view.generationId.get).chunks.lift(ref.slot)
    .map(_.chunk).filter(_.sessionId==ref.session).getOrElse(ManifestSearch.mismatch())
  private def manifestDescription(ref: ManifestSearch.Ref): IngestRequest =
    revisions.getOrElse((ref.session,ref.view.revision),ManifestSearch.mismatch())
  private[memory] def manifestPayloadBytes(reader: String,ref: ManifestSearch.Ref): Long = {
    val h=head(reader,ref.session)
    val r=manifestDescription(ref)
    ReadBudget.bytes(Json.obj("owner"->Json.fromString(h.owner),"revision"->Json.fromInt(h.revision),
      "indexed"->indexedRevision(h).fold(Json.Null)(Json.fromInt),"metadata"->Wire.encode(Metadata.codecJson,r.metadata),
      "source"->Wire.encode(SourceIdentity.codecJson,r.source),"completion"->Json.fromString(r.completion.toString),
      "redacted"->Json.fromBoolean(r.redacted)))+
      ReadBudget.bytes(Json.obj("id"->Json.fromString(ref.chunk.toString),"value"->Wire.encode(Chunk.codecJson,manifestChunk(ref))))
  }
  private[memory] def manifestFetch(reader: String,ref: ManifestSearch.Ref): SearchHit = {
    val h=head(reader,ref.session)
    val r=manifestDescription(ref)
    val info=SessionInfo(ref.view,ref.session,h.owner,h.revision,indexedRevision(h),r.metadata,r.source,r.completion,r.redacted)
    SearchHit(info,List(manifestChunk(ref).copy(score=ref.score)),ref.score)
  }

  private[memory] def archiveDoorRows(reader: String,ids: Option[Set[String]]): Iterator[ManifestArchiveFields.Entry] = {
    val byJob=jobs.valuesIterator.map(j => (j.claim.sessionId,j.claim.revision,j.claim.profile) -> j).toMap
    val selected=ids.fold(sources.valuesIterator)(_.iterator.flatMap(searchVerifyIds.get).flatMap(sources.get))
    selected.filter(readable(_,reader)).map { h =>
      val r=h.request; val view=indexedView(h).map(_._1); val generation=view.flatMap(_.generationId)
      val info=SessionInfo(ContentView(h.revision,None),h.id,h.owner,h.revision,indexedRevision(h),r.metadata,r.source,r.completion,r.redacted)
      val row=ArchiveRow(info,view,None,ArchiveProjection.latest(r.metadata,r.messages.iterator).map(_.toString),r.messages.size,Nil,
        byJob.get((h.id,h.revision,storedTarget(h.owner).profile)).map(shown),generation.flatMap(generations.get).flatMap(_.format))
      new ManifestArchiveFields.Entry(row,eligibility(h.owner)._1,() => ArchiveRows.tags(r.metadata.tags++generation.toList.flatMap(publications.generatedTags)))
    }
  }
  private[memory] def archiveDoorAnchor(reader: String,id: UUID,revision: Int): Option[(String,Metadata)] =
    for { k <- searchVerifyIds.get(id.toString); h <- sources.get(k) if readable(h,reader); r <- revisions.get((id,revision)) } yield (h.owner,r.metadata)
  private[memory] def archiveDoorSource(reader: String,id: UUID): Option[ManifestArchiveHydration.Source] =
    searchVerifyIds.get(id.toString).flatMap(sources.get).filter(readable(_,reader)).map { h =>
      val serving=for { (view,_,profile) <- indexedView(h); g <- view.generationId; kept <- generations.get(g) if kept.sessionId==id && kept.view==view
        binding <- revisionIdentities.get((id,view.revision)) if revisions.contains((id,view.revision)) } yield {
        def slot(generation: Publication,n: Int): Option[Chunk]=generation.problems.flatMap(_.chunkSlots.lift(n)).map(_.chunk)
        def member(n: Int): Option[ManifestArchiveHydration.Member]=for {
          chunk <- slot(kept,n) if chunk.sessionId==id
          posting <- heldPosting(chunk.id)
          servingVersion <- publications.pieceVersion(g) if servingVersion.session==id
          originVersion <- publications.pieceVersion(posting.origin)
          if originVersion.session==id && originVersion.lineage==servingVersion.lineage && originVersion.version<=servingVersion.version
          origin <- generations.get(posting.origin) if origin.sessionId==id
          writer <- jobs.get(originVersion.job).map(_.claim) if writer.sessionId==id && writer.profile==profile && writer.revision==origin.view.revision
          if slot(origin,n).exists(c=>c.id==chunk.id && c.sessionId==id)
          // A descendant's realized slot may contain this ID but did not write it.
          if originVersion.parent.fold(originVersion.version==0)(p=>generations.get(p).flatMap(_.problems)
            .exists(parent=> !parent.chunkSlots.lift(n).exists(_.chunk.id==chunk.id)))
        } yield ManifestArchiveHydration.Member(chunk.id,posting.ordinal)
        ManifestArchiveHydration.Publication(view,binding,profile,retired(g),kept.format.contains(PassageFormat.ContextAwareProblems),
          member,n => slot(kept,n).map(c=>ReadBudget.bytes(Json.obj("value"->Wire.encode(Chunk.codecJson,c)))),n=>slot(kept,n))
      }
      ManifestArchiveHydration.Source(h.owner,h.revision,eligibility(h.owner)._1,
        ArchiveProjection.metadataValues(h.request.metadata,h.request.source).size,serving,() => viewBytes(h))
    }

  /** The queue and the viewer's Activity corpus, authorized and copied under the same lock. */
  private[memory] def activityReading(owner: String,executed: Option[Set[String]]): ActivityReading = committed {
    // The clock may reenter the archive. Sample it before copying any part of the Activity state.
    val at=reading
    Check(enabled(owner),"unauthorized","owner disabled")
    val selected=storedTarget(owner)
    val profile=registry._2.getOrElse(selected.profile,throw DomainError("unavailable","index profile has no verified descriptor"))
    val descriptor=registry._1.getOrElse(profile._1,throw DomainError("unavailable","index profile has no verified descriptor"))
    IndexProfiles.verifiedSpace(profile._1,descriptor)
    Check(executed.forall(_(selected.profile)),"unavailable","retained target profile is not executable by this deployment")
    val queue=queueAt(at)
    val reported=reports(owner)
    val heads=collectorAssignments(ownedHeads(owner),reported)
    val ownedJobs=jobs.iterator.collect { case (id,job) if heads.contains(job.claim.sessionId) =>
      id -> ActivityJobReading(job.error,job.completed,failedStages.get(id))
    }.toMap
    ActivityReading(queue,queue.owners(owner),heads,ownedJobs,revisions.iterator.filter(row => heads.contains(row._1._1)).toMap,
      published.iterator.collect { case (id,value) if heads.contains(id) => id -> value._1.revision }.toMap,reported)
  }
  /** Consume the candidates within the authorized snapshot: the iterator never leaves this read unit. */
  private[memory] def readHintCandidates(reader: String,target: ExpressionHintTarget,field: Option[HintField])
      (read: Iterator[String] => HintValues): HintValues = readingIndexed(target.isInstanceOf[ExpressionHintTarget.Archive] && field.exists(MemoryExpressionHints.tagField)) {
    import MemoryExpressionHints.{metadataValues,received,tagField}
    units.requireCommitted()
    Check(enabled(reader),"unauthorized","reader disabled")
    val candidates=field.iterator.flatMap { selected => target match {
      case _: ExpressionHintTarget.Archive => sources.valuesIterator.filter(readable(_,reader)).flatMap { head =>
        val tags=if(!tagField(selected)) Nil else indexedView(head).flatMap(_._1.generationId).toList.flatMap { generation =>
          Check(retired(generation) || generations(generation).format.contains(PassageFormat.ContextAwareProblems),"unavailable","a visible publication is not in the current passage format")
          publications.generatedTags(generation)
        }
        metadataValues(head.owner,revisions((head.id,head.revision)),selected) ++ tags
      }
      case _: ExpressionHintTarget.ActivityCollectors =>
        val reported=reports(reader)
        selected match {
          case HintField.Collector => reported.iterator.map(_._1.collectorId) ++ collectorAssignments(ownedHeads(reader),reported).valuesIterator
          case HintField.After | HintField.Before => reported.iterator.map(row => received.format(row._2))
          case _ => throw DomainError("internal","unsupported collector hint field")
        }
      case ExpressionHintTarget.ActivityJobs(scope,collector) =>
        val profile=storedTarget(reader).profile
        val owned=ownedHeads(reader).toList
        val heads=owned.iterator.map(head => head.id -> head.revision).toMap
        val assigned=collectorAssignments(owned.iterator,reports(reader))
        jobs.valuesIterator.filter { row =>
          val job=row.claim
          val current=heads.get(job.sessionId).contains(job.revision) && job.profile==profile
          heads.contains(job.sessionId) && collector.forall(_==assigned(job.sessionId)) && (scope match {
            case ActivityJobScope.Current => current
            case ActivityJobScope.Historical => !current
            case ActivityJobScope.All => true
          })
        }.flatMap { row =>
          val job=row.claim
          val request=revisions((job.sessionId,job.revision))
          selected match {
            case HintField.Collector => Iterator.single(assigned(job.sessionId))
            case HintField.Profile => Iterator.single(job.profile)
            case HintField.Reason => row.error.iterator
            case _ => metadataValues(reader,request,selected)
          }
        }
    }}
    read(candidates)
  }
  def claim(profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,large: LargeJobs): Option[Claim] = locked {
    claimable(profiles,leaseSeconds); MemoryClaims.claim(queue,profiles,scope,leaseSeconds,large)(taking)
  }
  def claimInLane(profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,lane: ClaimLane): ClaimOutcome = locked {
    claimable(profiles,leaseSeconds); MemoryClaims.claimInLane(queue,profiles,scope,leaseSeconds,lane)(taking)
  }
  /** The checks of a claim of either order (PostgresArchive.claim). */
  private def claimable(profiles: Set[String],leaseSeconds: Int): Unit = { Check(profiles.nonEmpty && leaseSeconds>=0,"invalid","invalid claim profiles or lease"); profiles.foreach(catalog.resolve) }
  /** A claim's second unit, which a case can make the store fail: what the claim ends `lease-exhausted`, and its take. */
  protected def write[A](operation: MemoryWrite,changed: A => Option[Boolean])(unit: => A): A = unit
  private def writing[A](operation: MemoryWrite)(unit: => A): A = write[A](operation,_ => None)(unit)
  private def taking(unit: => Option[Claim]): Option[Claim] = write(MemoryWrite.Claim,(taken: Option[Claim]) => Some(taken.nonEmpty))(queueUnit(unit))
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
  def progress(c: Claim,completedWindows: Int,totalWindows: Int): Boolean = queueUnit {
    Check(completedWindows>=0 && totalWindows>=completedWindows,"invalid","invalid indexing progress")
    if(!valid(c)) false else {
      val j=jobs(c.jobId)
      if(j.completed>completedWindows || j.total.exists(_!=totalWindows)) false else { j.completed=completedWindows; j.total=Some(totalWindows); true }
    }
  }
  def defer(c: Claim,totalWindows: Int): Boolean = queueUnit {
    if(!valid(c)) false else if(headRevision(c)>c.revision) { val j=jobs(c.jobId); supersede(j); j.total=Some(totalWindows); false } else {
      val j=jobs(c.jobId); j.state=JobState.Queued; j.attempts-=1; j.until=None; j.claim=j.claim.copy(fence=j.claim.fence+1); j.completed=0; j.total=Some(totalWindows); true
    }
  }
  def handoff(c: Claim,next: IndexLane): Boolean = queueUnit {
    if(!valid(c)) false else if(headRevision(c)>c.revision) { supersede(jobs(c.jobId)); false } else {
      val j=jobs(c.jobId)
      j.state=JobState.Queued; j.nextStage=Some(next); j.attempts-=1; j.until=None
      if(next==IndexLane.Embedding) j.offered=None
      j.claim=j.claim.copy(fence=Math.incrementExact(c.fence)); j.completed=0; j.total=None
      true
    }
  }
  def renew(c: Claim,leaseSeconds: Int): Boolean = queueUnit {
    Check(leaseSeconds>0,"invalid","invalid claim lease")
    // An attempt that committed progress ends its job's run of consecutive failures.
    if(!valid(c)) false else { val j=jobs(c.jobId); j.until=Some(now.plusSeconds(leaseSeconds)); if(attemptOf(c).progressed) j.consecutive=0; true }
  }
  /** Staged in memory part by part and switched (MemoryPublications.publish): resumable by the job's run, a root or
    * the next version of the parent's lineage. */
  def publishProblems(c: Claim,rows: ProblemRows): Boolean = publications.publish(c,rows,attemptOf(c))
  /** What the switches left for retirement. Queued (`ch_generation_retirements`): the generation a root's switch
    * replaced, and the generations an explicit rebuild's publication retired (their rows, search entries and own tags
    * went at that switch). Not queued: the search entries that a switch left without a published generation to hold
    * them (the replaced generation's and its lineage's after a root's switch, the parent's superseded pieces after an
    * incremental version's); a source's retirement finds them by what its published generation holds. */
  protected val retirementQueue=mutable.LinkedHashSet.empty[UUID]
  /** The source's generations, and the pieces its published generation holds: what its retirement reads. */
  protected def held(session: UUID): (Set[UUID],Set[UUID]) =
    (generations.collect { case (id,value) if value.sessionId==session => id }.toSet,
      published.get(session).flatMap(_._1.generationId).flatMap(generations.get).fold(Set.empty[UUID])(_.chunks.map(_.chunk.id).toSet))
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
  def retire(c: Claim): Unit = atomic { retireSource(c.sessionId); removeEndedParts(Some((c.jobId,c.runId))) }
  def publicationParent(c: Claim): Option[PublicationParent] = locked(publications.parent(c))
  /** What the publications read and change of this archive (MemoryPublications.Archive). */
  protected def makePublications(archive: MemoryPublications.Archive): MemoryPublications = new MemoryPublications(config,archive)
  /** Opens a read-only publication view. The caller holds this archive's lock. */
  private[chronicle] def publicationPieces: PublicationPieces = publications.publicationPieces
  protected lazy val publications=makePublications(new MemoryPublications.Archive {
    def staging[A](claim: Claim)(work: => Option[A]): Option[A] = locked {
      if(valid(claim)) work else None
    }
    def unit[A](work: => A): A = atomic(work)
    def current(claim: Claim): Boolean = valid(claim)
    def preparePieces(claim: Claim,generation: UUID,guard: () => Unit): Option[PiecesPreparationJournal.Attempt] = {
      val units=publicationSearchUnits
      PiecesPreparation.prepare(claim,generation,piecesPreparationLane(new PiecesPreparation.CandidateLane {
        private def authorized: Boolean = units.publicationProfile==SearchUnits.profile(catalog.preferred) && valid(claim)
        def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = units.readCandidate { (reader,pieces,latest) =>
          guard()
          work(PiecesPreparation.CandidateRead(reader,pieces,units.publicationProfile,catalog,latest,() => authorized))
        }
        def unit[A](work: PiecesPreparation.Scope => A): A = {
          val answer=units.writePublicationJoined { (reader,_,pieces,_,journal) =>
            guard()
            work(PiecesPreparation.Scope(reader,pieces,units.publicationProfile,catalog,journal,() => authorized))
          }
          afterPiecesPreparationUnit()
          answer
        }
        def requireStaging(): Unit = locked(guard())
      }),piecesCountLimit)
    }
    def switchPieces(claim: Claim,validStage: () => Boolean)(work: (PiecesSwitch.Switch,RetrievalUnit,PiecesPreparationJournal.Journal,HeldOmissionReconcile.Reader) => Boolean): Boolean = {
      val seam=publicationSearchUnits; val id=claim.sessionId; val omission=new MemoryHeldOmissionReconcile(MemoryArchive.this)
      PiecesSwitch.run { switching =>
        val answer=seam.switchPublicationJoined(id)((pieces,journal,restore) => work(switching,pieces,journal,omission.reader(id,restore)))
        if(answer) afterPiecesSwitchUnit()
        answer
      } { (key,attempt,held,_) =>
        def observe(pieces: ponygirls.retrieval.RetrievalReads,journal: PiecesPreparationJournal.Journal) = {
          val job=jobs.get(claim.jobId).filter(_.claim==claim).map(_.state)
          PiecesSwitch.switchObservation(key,attempt,journal,job,published(key.session).map(_.generation),pieces,held.nonEmpty)
        }
        val seen=held.fold(seam.observePublicationJoined(observe)) { expected => admitHeldProof {
          seam.observeHeldRestore(id) { (pieces,journal,_,restore) =>
            val seen=observe(pieces,journal)
            omission.reader(id,restore).confirm(expected,seen,pieces) {
              valid(claim) && validStage()
            }
            seen
          }
        }}
        PiecesSwitch.Observed(seen,PiecesSwitch.RollbackEvidence.ExcludesPendingWriter)
      }
    }
    def installPieces(work: => Unit): Unit = installPreparedPieces(work)
    def completePublication(claim: Claim): Unit = {
      beforePiecesSwitchCompletion()
      if(!valid(claim)) throw new PiecesSwitch.Refused
      val j=jobs(claim.jobId); j.state=JobState.Complete; j.error=None; j.until=None; failedStages.remove(claim.jobId); ()
    }
    def leased(claim: Claim): Boolean = jobs.get(claim.jobId).exists(j => j.claim==claim && MemoryArchive.this.leased(j))
    def requirePolicy(claim: Claim): Unit = Check(catalog.resolve(claim.profile).policy==IndexPolicy.ContextAwareProblemsV1,"invalid","publication payload does not match profile policy")
    def dimensions: Int = space.dimensions
    def stored(profile: String): StoredVector = storedForm(registry._2.getOrElse(profile,throw DomainError("internal","a publication under a profile that is not registered"))._1)
    def job(id: UUID): Option[MemoryPublications.Queued] = jobs.get(id).map(j => MemoryPublications.Queued(j.claim.sessionId,j.claim.profile,j.claim.revision,j.claim.runId,j.claim.revisionBinding.id,j.claim.snapshot.digest))
    def published(session: UUID): Option[MemoryPublications.Published] = for { (view,_,profile) <- MemoryArchive.this.published.get(session); id <- view.generationId; stored <- generations.get(id) }
      yield MemoryPublications.Published(id,view.revision,profile,retired(id),stored.format.contains(PassageFormat.ContextAwareProblems))
    def content(generation: UUID): Option[MemoryPublication] = generations.get(generation).flatMap(_.problems)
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
    def supersede(claim: Claim): Unit = MemoryArchive.this.supersede(jobs(claim.jobId))
    def switch(claim: Claim,generation: UUID,rows: MemoryPublication): Boolean = publishGeneration(claim,generation,rows.chunks,IndexPolicy.ContextAwareProblemsV1,PassageFormat.ContextAwareProblems,Some(rows))
    def admitted(claim: Claim): Boolean = MemoryArchive.this.admitted(claim)
    def live(job: UUID,run: UUID): Boolean = jobs.get(job).exists(j => Set(JobState.Queued,JobState.Running)(j.state) && j.claim.runId==run)
    def replaced(generation: UUID): Unit = { retirementQueue+=generation; () }
    def generationDeleted(): Unit = secured()
  })
  private def publishGeneration(c: Claim,generation: UUID,chunks: List[IndexedChunk],policy: IndexPolicy,format: PassageFormat,problems: Option[MemoryPublication]): Boolean = locked {
    if(!valid(c)) false else {
      Check(catalog.resolve(c.profile).policy==policy,"invalid","publication payload does not match profile policy")
      problems.foreach(_.validate(c,space.dimensions,ProblemPassages.Source(revisions((c.sessionId,c.revision)).messages)))
      if(!valid(c)) false else if(published.get(c.sessionId).exists(_._1.revision>c.revision)) { supersede(jobs(c.jobId)); false } else {
        val h=head(c.owner,c.sessionId); h.indexed=Some(c.revision)
        val view=ContentView(c.revision,Some(generation))
        published.get(h.id).flatMap(_._1.generationId).filter(_!=generation).foreach { previous =>
          piecesPruneNotices+=PiecesSweep.PruneKey(h.id,Some(previous))
        }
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
        true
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
  private def rawFiles(id: UUID,revision: Int): List[MemoryFilePlacement.File] = rawRevisions.getOrElse((id,revision),throw DomainError("not-found","content view not found"))
  private def described(files: List[MemoryFilePlacement.File]): List[RawFileInfo] = files.zipWithIndex.map((file,index) => file.describe(index))
  private def readRawFiles(files: List[MemoryFilePlacement.File]): List[RawFile] = files.map {
    case MemoryFilePlacement.Local(file) => file.file
    case MemoryFilePlacement.Remote(path,digest,content) => RawFile(path,digest,new String(externalFiles.get.read(content,0L,content.length),UTF_8))
  }
  /** `raw` is a reading unit of the archive's account units, with no judgement of a session: one hold of the monitor,
    * and refused, as every unit is, when the work of an open unit begins it (it would answer from that unit's
    * unfinished rows). */
  def raw(reader: String,id: UUID,revision: Option[Int]): RawResult = accounts.read { _ =>
    val h=head(reader,id); val selected=revision.getOrElse(h.revision)
    Check(selected>0,"invalid","content revision must be positive")
    val files=rawFiles(id,selected)
    val size=files.iterator.map(_.size).sum
    Check(size<=config.maxRawReadBytes,"too-large",s"raw revision of $size bytes exceeds the raw read bound of ${config.maxRawReadBytes} bytes")
    RawResult(readRawFiles(files),selected)
  }
  /** One call of a browser session: the judgement first, in a unit of the archive's account units that only reads,
    * and the read inside that unit. The unit holds the monitor for the whole call, and refuses a judgement that
    * begins a unit of its own (MemoryAccountUnits, ''No unit inside a unit''). */
  private def judging[A](judged: AccountReading => Unit)(read: => A): A = accounts.read { unit => judged(unit); read }
  /** The archive's pin of a raw file ([[RawStore.Pin]]): the immutable identity of the pinned revision, and the store that answered it (one `raws` of this archive). The class is private to the archive: no
    * other code, of this package either, can make one, so a pin of this class that names a store as its issuer was
    * answered by that store. */
  private final class RawPin(val issuer: RawStore,val id: UUID,val revision: Int,val file: RawFileInfo,val windowBytes: Int,val identity: UUID) extends RawStore.Pin
  /** Fixture inspection of the stored head, after the fixture checks access under the monitor. */
  protected final def externalFileSnapshot(request: IngestRequest,id: UUID,revision: Int): IngestRequest =
    if(externalFiles.isDefined) request.copy(files=readRawFiles(rawFiles(id,revision))) else request
  /** The raw files in windows of `windowBytes` ([[RawStore]]), over this archive's state: the same sources, revisions,
    * users and sharing that every other port of the archive answers from. `raw` is the archive's own. Strict: it
    * refuses a window that is not within its file, a window larger than its pin's size, and a pin that this store
    * did not answer: a fabricated one, and the pin of another `raws` of the same archive. */
  def raws(windowBytes: Int): RawStore = {
    require(windowBytes>=1,"a window holds at least one byte")
    new RawStore {
      def raw(reader: String,id: UUID,revision: Option[Int]): RawResult = MemoryArchive.this.raw(reader,id,revision)
      def manifest(reader: String,judged: AccountReading => Unit,id: UUID,revision: Option[Int]): RawManifest = judging(judged) {
        val h=head(reader,id); val selected=revision.getOrElse(h.revision)
        RawManifest(id,selected,described(rawFiles(id,selected)))
      }
      def pin(reader: String,judged: AccountReading => Unit,id: UUID,revision: Int,file: Int): RawStore.Pin = judging(judged) {
        head(reader,id)
        val files=rawFiles(id,revision)
        val found=described(files).find(_.index==file).getOrElse(throw DomainError("not-found","raw file not found"))
        new RawPin(this,id,revision,found,windowBytes,revisionIdentities((id,revision)))
      }
      def window(reader: String,judged: AccountReading => Unit,pin: RawStore.Pin,from: Long,until: Long): Array[Byte] = {
        val pinned=pin match {
          case own: RawPin if own.issuer eq this => own
          case _ => throw new IllegalArgumentException("a raw window of a pin that this store did not answer")
        }
        judging(judged) {
          head(reader,pinned.id)
          Check(revisionIdentities.get((pinned.id,pinned.revision)).contains(pinned.identity),"not-found","content view not found")
          Check(0<=from && from<until && until<=pinned.file.bytes && until-from<=pinned.windowBytes,"internal","raw window out of range")
          rawFiles(pinned.id,pinned.revision)(pinned.file.index) match {
            case MemoryFilePlacement.Local(file) => MemoryFilePlacement.InStore.window((),file,from,until)
            case MemoryFilePlacement.Remote(_,_,content) => externalFiles.get.read(content,from,until)
          }
        }
      }
    }
  }
  // What the session reads (MemorySessionReads) take of this archive's state.
  protected def visibleSource(reader: String,id: UUID): MemorySource = { val h=head(reader,id); MemorySource(h.owner,h.revision,indexedRevision(h)) }
  protected def viewCharge(reader: String,id: UUID): Long = viewBytes(reader,id)
  protected def selectedView(reader: String,id: UUID,selector: Option[ContentView]): ContentView = selectView(reader,id,selector)
  protected def revisionOf(id: UUID,revision: Int): IngestRequest = revisions((id,revision))
  protected def chunksOf(generation: UUID): List[IndexedChunk] = generations(generation).chunks
  protected def visibleJobs(reader: String): List[JobInfo] = jobs.values.filter(j => sources.values.exists(h => h.id==j.claim.sessionId && readable(h,reader))).toList.map(shown)
  /** A job as a read shows it: as it is kept, but a Running attempt that its owner's indexing no longer admits as its
    * parking would leave it (IndexedJobRead.effective). */
  private def shown(j: Job): JobInfo = {
    val stage=failedStages.get(j.claim.jobId).flatMap(stage => IndexingFailureStage.parse(stage.toString))
    if(j.state==JobState.Running && !admitted(j.claim)) JobInfo(j.claim.jobId,j.claim.sessionId,j.claim.revision,JobState.Queued,math.max(j.attempts-1,0),j.error,0,None,stage)
    else JobInfo(j.claim.jobId,j.claim.sessionId,j.claim.revision,j.state,j.attempts,j.error,j.completed,j.total,stage)
  }
  def passages(reader: String,id: UUID,offset: Int,limit: Int,selector: Option[ContentView]): PassagesResult = locked {
    Check.contentPage(offset,limit); val view=selectView(reader,id,selector)
    view.generationId match {
      case None => PassagesResult(view,PassageFormat.Unindexed,Nil,0,offset)
      case Some(generation) =>
        val stored=generations(generation); val values=stored.problems.map(_.passages).getOrElse(Vector.empty)
        PassagesResult(view,PassageFormat.ContextAwareProblems,values.drop(offset).take(limit).map(PassageStorage.info).toList,values.size.toLong,offset)
    }
  }
  def passageSpans(reader: String,id: UUID,passageId: UUID,offset: Int,limit: Int,selector: Option[ContentView]): PassageSpansResult = locked {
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
  def fail(c: Claim,code: String): Unit = locked(writing(MemoryWrite.Fail)(queueUnit(failed(c,code,None))))
  def fail(c: Claim,code: String,stage: IndexingStage): Unit = locked(writing(MemoryWrite.Fail)(queueUnit(failed(c,code,Some(stage)))))
  private def ownerHeads(owner: String): List[Head] = sources.values.filter(h => h.owner==owner && !removed(h.id)).toList.sortBy(_.id.toString)
  private def ready(h: Head,profile: String): Boolean = published.get(h.id).exists(p => p._1.revision==h.revision && p._3==profile)
  private def switchSpace(profile: String): String = {
    val (space,descriptor)=(for { id <- registeredSpace(profile); json <- registry._1.get(id) } yield (id,json))
      .getOrElse(throw DomainError("unavailable","index profile has no verified descriptor"))
    IndexProfiles.verifiedSpace(space,descriptor)
    space
  }
  private def switchPlan(owner: String): OwnerProfileSwitch.Preview = {
    Check(enabled(owner),"unauthorized","owner disabled")
    val current=targets.getOrElse(owner,throw DomainError("internal","missing owner target profile"))
    switchSpace(current.profile)
    switchPlan(owner,current)
  }
  private def switchPlan(owner: String,current: OwnerTarget): OwnerProfileSwitch.Preview = {
    val destination=catalog.preferred
    val space=switchSpace(destination.profile)
    Check(space==destination.embedding.id && switchSpace(current.profile)==space,"unavailable","incompatible embedding space for profile switch")
    val selection=Json.arr(Json.fromString("owner-profile-switch-selection-v1"),Json.fromString(owner),
      Json.fromString(current.profile),Json.fromLong(current.epoch),Json.fromString(destination.profile))
    OwnerProfileSwitch.Preview(owner,current.profile,destination.profile,Wire.hash(selection.noSpaces))
  }
  private def switchProfile(owner: String,request: OwnerProfileSwitch.Apply): Unit = {
    val current=targets.getOrElse(owner,throw DomainError("unavailable","missing owner target profile"))
    val plan=switchPlan(owner,current)
    Check(current.profile!=plan.targetProfile && request.targetProfile==plan.targetProfile && request.selectionHash==plan.selectionHash,
      "conflict","profile switch selection changed or already current")
    Check(current.epoch<Long.MaxValue,"unavailable","owner target epoch overflow")
    targets(owner)=OwnerTarget(plan.targetProfile,current.epoch+1)
    val ownedSources=sources.valuesIterator.filter(_.owner==owner).map(_.id).toSet
    jobs.valuesIterator.filter(j => ownedSources(j.claim.sessionId) && j.claim.profile!=plan.targetProfile && unfinished(j))
      .foreach(j => supersede(j,OwnerProfileSwitch.superseded))
  }
  /** The plan of a rebuild. Its selection is bound to the owner's indexing epoch, as PostgreSQL's is
    * (ReindexCohort.selection): a plan made before the owner's indexing was turned off or on is no longer the
    * selection. At epoch 0 the hashed text names no epoch, as PostgreSQL's does not. */
  def preview(owner: String): OwnerReindexPreview = locked(reindexPreview(owner))
  private def reindexPreview(owner: String): OwnerReindexPreview = {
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
  def apply(owner: String,requestId: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome =
    locked(applyReindex(owner,requestId,targetProfile,selectionHash,confirm))
  private def applyReindex(owner: String,requestId: UUID,targetProfile: String,selectionHash: String,confirm: Boolean): OwnerReindexOutcome = undoArchive {
    Check(confirm && requestId!=null && selectionHash!=null && selectionHash.matches("[0-9a-f]{64}"),"invalid","valid rebuild selection and explicit confirmation required")
    Check(enabled(owner),"unauthorized","owner disabled")
    rebuilds.get((owner,requestId)) match {
      case Some(replay) =>
        Check(replay.hash==selectionHash && replay.result.targetProfile==targetProfile,"conflict","rebuild request ID bound to another selection")
        replay.result
      case None =>
        val plan=reindexPreview(owner)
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
              j.state=JobState.Queued; j.nextStage=None; j.offered=None; j.attempts=0; j.claim=j.claim.copy(fence=j.claim.fence+1,targetEpoch=epoch,runId=UUID.randomUUID()); j.until=None; j.completed=0; j.total=None; j.error=None; j.consecutive=0; j.range=None; failedStages.remove(j.claim.jobId)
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
  def status(owner: String,id: UUID): ReindexStatusResult = locked {
    Check(enabled(owner),"unauthorized","owner disabled")
    val rebuild=rebuilds.getOrElse((owner,id),throw DomainError("not-found","rebuild request not found"))
    val outcomes=rebuild.members.map { member =>
      if(rebuild.completed(member.sessionId)) "complete"
      else if(!sources.values.exists(h => h.id==member.sessionId && (h.revision==member.revision || jobs.get(member.jobId).exists(leased)) && !removed(h.id)) || target(owner)!=OwnerTarget(rebuild.result.targetProfile,rebuild.epoch) || !jobs.get(member.jobId).exists(_.claim.runId==member.runId)) "superseded"
      else if(jobs(member.jobId).state==JobState.Failed) "failed" else "pending"
    }
    ReindexStatusResult(id,rebuild.result.targetProfile,outcomes.size.toLong,outcomes.count(_=="complete").toLong,outcomes.count(_=="superseded").toLong,outcomes.count(_=="failed").toLong,outcomes.count(_=="pending").toLong)
  }
  def completed(owner: String): Boolean = locked {
    rebuilds.keysIterator.filter(_._1==owner).toList.lastOption.exists { (_,id) => val result=status(owner,id); result.complete==result.total }
  }

  // StorageMaintenance. Each legacy step is one unit under the archive's lock. The in-memory archive keeps no literal-search
  // aids and nothing to tune: those steps find nothing to do.
  private def step(work: => Unit): cats.effect.IO[Unit] = cats.effect.IO(atomic(work))
  def pruneCandidates: cats.effect.IO[Unit] = step(())
  /** The stored content of purged sources goes; the tombstone stays (`removed`). */
  def deletePurged: cats.effect.IO[Unit] = externalFiles match {
    case None => step { publications.erase(); purgedContent.clear() }
    case Some(files) => cats.effect.IO {
      eraseRaw(files,true)
      atomic { if(!files.pendingPurge) { publications.erase(); purgedContent.clear() } }
    }
  }
  /** Part uploads (MemoryUploads.sweep): ended leases recorded, what ended attempts received removed, old ended
    * attempts forgotten. */
  def sweepUploads: cats.effect.IO[Unit] = externalFiles match {
    case None => step(memoryUploads.sweep())
    case Some(files) => cats.effect.IO {
      atomic(memoryUploads.retireEnded())
      eraseRaw(files,false)
      atomic(memoryUploads.sweep())
    }
  }
  def tune: cats.effect.IO[Unit] = step(())
  def sweepStaged: cats.effect.IO[Unit] = step(publications.sweep())
  /** Every source's retirements, completed, and the embedding parts of every ended run (StorageMaintenance.retire). */
  def retire: cats.effect.IO[Unit] = step { sources.values.foreach(h => retireSource(h.id)); publications.erase(); removeEndedParts(None) }

  protected def indexCollectionBudget: Int = PiecesCollection.stepsPerNamespace
  protected lazy val indexCollectionLogger: logstage.IzLogger = logstage.IzLogger()
  private lazy val indexCollection = new PiecesCollection(indexCollectionBudget,clock,
    ns => cats.effect.IO.blocking(ingestSearchUnits.collectIndexStep(ns)),ns => cats.effect.IO.blocking(ingestSearchUnits.collectionBacklog(ns)))
  protected def indexSweepBudget: Int = PiecesSweep.attemptsPerPass
  protected final def newIndexSweep(budget: Int): PiecesSweep = new PiecesSweep(new MemoryPiecesSweep(this),budget)
  private lazy val defaultIndexSweep=newIndexSweep(indexSweepBudget)
  protected def indexSweep: PiecesSweep = defaultIndexSweep
  def collectIndex: cats.effect.IO[Unit] = PiecesSweep.beforeCollection(indexSweep.run(indexCollectionLogger),indexCollection.run(indexCollectionLogger))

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
            j.state=state; j.nextStage=None; j.offered=None; j.attempts=attempts; j.claim=j.claim.copy(fence=j.claim.fence+1,runId=UUID.randomUUID()); j.until=None; j.completed=0; j.total=None; j.error=error; j.consecutive=0; j.range=None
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
  def start(declaration: ArchiveDeclaration,report: String => Unit): Unit = start(declaration,config.indexingPolicy,report)
  private[memory] def start(declaration: ArchiveDeclaration,policy: IndexingPolicy,report: String => Unit): Unit = {
    val line=accounts.phase {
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
      registry=registering
      catalog=declaration.profiles
      indexingPolicy=policy
      users.keys.foreach(owner => targets.getOrElseUpdate(owner,OwnerTarget(declaration.profiles.preferred.profile,0)))
      retarget(declaration.profiles.preferred.profile)
      started=true
      val line=ArchiveLifecycle.startFillLine(filled.size)
      val enabled=users.iterator.collect { case (id,user) if user.enabled => id }.toSet
      val edges=owned.members.iterator.map((group,user) => ponygirls.retrieval.AdmissionEdge(user,group.toString)).toSet
      searchUnits(catalog.preferred).reconcileAdmission(enabled,edges)
      line
    }
    report(line)
  }
  /** ClaimOrderSeed.reseed: every unfinished job waits from one time and is filed by `bulkWork`. */
  def reseedClaimOrder(): ClaimOrderReseed = atomic {
    Check(started,"migration-required","the in-memory archive is not prepared; start this release first")
    val at=now; val seeded=jobs.values.filter(unfinished).toList
    seeded.foreach(j => waiting(j.claim.jobId)=(Some(at),Some(bulkWork(j))))
    ClaimOrderReseed(seeded.size,seeded.count(j => waiting(j.claim.jobId)._2.contains(true)))
  }
  /** The imperative accounts are the shared account library's rows: its count of the active ones. */
  def activeImperativeAccounts(): Int = locked { requireStarted(); accounts.activeImperative() }
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int = locked {
    requireStarted(); accounts.imperativeSealedByAnotherKey(keyId)
  }
  protected def piecesFillLane(lane: PiecesFill.Lane): PiecesFill.Lane = lane
  private[chronicle] def fillPieces(session: UUID,countLimit: Int): PiecesFill.Outcome =
    PiecesFill.run(session,piecesFillLane(new MemoryPiecesFill(this,session)),countLimit)

  private[memory] def piecesFillPublication(session: UUID): Option[PiecesFill.Publication] = for {
    (view,_,profile) <- published.get(session) if !removed(session)
    generation <- view.generationId
    source=sources.valuesIterator.find(_.id==session).getOrElse(throw DomainError("internal","published source is missing"))
    kept=generations.getOrElse(generation,throw DomainError("internal","published generation is missing"))
    (on,epoch)=eligibility(source.owner)
    ownerTarget=Option.when(enabled(source.owner))(targets.getOrElse(source.owner,throw DomainError("internal","missing owner target profile")))
  } yield PiecesFill.Publication(source.owner,generation,view.revision,revisionIdentities.get((session,view.revision)),profile,
    !retired(generation) && kept.format.contains(PassageFormat.ContextAwareProblems) && kept.problems.isDefined,
    ownerTarget,ChronicleIndexing.Eligibility(on,epoch))

  /** The per-call entrance already knows the immutable owner; seek the same source by its stored identity. */
  private[memory] def piecesFillPublication(session: UUID,owner: String): Option[PiecesFill.Publication] = for {
    (view,request,profile) <- published.get(session) if !removed(session)
    generation <- view.generationId
    source=sources.get((owner,key(request))).filter(_.id==session).getOrElse(throw DomainError("internal","published source is missing"))
    kept=generations.getOrElse(generation,throw DomainError("internal","published generation is missing"))
    (on,epoch)=eligibility(source.owner)
    ownerTarget=Option.when(enabled(source.owner))(targets.getOrElse(source.owner,throw DomainError("internal","missing owner target profile")))
  } yield PiecesFill.Publication(source.owner,generation,view.revision,revisionIdentities.get((session,view.revision)),profile,
    !retired(generation) && kept.format.contains(PassageFormat.ContextAwareProblems) && kept.problems.isDefined,
    ownerTarget,ChronicleIndexing.Eligibility(on,epoch))

  // Named reads for the held producer. Its caller holds the archive lock; no reader-triggered target creation.
  private[memory] def admitHeldProof[A](work: => A): A = trySweep(work).getOrElse {
    throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,DomainError("conflict-with-writer","archive busy during held proof"))
  }
  private[memory] def heldMetadata(id: UUID,revision: Int): Option[Metadata] = revisions.get((id,revision)).map(_.metadata)
  // publishGeneration stores rows.chunks itself as the search list. Check that immutable root in O(1);
  // the content walk then proves that filtering this very list by searchable drops no slot.
  private[memory] def heldSearchSequence(generation: UUID): Boolean =
    generations.get(generation).exists(p => p.problems.exists(rows => rows.chunks eq p.chunks))
  private[memory] def heldBirth(id: UUID): Option[UUID] = revisionIdentities.get((id,1))
  private[memory] def heldRegistry(name: String): Option[IndexProfile] = for {
    (space,policy,annotation) <- registry._2.get(name)
    descriptor <- registry._1.get(space)
  } yield HeldPiecesWork.profile(name,space,descriptor,policy.toString,annotation)
  private[memory] def heldTarget(owner: String): Option[OwnerTarget] = targets.get(owner)
  private[memory] def heldForm(space: String): StoredVector = storedForm(space)
  private[memory] def heldVersion(generation: UUID) = publications.pieceVersion(generation).map(v => HeldVersion(v.session,v.job,v.lineage,v.version,v.pieces))
  private[memory] def heldPrevious(pin: SessionProjection.LineagePin): Option[UUID] = publications.previousPieceVersion(pin).map(_._1)
  private[memory] def heldPosting(id: UUID): Option[MemoryPublications.Posting] = publications.entries.get(id)
  private[memory] def heldVector(id: UUID,key: (String,String,String)): Option[List[Double]] =
    publications.vectorReferences.get(id).filter(_==key).flatMap(publications.textVectors.get)
  private[memory] def heldTagCounts(lineage: UUID) = publications.tagCounts.get(lineage)
  private[memory] def heldView(generation: UUID) = generations.get(generation).map(p => (p.sessionId,p.view))
  private[memory] def heldContent(generation: UUID): Option[MemoryPublication] = generations.get(generation).flatMap(_.problems)
  private[memory] def heldJob(job: UUID): Option[(UUID,String)] = jobs.get(job).map(j => j.claim.sessionId -> j.claim.profile)

  private[memory] def piecesFillCatalog: IndexProfileCatalog = catalog
  private[memory] def piecesFillRegisteredSpace(profile: String): Option[String] = registeredSpace(profile)
  private def searchVerifyRow(identity: (String,String)): SearchFill.Source = {
    val h=sources(identity)
    SearchFill.Source(h.id,h.owner,identity._2,h.revision,removed(h.id),published.get(h.id).flatMap(_._1.generationId))
  }

  private[memory] def searchVerifySource(id: UUID): Option[SearchFill.Source] =
    searchVerifyIds.get(id.toString).filter(sources.contains).map(searchVerifyRow)

  /** The source-directory leg; heldWorkIds supplies independent proof/restore keys. */
  private[memory] def heldFillIds(after: Option[UUID],limit: Int): List[UUID] = {
    val keys=after.fold(searchVerifyIds.keysIterator)(id => searchVerifyIds.keysIteratorFrom(id.toString).dropWhile(_==id.toString))
    keys.take(limit).map(UUID.fromString).toList
  }

  private[memory] def searchVerifySources(after: Option[UUID]): List[SearchFill.Source] = {
    val rows=after.fold(searchVerifyIds.iterator)(id => searchVerifyIds.iteratorFrom(id.toString).dropWhile(_._1==id.toString))
    rows.take(SearchVerify.SourcePage).map((_,identity) => searchVerifyRow(identity)).toList
  }

  private[memory] def searchVerifyEnabled(after: Option[String],limit: Int): Vector[String] =
    MemorySearchVerify.page(users.iterator.collect { case (id,user) if user.enabled => id },after,limit,Ordering.String)

  private[memory] def searchVerifyMemberships(after: Option[ponygirls.retrieval.AdmissionEdge],limit: Int,
    order: Ordering[ponygirls.retrieval.AdmissionEdge]): Vector[ponygirls.retrieval.AdmissionEdge] =
    MemorySearchVerify.page(owned.members.iterator.map((group,user) => ponygirls.retrieval.AdmissionEdge(user,group.toString)),after,limit,order)

  private[memory] def piecesFillMetadata(session: UUID,revision: Int): Metadata =
    revisions.getOrElse((session,revision),throw DomainError("internal","missing published revision metadata")).metadata

  private[memory] def trySweep[A](work: => A): Option[A] = {
    if(!lock.tryLock()) None
    else try {
      accounts.refuseArchiveCallDuringWrite()
      units.requireCommitted()
      Some(work)
    } finally lock.unlock()
  }

  private var piecesPruneNotices=scala.collection.immutable.TreeSet.empty[PiecesSweep.PruneKey]
  private[memory] def seekPiecesPrunes(after: Option[PiecesSweep.PruneKey],through: Option[PiecesSweep.PruneKey],
    limit: Int): Vector[PiecesSweep.PruneKey] = {
    val order=summon[Ordering[PiecesSweep.PruneKey]]
    after.fold(piecesPruneNotices.iterator)(key => piecesPruneNotices.iteratorFrom(key).dropWhile(_==key))
      .takeWhile(key => through.forall(order.gteq(_,key))).take(limit).toVector
  }
  private[memory] def canPrunePieces(key: PiecesSweep.PruneKey): Boolean = piecesPruneNotices(key) && {
    removed(key.session) || key.candidate.exists { old =>
      // Only a switched staging enters generations. A later stage always gets a fresh id.
      generations.get(old).exists(_.sessionId==key.session) && !published.get(key.session).exists(_._1.generationId.contains(old))
    }
  }
  private[memory] def acknowledgePiecesPrune(key: PiecesSweep.PruneKey): Unit = { piecesPruneNotices-=key }
  private[memory] def withPruneNoticeUndo[A](work: => A): A = {
    val before=piecesPruneNotices
    var committed=false
    try {
      val answer=work
      committed=true
      answer
    } finally if(!committed) piecesPruneNotices=before
  }
  private[memory] def retiredPiecesMarker(a: PiecesPreparationJournal.Attempt): Unit = {
    val key=a.key
    if(removed(key.session)) piecesPruneNotices+=PiecesSweep.PruneKey(key.session,None)
    else if(!published.get(key.session).exists(_._1.generationId.contains(key.candidate)) &&
      (a.binding.origin==PiecesPreparationJournal.Origin.PublishedFill || generations.get(key.candidate).exists(_.sessionId==key.session)))
      piecesPruneNotices+=PiecesSweep.PruneKey(key.session,Some(key.candidate))
  }

  private[memory] def continuesPiecesAttempt(a: PiecesPreparationJournal.Attempt): Boolean = {
    import PiecesPreparationJournal.Origin
    a.binding.origin match {
      case Origin.PublishedFill => published.get(a.key.session).exists(_._1.generationId.contains(a.key.candidate))
      case Origin.Claimed(job,run,fence,stamp) =>
        jobs.get(job).exists(j => j.state==JobState.Running && j.claim.runId==run && j.claim.fence==fence) &&
          publications.pieceStage(job,run).exists(st => st.point.generation==a.key.candidate && st.stamp.toString==stamp)
    }
  }

}
