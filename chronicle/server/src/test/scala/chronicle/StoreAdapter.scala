package chronicle

import chronicle.api.*
import java.time.{Clock,Instant,ZoneId,ZoneOffset}
import java.util.UUID
import scala.concurrent.duration.FiniteDuration

/** What the worker suites read of a job beside the archive's port: its claims and its annotation ledger. */
final case class WorkerEvidence(claims: Int,reservations: Int,rejections: Int)
/** What the cases of a job's failures read of it beside the archive's port: its state, the attempts charged to it, the
  * code and the stage of its last recorded failure, its count of consecutive failures without progress, and `until`,
  * on the store's clock the end of its lease while it is Running and of its hold while it is Queued (None: neither). */
final case class JobRecord(state: JobState,attempts: Int,error: Option[String],stage: Option[IndexingStage],consecutive: Int,until: Option[Instant])

/** An operation of the archive's ports that a case can make its store fail. */
enum StoreOperation {
  /** `claim` and `claimInLane`. */
  case Claim
  /** `fail`: the record of an attempt's failure. */
  case Fail
  /** `reserveAnnotation`: the authorization of a window's call. */
  case ReserveAnnotation
  /** `rejectAnnotation`: the record of a rejected answer. */
  case RejectAnnotation
  /** `holdTransient`: the record of an attempt's transient failure, a hold or the terminal one. */
  case HoldTransient
  /** `holdProvider`: the record of an attempt's provider failure, a hold or a terminal one. */
  case HoldProvider
}
/** What became of an operation its store failed. */
enum FaultEffect {
  /** Nothing of the operation took effect. */
  case Refused
  /** The operation took effect, and its caller is told that it failed. */
  case Lost
}
/** A failure a case asks of its store: the next `times` executions of `operation` fail with a storage failure of
  * `failureClass`; the ones after them run as usual. */
final case class StoreFault(operation: StoreOperation,failureClass: StorageFailureClass,effect: FaultEffect,times: Int)
/** How the worker's lines name a failure its store raised (StorageFailure.reported, StorageFailure.state): each store's own. */
final case class FaultNames(exceptionClass: String,state: Option[String]) {
  /** The names in a line that carries both, as a regular expression. */
  def pattern: String = {
    val quoted=java.util.regex.Pattern.quote(exceptionClass); val sqlState=state.getOrElse("unavailable")
    s"exceptionClass=$quoted sqlState=$sqlState"
  }
}
/** What the in-memory store reports as the origin of a failure it raised. */
final class MemoryFault(operation: StoreOperation) extends RuntimeException(s"the in-memory store failed $operation")
/** The clock of an in-memory store: it stands at `start` until a case moves it forward (ContractStore.advance). */
final class StoreClock(start: Instant) extends Clock {
  private val current=new java.util.concurrent.atomic.AtomicReference[Instant](start)
  def advance(duration: FiniteDuration): Unit = { current.updateAndGet(_.plusNanos(duration.toNanos)); () }
  def instant(): Instant = current.get
  def getZone: ZoneId = ZoneOffset.UTC
  override def withZone(zone: ZoneId): Clock = this
}

/** One empty store for one case of a contract suite: its ports, and what a case arranges or observes that no port gives.
  * A suite states its behaviour once against this trait; both backends honour every member. */
trait ContractStore {
  def config: Config
  def catalog: IndexProfileCatalog
  /** The archive with its readers: one object, as production wires them. */
  def archive: SessionArchive & PassageReader & MessageSearchReader & ContextReader
  /** The same object, as the suites of its read ports name it. */
  def reader: PassageReader & MessageSearchReader & ContextReader = archive
  /** An archive opened on the store now, as a process started beside or after the first has one: on PostgreSQL a new
    * archive object on the same database, in memory the one object that holds the state. */
  def opened(): SessionArchive
  def reindex: OwnerReindex
  def collectors: CollectorProgressStore
  /** An owner rebuild: its plan, confirmed. */
  def rebuild(owner: String): OwnerReindexOutcome = { val plan=reindex.preview(owner); reindex(owner,UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true) }

  /** From now on `reader` reads `owner`'s sessions. PostgreSQL shares through a group of the two, so there `owner` reads
    * `reader`'s as well; the in-memory archive shares one way. */
  def share(owner: String,reader: String): Unit
  /** Ends what `share` gave `reader`. */
  def revokeSharing(owner: String,reader: String): Unit
  def disable(user: String): Unit
  /** The store's clock now: the one clock by which its leases and holds are judged. */
  def now: Instant
  /** Moves the store's time forward by `duration` for what the archive judges by it: afterwards every lease and every
    * hold of the store's jobs is that much nearer its end, or past it. The in-memory store's clock moves. PostgreSQL's
    * clock cannot be moved, and runs on by itself: there the stored ends move back by `duration` instead (and `now` stays
    * the database's), so a case states what is due after an advance, and what is not yet due only with a margin for the
    * time its own statements take. Nothing else of the store is moved (not when a job began to wait). */
  def advance(duration: FiniteDuration): Unit
  /** The owner's retry of one job: queued again with a new fence and a new annotation budget, a Complete one as a new run. */
  def retry(job: UUID): Unit
  /** Moves the owner's target to `profile` at its next epoch (the in-memory archive: for an owner that has sources), so
    * that the owner's earlier claims are no longer current. */
  def retarget(owner: String,profile: String): Unit
  /** The owner's purge of a source. */
  def purge(id: UUID): Unit
  /** Marks a generation retired, as the publication of an explicit rebuild leaves the ones it replaced. */
  def retire(generation: UUID): Unit
  /** Runs `body` while the generation carries an old-format label without being retired (a leftover), then restores it. */
  def leftover(generation: UUID)(body: => Unit): Unit

