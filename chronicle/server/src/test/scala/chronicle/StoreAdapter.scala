package chronicle

import chronicle.api.*
import java.time.{Clock,ZoneOffset}
import java.util.UUID

/** What the worker suites read of a job beside the archive's port: its claims and its annotation ledger. */
final case class WorkerEvidence(claims: Int,reservations: Int,rejections: Int)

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
  /** Ends the lease of the claim's job, by the store's clock. */
  def expire(claim: Claim): Unit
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

  /** The head revision as it was stored (no production read materializes a whole revision). */
  def headSnapshot(reader: String,id: UUID): IngestRequest
  /** The first page of a view's chunks and the raw files of a revision: reads both archives have outside a port. */
  def chunks(reader: String,id: UUID,view: ContentView): ChunksResult
  def raw(reader: String,id: UUID,revision: Int): RawResult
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
  private val value=new DummyArchive(config,catalog)
  def archive: SessionArchive & PassageReader & MessageSearchReader & ContextReader = value
  def opened(): SessionArchive = value
  def reindex: OwnerReindex = value
  val collectors: CollectorProgressStore = new DummyCollectorProgressStore
  def share(owner: String,reader: String): Unit = value.share(owner,reader)
  def revokeSharing(owner: String,reader: String): Unit = value.revokeSharing(owner,reader)
  def disable(user: String): Unit = value.setEnabled(user,false)
  def expire(claim: Claim): Unit = value.expireClaim(claim)
  def retry(job: UUID): Unit = value.retryJob(job)
  def retarget(owner: String,profile: String): Unit = value.retainTarget(owner,profile)
  def purge(id: UUID): Unit = value.purge(id)
  def retire(generation: UUID): Unit = value.retireGeneration(generation)
  def leftover(generation: UUID)(body: => Unit): Unit = value.leftover(generation)(body)
  def headSnapshot(reader: String,id: UUID): IngestRequest = value.headSnapshot(reader,id)
  def chunks(reader: String,id: UUID,view: ContentView): ChunksResult = value.pageChunks(reader,id,0,100,Some(view))
  def raw(reader: String,id: UUID,revision: Int): RawResult = value.raw(reader,id,Some(revision))
  def failureStage(job: UUID): Option[IndexingStage] = value.failureStage(job)
  def acceptedParts(job: UUID,stage: IndexingStage): Int = value.acceptedParts(job,stage)
  def evidence(job: UUID): WorkerEvidence = value.workerEvidence(job)
}