  /** From now on the store fails as `fault` says, in every archive `opened` afterwards; a new fault replaces the one
    * before. In memory the double raises the class. PostgreSQL ends the operation's statement with the SQLSTATE of the
    * class (a trigger raises it, as the server would), or loses the reply to the operation's COMMIT, so that the production
    * classifier makes the failure; it refuses (`test`) a fault that no statement of the operation ends with. Returns how
    * the worker's lines name the failure on this store. */
  def failing(fault: StoreFault): FaultNames

  /** The head revision as it was stored (no production read materializes a whole revision). */
  def headSnapshot(reader: String,id: UUID): IngestRequest
  /** The first page of a view's chunks and the raw files of a revision: reads both archives have outside a port. */
  def chunks(reader: String,id: UUID,view: ContentView): ChunksResult
  def raw(reader: String,id: UUID,revision: Int): RawResult
  /** The job as the store keeps it. */
  def job(id: UUID): JobRecord
  /** The stage recorded with the job's last failure. */
  def failureStage(job: UUID): Option[IndexingStage]
  /** The job's accepted checkpoints of `stage`. */
  def acceptedParts(job: UUID,stage: IndexingStage): Int
  def evidence(job: UUID): WorkerEvidence
}

/** What Chronicle's contract suites ask of a storage backend, one object per backend: an abstract suite takes the adapter
  * and runs as a `...DummyTest` on [[MemoryAdapter]] and as a `...PostgresTest` on [[PostgresAdapter]]. A store is empty
  * for each case, whatever ran before it. The two seeded entries plant rows that no port writes (jobs in a given state,
  * revisions without content, collector reports) for the suites of the indexes that read them. */
trait StoreAdapter {
  def store(config: Config)(run: ContractStore => Unit): Unit
  /** An Activity index over `seed`, observed at the seed's instant. */
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit
  /** An expression hint index over `seed`, with the changes its cases make afterwards. */
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit
}

/** The in-memory doubles: [[DummyArchive]] for the archive's ports, the doubles of the other ports beside it. */
object MemoryAdapter extends StoreAdapter {
  def store(config: Config)(run: ContractStore => Unit): Unit = run(new MemoryStore(config))
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = run(new DummyActivity(seed,Clock.fixed(seed.observedAt,ZoneOffset.UTC)))
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = run(new DummyHints(seed))
}
final class MemoryStore(val config: Config) extends ContractStore {
  val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
  private val clock=new StoreClock(MemoryStore.start)
  private val value=new DummyArchive(config,catalog,clock)
  def archive: SessionArchive & PassageReader & MessageSearchReader & ContextReader = value
  def opened(): SessionArchive = value
  def reindex: OwnerReindex = value
  val collectors: CollectorProgressStore = new DummyCollectorProgressStore
  def share(owner: String,reader: String): Unit = value.share(owner,reader)
  def revokeSharing(owner: String,reader: String): Unit = value.revokeSharing(owner,reader)
  def disable(user: String): Unit = value.setEnabled(user,false)
  def now: Instant = clock.instant()
  def advance(duration: FiniteDuration): Unit = clock.advance(duration)
  def retry(job: UUID): Unit = value.retryJob(job)
  def retarget(owner: String,profile: String): Unit = value.retainTarget(owner,profile)
  def purge(id: UUID): Unit = value.purge(id)
  def failing(fault: StoreFault): FaultNames = { value.failing(fault); FaultNames(classOf[MemoryFault].getName,None) }
  def retire(generation: UUID): Unit = value.retireGeneration(generation)
  def leftover(generation: UUID)(body: => Unit): Unit = value.leftover(generation)(body)
  def headSnapshot(reader: String,id: UUID): IngestRequest = value.headSnapshot(reader,id)
  def chunks(reader: String,id: UUID,view: ContentView): ChunksResult = value.pageChunks(reader,id,0,100,Some(view))
  def raw(reader: String,id: UUID,revision: Int): RawResult = value.raw(reader,id,Some(revision))
  def job(id: UUID): JobRecord = value.jobRecord(id)
  def failureStage(job: UUID): Option[IndexingStage] = value.failureStage(job)
  def acceptedParts(job: UUID,stage: IndexingStage): Int = value.acceptedParts(job,stage)
  def evidence(job: UUID): WorkerEvidence = value.workerEvidence(job)
}
object MemoryStore {
  /** Where an in-memory store's clock starts: an instant of its own, so that no case reads it as this process's time. */
  val start: Instant = Instant.parse("2026-01-01T00:00:00Z")
}
