package chronicle

import chronicle.api.*
import chronicle.storage.memory.*
import java.time.{Clock,Instant,ZoneId,ZoneOffset}
import java.util.UUID
import scala.concurrent.duration.FiniteDuration

/** What the worker suites read of a job beside the archive's port: its claims and its annotation ledger. */
final case class WorkerEvidence(claims: Int,reservations: Int,rejections: Int)
/** One authorization of a window's annotation call as the job's ledger keeps it: the reason recorded with its answer (a
  * rejection's, or AnnotationAttempts.continuedReason), whether that answer's parts were kept (a continued answer that was
  * the window's last non-final one keeps none), and the kept answers before the acceptance the authorization recorded.
  * Without a reason and an acceptance the call left no outcome. */
final case class LedgerRecord(reason: Option[String],kept: Boolean,accepted: Option[Int])
/** A window's partial answer as the store keeps it: the fragments its kept parts cover, the kept answers so far and the
  * fragments they stopped at, its chain, and the authorization of its last kept answer. */
final case class PartialRecord(window: Int,covered: Int,continuations: Int,stops: List[Int],chain: UUID,attempt: Int)
/** What the cases of a job's failures read of it beside the archive's port: its state, the attempts charged to it, the
  * code and the stage of its last recorded failure, its count of consecutive failures without progress, and `until`,
  * on the store's clock the end of its lease while it is Running and of its hold while it is Queued (None: neither). */
final case class JobRecord(state: JobState,attempts: Int,error: Option[String],stage: Option[IndexingStage],consecutive: Int,until: Option[Instant])

/** What a store keeps to answer searches from, counted in rows of its own: `entries`, the search entries of pieces, one
  * for each piece that the last phase of a publication (or ContractStore.storePublication) made searchable and that no
  * retirement, sweep or purge has removed since, whatever generation wrote it (a published one, a replaced one until
  * its retirement, a staged one); `tags`, the generated tags it reads for a published generation, one for each distinct
  * tag of a lineage and of a generation without a lineage. PostgreSQL also counts in `tags` the tags of a root that is
  * still staged, and keeps both of a generation that an explicit rebuild's publication retired until its retirement
  * has run: a case compares the counts when nothing is staged and no retirement is left. */
final case class SearchRows(entries: Int,tags: Int)

type StoreOperation = chronicle.storage.memory.MemoryWrite
object StoreOperation {
  export chronicle.storage.memory.MemoryWrite.*
  def staged(operation: StoreOperation): Boolean = operation match {
    case StagePassages(_) | StagePieces(_) | SearchEntries(_) => true
    case _ => false
  }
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

/** An upload attempt as its store keeps it, read without an operation of the attempt (which would record an ended
  * lease): which try of its intent it is, counted from 1; its phase as it is recorded (an Open one whose lease has ended
  * stays Open until an operation or the maintenance records it Expired); and `cleaned`, whether nothing of what it
  * received is left for the store to remove (it committed, or what it received was removed). */
final case class UploadRecord(attempt: Int,phase: UploadPhase,cleaned: Boolean)
/** A unit that a case started beside a unit in flight (UploadHooks.arriving). */
final class Arrival[A](task: java.util.concurrent.Future[A]) {
  /** What the unit answered, or its refusal: asked for once the unit in flight was let go. */
  def outcome: A = UploadHooks.outcome(task)
}
/** What the suites of part uploads arrange and read of a store beside the uploads' port; both backends honour every
  * member (ContractStore). */
trait UploadHooks {
  /** The uploads' port on this store, as a server configured with `config` and `policy` has it: the limits and the
    * lease are the view's, the attempts the store's. */
  def uploads(config: Config,policy: UploadPolicy): UploadStore
  /** The attempt as the store keeps it; None for one it does not keep (never opened, or forgotten). */
  def uploadRecord(upload: UUID): Option[UploadRecord]
  /** The messages the store holds of what the attempt received and no revision holds: 0 once the attempt committed
    * (they are its revision's) and once they were removed. */
  def stagedMessages(upload: UUID): Int
  /** The owner's live attempts: Open, with a lease that the store's clock has not passed. */
  def liveUploads(owner: String): Int
  /** Runs `unit`, one operation of the uploads' port, on a thread of its own and holds it at `point`
    * ([[UploadPoint]]): decided, with nothing of it in effect yet. `meanwhile` runs while it is held; then the unit is
    * let go, and its answer returned or its refusal raised. Fails when the unit ends without reaching the point.
    * PostgreSQL holds the unit at its first insert into a table that the point writes, by a lock on that table; the
    * in-memory archive holds it inside its monitor. */
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A
  /** Starts `unit` on a thread of its own and returns once it waits for a unit in flight (one that `held` holds):
    * PostgreSQL shows one more session waiting for a lock, the in-memory archive a thread blocked at its monitor.
    * Fails when the unit does not come to wait. */
  def arriving[A](unit: => A): Arrival[A]
  /** Returns once the store's clock has passed the lease of the attempt, also while a unit of the attempt is held:
    * the in-memory store's clock is moved to the lease's end; PostgreSQL's runs by itself and is waited for (a case
    * opens such an attempt with a lease of seconds, through its policy). */
  def passLease(upload: UUID): Unit
}
object UploadHooks {
  /** How long a case waits for a unit to reach a point, to come to wait, or to end once it is let go. */
  val patience: java.time.Duration = java.time.Duration.ofSeconds(10)
  def outcome[A](task: java.util.concurrent.Future[A]): A =
    try task.get(patience.toSeconds,java.util.concurrent.TimeUnit.SECONDS) catch { case failed: java.util.concurrent.ExecutionException => throw failed.getCause }
  /** `unit` on a daemon thread of its own. */
  def started[A](name: String)(unit: => A): (Thread,java.util.concurrent.FutureTask[A]) = {
    val task=new java.util.concurrent.FutureTask[A](() => unit)
    val thread=new Thread(task,name); thread.setDaemon(true); thread.start()
    (thread,task)
  }
  /** Waits until `reached`, at most `patience`. */
  def await(reached: => Boolean): Boolean = {
    val deadline=System.nanoTime()+patience.toNanos
    while(!reached && System.nanoTime()<deadline) Thread.sleep(2)
    reached
  }
}
/** The request whose rules an ingest of a legacy start is judged by (ContractStore.ingestLegacy). */
object LegacyStart {
  /** A start of the domain: it stands in the place of the legacy one where the rules of an ingest are judged. */
  val placed: String = "2000-01-01T00:00:00Z"
  /** `request` with a start of the domain. Its own start is a text `java.time.Instant.parse` reads: no release
    * admitted another, so none is planted. */
  def judged(request: IngestRequest): IngestRequest = {
    val started=request.metadata.startedAt.getOrElse(throw DomainError("test","a legacy ingest has a start"))
    Check(scala.util.Try(Instant.parse(started)).isSuccess,"test","a legacy start is a text Instant.parse reads: no release stored another")
    request.copy(metadata=request.metadata.copy(startedAt=Some(placed)))
  }
}

/** One empty store for one case of a contract suite: its ports, and what a case arranges or observes that no port gives.
  * A suite states its behaviour once against this trait; both backends honour every member. */
trait ContractStore extends QueueHooks with ActivityHooks with UploadHooks {
  def config: Config
  def catalog: IndexProfileCatalog
  /** The archive with its reads: one object, as production wires them. */
  def archive: SessionArchive & SessionReads
  /** The same object, as the suites of its read ports name it. */
  def reader: SessionReads = archive
  /** An archive opened on the store now, as a process started beside or after the first has one: on PostgreSQL a new
    * archive object on the same database, in memory the one object that holds the state. */
  def opened(): SessionArchive
  def reindex: OwnerReindex
  def collectors: CollectorProgressStore
  /** Search over what the store has published, and the archive of its heads: PostgreSQL's adapters on the store's
    * database; in memory the archive itself, which answers every port from one state. */
  def search: SearchIndex
  def archiveIndex: ArchiveIndex
  /** Stores `chunks` as the claim's current-format publication and completes its job, without the publication's
    * validation (no passages, spans or context; a generation without a lineage): the payloads a read boundary must
    * bear and no publication writes, an empty or an oversized tag among them. */
  def storePublication(claim: Claim,chunks: List[IndexedChunk]): Unit
  /** The store's epochs, maintenance and lifecycle (slice F4): each of the store the archive is on. */
  def epochs: AccessEpochs
  def maintenance: StorageMaintenance
  def lifecycle: ArchiveLifecycle
  /** What `declared` declares to a start of this store (ArchiveDeclaration.of, with the catalog of `declared`). A user
    * it declares beyond the store's own configuration is forgotten when the case ends, with what it owns. */
  def declaration(declared: Config): ArchiveDeclaration
  /** Of a purged source: the epochs of stored content that the store still keeps of it (0: nothing of it is left). */
  def leftBehind(source: UUID): Int
  /** What the switches left for retirement and nothing has removed yet, in entries of the store's own (0: nothing). */
  def retirements: Int
  /** What the store keeps to answer searches from, of every source and generation. */
  def searchRows: SearchRows
  /** The numbers of components of the vectors that the store keeps to answer searches of `session` by meaning: of
    * each search entry of the session's pieces ([[SearchRows]]), whatever generation wrote it. A case reads it while
    * no generation of the session is staged. */
  def vectorWidths(session: UUID): Set[Int]
  /** The stored form of the vectors of the store's configured embedding space
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1): a vector for each piece, or one for each
    * distinct text of an owner. */
  def form: SpaceForm
  /** The vectors that the store keeps for the configured embedding space where its form is `text` (SV.R24): for each
    * the owner and the key of the text (StoredVector.key), a pair for each distinct text of an owner that has a
    * stored vector. None in a space of the form `piece`, whose vectors are of pieces. */
  def textVectors: Set[(String,String)]
  /** An owner rebuild: its plan, confirmed. */
  def rebuild(owner: String): OwnerReindexOutcome = { val plan=reindex.preview(owner); reindex(owner,UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true) }
  /** An owner's mass retry of its failed jobs: its plan, confirmed under a request id of its own, in a unit of the
    * owner's mutations that judges no credential and keeps no receipt ([[mutations]]). */
  def massRetry(owner: String): MassRetryResult = {
    val plan=mutations.massRetryPlan(owner)(_ => ())
    mutations.mutate(owner)(_.massRetry(UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true))
  }

  /** From now on `reader` reads `owner`'s sessions. PostgreSQL shares through a group of the two, so there `owner` reads
    * `reader`'s as well; the in-memory archive shares one way. */
  def share(owner: String,reader: String): Unit
  /** Ends what `share` gave `reader`. */
  def revokeSharing(owner: String,reader: String): Unit
  def disable(user: String): Unit
  /** The account units of this store ([[AccountUnits]]): PostgreSQL's adapter on the store's database; in memory the
    * archive's own, over the state every other port of the archive answers from. What a case writes through them
    * the store takes back when the case ends, as for [[auth]]. */
  def accounts: AccountUnits
  /** The `Auth` of a process that declares `declared` over this store, as a server configured with `declared` has
    * it: its declared users, its master switch of the imperative accounts with their settings, its credentials over
    * the store's account units. It starts nothing: what the store holds is what its starts left
    * (`lifecycle.start(declaration(declared))` is a start of that process). PostgreSQL: `new Auth` on the store's
    * database. In memory: an `Auth` over the archive's units on the store's clock, which answers everything the
    * credentials and the owner's mutations answer, and refuses what is PostgreSQL's own until it has its port (a
    * credential judged on a connection). What a case leaves through it, the store takes back when the case ends:
    * its sessions and tokens, the declarations it started, the imperative accounts it made, its receipts, groups and
    * invitations. Its budget of job operations by tokens is the production one, on the store's clock in memory and
    * on the system's on PostgreSQL. */
  def auth(declared: Config): Auth
  /** [[auth]] with `jobs` as its budget of job operations by tokens, in place of the production one: a case's own
    * limits, on a clock of its own. */
  def auth(declared: Config,jobs: JobBudget): Auth
  /** The owner's mutations of this store ([[OwnerMutations]]): PostgreSQL's adapter over the account units of the
    * store's database; in memory the archive's own, over the state every other port of the archive answers from.
    * What a case writes through them the store takes back when the case ends, as for [[auth]]. */
  def mutations: OwnerMutations
  /** How many receipts the store keeps of the owner's requests. */
  def receipts(owner: String): Int
  /** Makes the end of the invitation `invitation` pass: from then on the store's clock is past the end the
    * invitation was given, so that it is open no longer ([[OwnerMutations.groups]]). The in-memory store's clock is
    * moved to that end, as [[advance]] moves it: everything else the store judges by its clock is that much later
    * too, the end of every invitation made before among it. PostgreSQL's clock cannot be moved: there the end that
    * the row of this one invitation holds is moved back to the present, by a statement of the fixture's own, and
    * nothing else is touched; no statement of production moves an invitation's end. */
  def endInvitation(invitation: UUID): Unit
  /** An issued token, arranged: minted by the browser session `session` of `auth` with these scopes and without the
    * job-operation right, by `Auth`'s mutation on every store (Auth.mutate, Operation.MintToken, under a request id
    * of its own). The mint itself is OwnerMutationsContract's: here it is how a case comes to hold an issued
    * token. */
  def mint(auth: Auth,session: Identity,name: String,scopes: List[Scope]): TokenResult =
    auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.MintToken(name,scopes))) match {
      case Result.Token(minted) => minted
      case other => throw DomainError("test",s"a mint was to answer its token: ${other.getClass.getSimpleName}")
    }
  /** A revoked issued token, arranged as [[mint]] arranges an issued one: `Auth`'s mutation (Operation.RevokeToken). */
  def revoke(auth: Auth,session: Identity,token: UUID): Unit = { auth.mutate(session,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(token))); () }
  /** The store's clock now: the one clock by which its leases and holds are judged. */
  def now: Instant
  /** Moves the store's time forward by `duration` for what the archive judges by it: afterwards every lease and every
    * hold of the store's jobs is that much nearer its end, or past it, and so is the lease of every Open upload
    * attempt; an ended upload attempt ended that much longer ago. The in-memory store's clock moves. PostgreSQL's
    * clock cannot be moved, and runs on by itself: there the stored ends move back by `duration` instead (and `now` stays
    * the database's), so a case states what is due after an advance, and what is not yet due only with a margin for the
    * time its own statements take. Nothing else of the store is moved (not when a job began to wait). PostgreSQL cannot
    * move the lease of an attempt that a unit in flight holds (`passLease`). */
  def advance(duration: FiniteDuration): Unit
  /** The owner's retry of one job: queued again with a new fence and a new annotation budget, a Complete one as a new run. */
  def retry(job: UUID): Unit
  /** Moves the owner's target to `profile` at its next epoch (the in-memory archive: for an owner that has sources), so
    * that the owner's earlier claims are no longer current. */
  def retarget(owner: String,profile: String): Unit
  /** This store as the process that starts under `declared` has it, that start made
    * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, section 3: a start under another embedding
    * space retargets): the ports, the hooks and the lifecycle of a process whose configuration is `declared`, over
    * the same archive. The start is one of what `declared` declares ([[declaration]]); a start that is refused fails
    * the call. PostgreSQL: a second store on the same database, on a pool of its own that is closed with the case;
    * the store it was asked of stays the process of its own configuration, beside it. In memory the archive is one
    * process at a time: from that start it uses the profiles and indexing default of `declared` for every store object
    * of the case, and the returned one names them (`config`, `catalog`). So a case asks the returned store for what
    * the process under `declared` does, and an earlier one only for what a process of another configuration can
    * still try (a write under a claim it took). */
  def under(declared: Config): ContractStore
  /** Registers the profiles and the embedding spaces that `declared` declares, as a start under it registers them,
    * and does nothing else of a start: no owner's target moves and no job changes. For a case that needs a second
    * embedding space registered and no retargeting. */
  def register(declared: Config): Unit
  /** The run that the job has now. */
  def run(job: UUID): UUID
  /** The runs that a job's run continues, as the store keeps them (ch_run_continuations; the specification above,
    * U7.R30): for a job and a run of it, the job and the run that it was put in the place of. */
  def continuations: Map[(UUID,UUID),(UUID,UUID)]
  /** The records of the retargetings that starts of this store made, in their order (ch_embedding_space_changes; the
    * specification above, U7.R8). */
  def spaceChanges: List[EmbeddingSpaceChange.Record]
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
  /** An ingest as a release before the start's domain made it (owner decision Q282): `request`, whose start is a text
    * that `java.time.Instant.parse` reads and the time rule of search does not place (SearchPolicy), is stored as
    * that release stored it, the start as it is written. No port stores such a start any more: an ingest and an
    * upload refuse it `invalid`. The revisions those releases stored are still read as they are. Every other rule of
    * an ingest applies to `request`. PostgreSQL: the port's ingest of the request with a start of the domain, and then
    * the request's own start wherever the store keeps a revision's start (PostgresStore.ingestLegacy says where); in
    * memory: the archive's ingest, its rules judged of the request with a start of the domain. */
  def ingestLegacy(owner: String,request: IngestRequest): IngestReceipt
  /** The first page of a view's chunks. */
  def chunks(reader: String,id: UUID,view: ContentView): ChunksResult = archive.pageChunks(reader,id,0,100,Some(view))
  /** The page of a view's chunks with ordinals in [offset, offset+limit). */
  def chunks(reader: String,id: UUID,view: ContentView,offset: Int,limit: Int): ChunksResult = archive.pageChunks(reader,id,offset,limit,Some(view))
  /** The raw files of a revision, whole: the raw store's `raw` ([[RawStore]]) on the stores that have the port
    * ([[raws]]), and the ClickHouse store's own read until it has it (A6). */
  def raw(reader: String,id: UUID,revision: Int): RawResult
  /** The raw files of this store as their port answers them ([[RawStore]]), in windows of `windowBytes`: over the
    * state every other port of the store answers from, with pins that state that size. PostgreSQL: the port's
    * adapter on the store's database and archive, both of its sizes `windowBytes` (PostgresRawStore; a server's
    * archive is that adapter with the sizes of its wiring). In memory: the archive's (DummyArchive.raws). */
  def raws(windowBytes: Int): RawStore
  /** `messages` of the archive with `pageBytes` in the place of the port's bound of a page (SessionReads.messagePageBytes). */
  def messagesWithin(reader: String,id: UUID,offset: Int,limit: Int,view: ContentView,pageBytes: Long): MessagesResult
  /** The job as the store keeps it. */
  def job(id: UUID): JobRecord
  /** The job's annotation ledger of `window`: its authorizations in the order they were given, over every budget epoch. */
  def ledger(job: UUID,window: Int): List[LedgerRecord]
  /** The partial answers the store keeps of the job's windows, in the windows' order. */
  def partials(job: UUID): List[PartialRecord]
  /** The chain markers the store keeps of the job's windows, in the windows' order: the chain whose partial answer may be
    * resumed (None: no chain of the window may). */
  def chainMarkers(job: UUID): List[Option[UUID]]
  /** Everything the store keeps of the job and of its attempts' work, in lines of the store's own that are the same as
    * long as none of it changed: the job as it is queued, its annotation ledger, its partial answers, its chain markers
    * and its accepted parts. A case compares what it read at two moments. */
  def written(job: UUID): List[String]
  /** The stage recorded with the job's last failure. */
  def failureStage(job: UUID): Option[IndexingStage]
  /** The job's accepted checkpoints of `stage`. */
  def acceptedParts(job: UUID,stage: IndexingStage): Int
  /** The accepted work of other runs that the job's current run took by reference (IndexCheckpoints.windowWork): at its
    * own coordinates (stage, window, part) the job, window and part of the checkpoint it names. */
  def references(job: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)]
  /** The same of the run `run`, which the job has now or had ([[run]]): the references of a run that has ended stay
    * with its job, for the runs that continue it
    * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R14, U7.R30). */
  def references(job: UUID,run: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)]
  /** The generation that the job's current run has staged and not switched to, which no reader selects. */
  def staged(job: UUID): Option[UUID]
  /** The resume hint the job's next claim hands to its attempt (ClaimAttempt), in the store's own words: None when the
    * job has none. A case compares what it read at two moments, or of two jobs. */
  def resumeHint(job: UUID): Option[String]
  def evidence(job: UUID): WorkerEvidence
}

/** A part of the archive that a store has or does not have yet: what a contract case needs of its store beside the
  * store's start, its users and its epochs, which every store has. The stores are given the parts one after another
  * (the third store, on ClickHouse, slice by slice of docs/drafts/20261201-1717-chronicle-clickhouse-design.md,
  * section 7); the in-memory and the PostgreSQL store have all of them. A case names the parts it needs
  * ([[StoreAdapter.has]]) and is a case of the stores that have them: it runs on each of those with the same
  * assertions, and on the others it is not defined (it is no skipped case there). */
enum StorePart {
  /** Sources and their revisions: `ingest`, the reads of a session and its messages, the read budget (slice A1). */
  case Content
  /** Jobs: claims, renewals, progress, checkpoints, the annotation ledger, failures and holds, with the queue's hooks
    * (ContractStore.queueRow, plant) and the start's and the reseed's work on jobs (A2). */
  case Jobs
  /** Publications: `publishProblems` and `publish`, the generations a read selects, retirement, and the maintenance's
    * steps over them (A3). */
  case Publications
  /** The account plane and the owner's mutations: sharing, an owner's indexing choice, sessions and tokens, purge,
    * retry, rebuild and the profile switch (A5). The owner's mass retry is a part of its own
    * (as are [[BulkRetry]], [[OwnerRebuild]] and [[OwnerProfileSwitch]]; `Accounts` alone covers the owner's
    * single-job retry, not an owner-wide retry). The part of the mass retry is named below
    * ([[UnchangedEpochCohort]]). */
  case Accounts
  /** The owner's retry of its failed jobs in bulk: the plan (`OwnerMutations.retryFailedPlan`) and its apply
    * (`OwnerUnit.retryFailed`, also exercised through `ContractStore.retryFailed`). */
  case BulkRetry
  /** The owner's rebuild: `OwnerMutations.reindexPlan`, `OwnerUnit.reindex`, the cohort's status
    * (`OwnerMutations.reindexStatus`), and the direct port `OwnerReindex` (preview, apply, completion and status). */
  case OwnerRebuild
  /** The owner's switch of target profile without a rebuild: `OwnerMutations.profileSwitchPlan` and
    * `OwnerUnit.profileSwitch`. */
  case OwnerProfileSwitch
  /** Part uploads: the uploads' port with its hooks (ContractStore.uploads, uploadRecord, stagedMessages, held) and
    * the maintenance's sweep of ended attempts (A6). */
  case Uploads
  /** Find within a session: `searchSessionMessages` (A4a). */
  case Find
  /** The context of a message: `readMessageContext` (A4a). */
  case Context
  /** The search index and what it keeps of a published generation: its tag counts and the scope row (A4b). A case
    * that reads the tags of a published generation needs it, the hints' union of a head's and its published
    * generation's tags among them. */
  case Search
  /** The raw files: the raw store's port (ContractStore.raws), a revision's files whole and in byte windows to a
    * browser session (A6). */
  case Raw
  /** The archive index: `browse`, `sourceSearch`, the lookup by a producer's session id and the names of its two
    * rankings, `ranking` and `searchRanking` (A4b-2). The search index is built before it (A4b-1), so a case that
    * reads both names both. */
  case Archive
  /** The removal of the embedding parts of ended runs by the archive's and the maintenance's retirement
    * (IndexCheckpoints, ''What is kept''; `SessionArchive.retire`, `StorageMaintenance.retire`). A case whose
    * expectation rests on that removal needs it; the store on ClickHouse retires the lineage alone until a slice of
    * its own builds the removal there. */
  case PartRetirement
  /** A second registered embedding space of an annotation identity, and what a store does where one is
    * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7): the registration of a second space
    * without a start (ContractStore.register), a process under another space (ContractStore.under), the reads of a
    * decision and of a reference across the profiles of the identity, the runs that a run continues and the record
    * of a retargeting. The store on ClickHouse has the reads of the state with one space, and refuses the read of a
    * window's decision where a second space is registered, until a slice of its own builds the rule of that state
    * there (A3-4). */
  case SecondSpace
  /** The stored form of the vectors of an embedding space
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R24): `ContractStore.form` and
    * `ContractStore.textVectors`, and what a store does by the form, a vector for each piece or one for each distinct
    * text of an owner. A case of a space of the form `text` needs it. The in-memory and the PostgreSQL store have
    * it; the store on ClickHouse has none, and that specification builds nothing there (SV.R24). */
  case StoredForm
  /** A cohort whose members stand at their owner's unchanged target epoch: the owner's mass retry of its failed
    * jobs (OwnerMutations.massRetryPlan, OwnerUnit.massRetry), which makes the jobs that it renews members of a
    * rebuild's cohort and moves neither the owner's target profile nor its epoch. A case that reaches one of the
    * two members names it, in the contracts that register their cases by parts; a case whose apply of a mass retry
    * is refused by its credential before the operation is dispatched reaches neither, and does not name it. The
    * in-memory store, the PostgreSQL store and the store on MongoDB have it: the last finds a cohort's member at
    * every target epoch, 0 too, and reads every member of a session at a claim's target (`storage.mongodb.Rebuilds`,
    * MongoOwnerReindex.scala), and a case that needs a second embedding space as well ([[SecondSpace]]) is no case
    * of it. The store on ClickHouse answers `NotBuilt` for the two members: it has neither of the two operations
    * that the mass retry is made of, and the plan and the apply of the retry of failed jobs and of the rebuild
    * answer `NotBuilt` there (its slice A5). */
  case UnchangedEpochCohort
}
/** What Chronicle's contract suites ask of a storage backend, one object per backend: an abstract suite takes the adapter
  * and runs as a `...DummyTest` on [[MemoryAdapter]] and as a `...PostgresTest` on [[PostgresAdapter]]; the suites of the
  * ports that the ClickHouse storage has run as a `...ClickHouseTest` on its adapter too. A store is empty
  * for each case, whatever ran before it. The two seeded entries plant rows that no port writes (jobs in a given state,
  * revisions without content, collector reports) for the suites of the indexes that read them. */
trait StoreAdapter {
  def searchIndex(store: ContractStore): SearchIndex = store.search
  /** The memory pieces reader cannot open a new joined unit inside its callback. */
  def refusesNestedSearchWrite: Boolean = false
  /** The scaled write capacities used by the bounded owner-operation contract. Unbounded stores have no such leg. */
  def ownerOperationBound: Option[OwnerOperationBound] = None
  /** The parts of the archive this backend has: all of them, unless the backend says otherwise. */
  def parts: Set[StorePart] = StorePart.values.toSet
  /** Whether a case that needs `needed` is a case of this backend. */
  final def has(needed: StorePart*): Boolean = needed.forall(parts)
  /** The form in which a store of this backend has the configured embedding space of `config`
    * (ContractStore.form): the form in which a start registers a space, unless the backend states another. */
  def form(config: Config): SpaceForm = SpaceForm.registered(config)
  /** The bound of a case of a contract suite on this backend, given the suite's own: munit's default, or the value the
    * suite declares. The bound is a value of the leg (owner decision Q323), so every contract class takes its
    * `munitTimeout` from here. The suite's own, unless the backend says otherwise: the in-memory and the PostgreSQL
    * backend give it as it is, and no backend gives a shorter one. */
  def caseBound(own: scala.concurrent.duration.Duration): scala.concurrent.duration.Duration = own
  /** The lease, in seconds, that a contract case gives with its claims on this backend, given the case's own and the
    * bound that the case's leg declares for it (None: the leg declares none). The lease is a value of the leg (owner
    * decision Q387), as the bound is: the case's own, unless the backend says otherwise, and the in-memory and the
    * PostgreSQL backend give it as it is. A backend that says otherwise guarantees this: on a leg that declares a bound
    * for the case, a lease the case gives is not shorter than that bound, so that no lease can end before the case's
    * bound does. */
  def caseLease(own: Int,declared: Option[FiniteDuration]): Int = own
  /** How long a contract case waits, at most, for what its own run does on this backend (the bound of a wait that only
    * ends a hung run), given the case's own and the bound that the case's leg declares for the case (None: the leg
    * declares none). Such a wait is a value of the leg, as the lease of [[caseLease]] is (decided by the integrator
    * under the owner's decision Q394, for a fixture value of a contract case that is not the case's subject and that
    * only removes a race with real time): the case's own, unless the backend says otherwise, and the in-memory and
    * the PostgreSQL backend give it as it is. A backend that says otherwise guarantees this: on a leg that declares
    * a bound for the case, the wait is not shorter than that bound, so that a run which is only slow is failed by the
    * case's bound and by no wait inside it. */
  def caseWait(own: FiniteDuration,declared: Option[FiniteDuration]): FiniteDuration = own
  /** Whether a publication on this backend has a last phase, which makes the staged pieces searchable part by part
    * and whose stopping part a job's resume hint names (SessionArchive, ''Publications''). A store that makes a piece
    * searchable as it stages it has none: the cases of that phase (a fault of StoreOperation.SearchEntries, the
    * resume hint) are defined for the stores that have it, and are no cases of the others. */
  def lastPhase: Boolean = true
  /** A fresh store with its engine available but with no Chronicle start or migrations. */
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit
  def store(config: Config)(run: ContractStore => Unit): Unit
  /** An Activity index over `seed`, observed at the seed's instant. */
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit
  /** An expression hint index over `seed`, with the changes its cases make afterwards. */
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit
}

/** The in-memory store with [[DummyArchive]] hooks for planting rows and observing units in cases. */
object MemoryAdapter extends StoreAdapter {
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = {
    val archive=new chronicle.storage.memory.MemoryArchive(config,IndexProfileCatalog.current(config),new StoreClock(MemoryStore.start),chronicle.storage.memory.MemoryVectorForm.Piece)
    run(archive,archive)
  }
  def store(config: Config)(run: ContractStore => Unit): Unit = run(new MemoryStore(config))
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = MemoryActivitySeeds.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MemoryActivitySeeds.hints(seed)(run)
}
/** [[MemoryAdapter]] with the spaces of every store in the form `stated`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24, SV.R26): the in-memory leg of a contract
  * suite on a stated form, whichever form a start registers a space in. */
final class MemoryFormAdapter(stated: SpaceForm) extends StoreAdapter {
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = MemoryAdapter.unstarted(config)(run)
  override def form(config: Config): SpaceForm = stated
  def store(config: Config)(run: ContractStore => Unit): Unit = run(new MemoryStore(config,stated))
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = MemoryAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MemoryAdapter.hints(seed)(run)
}
/** A store object of one in-memory archive: `value`, with its clock and its collector reports. The archive is built
  * as the first start of a configuration left it; a store object of another configuration over the same archive is
  * the process that started under that one ([[ContractStore.under]]). */
final class MemoryStore private (val config: Config,clock: StoreClock,value: DummyArchive) extends ContractStore {
  private def this(config: Config,clock: StoreClock,form: SpaceForm) = this(config,clock,new DummyArchive(config,IndexProfileCatalog.current(config),clock,form))
  /** An empty archive as the first start of `config` left it, its spaces of the form in which a start registers one. */
  def this(config: Config) = this(config,new StoreClock(MemoryStore.start),SpaceForm.registered(config))
  /** The same with the spaces of the archive in `form`. */
  def this(config: Config,form: SpaceForm) = this(config,new StoreClock(MemoryStore.start),form)
  val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
  private[chronicle] val storage=new MemoryStorage(value,config,catalog,clock,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
  def collectors: CollectorProgressStore = storage.collectors
  def archive: SessionArchive & SessionReads = storage.archive
  def opened(): SessionArchive = storage.archive
  def reindex: OwnerReindex = storage.reindex
  def search: SearchIndex = storage.search
  def archiveIndex: ArchiveIndex = storage.archiveIndex
  def storePublication(claim: Claim,chunks: List[IndexedChunk]): Unit = value.storePublication(claim,chunks)
  def epochs: AccessEpochs = storage.epochs
  def maintenance: StorageMaintenance = storage.maintenance
  def lifecycle: ArchiveLifecycle = storage.lifecycle
  def declaration(declared: Config): ArchiveDeclaration = ArchiveDeclaration.of(declared,IndexProfileCatalog.current(declared))
  def leftBehind(source: UUID): Int = value.leftBehind(source)
  def retirements: Int = value.pendingRetirements
  def searchRows: SearchRows = value.searchRows
  def vectorWidths(session: UUID): Set[Int] = value.vectorWidths(session)
  def form: SpaceForm = value.form
  def textVectors: Set[(String,String)] = value.textVectors
  def activity(view: ActivityClaimOrderView,observed: Clock): ActivityIndex = storage.activityFor(catalog,view,observed)
  def activityOf(executed: IndexProfileCatalog)(run: ((ActivityClaimOrderView,Clock) => ActivityIndex) => Unit): Unit = run((view,observed) => storage.activityFor(executed,view,observed))
  def share(owner: String,reader: String): Unit = value.share(owner,reader)
  def revokeSharing(owner: String,reader: String): Unit = value.revokeSharing(owner,reader)
  /** Ends every sharing the store holds, at once: each membership is removed as [[revokeSharing]] removes it and
    * advances the security epoch, a member of a group of the owners' mutations as what [[share]] gave. This store's
    * alone, and no member of [[ContractStore]]: for the run authority's case of a sharing that is emptied whole,
    * which PostgreSQL's leg arranges by a statement of its own (RunAuthorizationTest). */
  def revokeAllSharing(): Unit = value.revokeAllSharing()
  def disable(user: String): Unit = value.setEnabled(user,false)
  def accounts: AccountUnits = storage.accounts
  def auth(declared: Config): Auth = auth(declared,new JobBudget(JobLimits.production,clock))
  def auth(declared: Config,jobs: JobBudget): Auth = storage.authFor(declared,jobs)
  /** The run authority of a process on this store ([[MemoryRunAuthorization]]): `auth` is that process's `Auth`
    * over this store ([[auth]]). This store's alone: PostgreSQL's is production's (PostgresRunAuthorization). */
  def authorization(auth: Auth): RunAuthorization = storage.authorize(auth,storage.epochs)
  /** [[authorization]], with the security epoch read through `epochs`: a view of this store's epochs ([[epochs]])
    * through which a case observes the reading. */
  def authorization(auth: Auth,epochs: AccessEpochs): RunAuthorization = storage.authorize(auth,epochs)
  def mutations: OwnerMutations = storage.mutations
  def receipts(owner: String): Int = value.receiptsOf(owner)
  def endInvitation(invitation: UUID): Unit = {
    val left=java.time.Duration.between(clock.instant(),value.invitationEnd(invitation))
    if(!left.isNegative) clock.advance(FiniteDuration(left.toNanos,java.util.concurrent.TimeUnit.NANOSECONDS))
  }
  def now: Instant = clock.instant()
  def advance(duration: FiniteDuration): Unit = clock.advance(duration)
  def retry(job: UUID): Unit = value.retryJob(job)
  def retarget(owner: String,profile: String): Unit = value.retainTarget(owner,profile)
  def under(declared: Config): ContractStore = {
    val process=new MemoryStore(declared,clock,value)
    process.lifecycle.start(process.declaration(declared),_ => ())
    process
  }
  def register(declared: Config): Unit = value.register(IndexProfileCatalog.current(declared))
  def run(job: UUID): UUID = value.runOf(job)
  def continuations: Map[(UUID,UUID),(UUID,UUID)] = value.continuationRecords
  def spaceChanges: List[EmbeddingSpaceChange.Record] = value.spaceChangeRecords
  def queueRow(job: UUID): QueueRow = value.queueRow(job)
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit = value.locked(value.plant(job,change(value.queueRow(job))))
  def queue: QueueSnapshot = value.queueSnapshot
  def targetEpoch(owner: String,epoch: Long): Unit = value.setTargetEpoch(owner,epoch)
  def indexing(owner: String,allowed: Boolean,epoch: Long): Unit = value.setIndexing(owner,allowed,epoch)
  def chooseIndexing(owner: String,on: Boolean): Unit = accounts.write { unit =>
    import ponygirls.auth.{IndexingChoice,IndexingService}
    unit.accounts.indexing(IndexingService.Chronicle,config.indexingPolicy).setChoice(owner,if(on) IndexingChoice.Enable else IndexingChoice.Disable)
    ()
  }
  def uploads(config: Config,policy: UploadPolicy): UploadStore = storage.uploadsFor(config,policy)
  def uploadRecord(upload: UUID): Option[UploadRecord] = value.uploadRecord(upload)
  def stagedMessages(upload: UUID): Int = value.stagedMessages(upload)
  def liveUploads(owner: String): Int = value.liveUploads(owner)
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = {
    val reached=new java.util.concurrent.CountDownLatch(1); val release=new java.util.concurrent.CountDownLatch(1)
    // Inside the archive's monitor: the unit is in flight until the case lets it go.
    value.holdAt(point,() => { reached.countDown(); if(!release.await(6*UploadHooks.patience.toSeconds,java.util.concurrent.TimeUnit.SECONDS)) throw DomainError("test",s"the unit held at $point was never let go") })
    val (_,task)=UploadHooks.started("memory-store-held")(unit)
    try {
      Check(UploadHooks.await(reached.getCount==0L || task.isDone) && reached.getCount==0L,"test",s"the unit ended without reaching $point")
      meanwhile
    } finally release.countDown()
    UploadHooks.outcome(task)
  }
  def arriving[A](unit: => A): Arrival[A] = {
    val (thread,task)=UploadHooks.started("memory-store-arriving")(unit)
    def waiting: Boolean = value.waitingForLock(thread)
    Check(UploadHooks.await(waiting || task.isDone) && waiting,"test","the arriving unit does not wait for the unit in flight")
    new Arrival(task)
  }
  def passLease(upload: UUID): Unit = {
    val end=value.leaseEnd(upload).getOrElse(throw DomainError("test","no such upload attempt"))
    val left=java.time.Duration.between(clock.instant(),end)
    if(!left.isNegative) clock.advance(scala.concurrent.duration.Duration.fromNanos(left.toNanos))
  }
  def enable(user: String): Unit = value.setEnabled(user,true)
  def retryFailed(owner: String): Long = value.retryFailed(owner)
  def purge(id: UUID): Unit = value.purge(id)
  def failing(fault: StoreFault): FaultNames = { value.failing(fault); FaultNames(classOf[MemoryFault].getName,None) }
  def retire(generation: UUID): Unit = value.retireGeneration(generation)
  def leftover(generation: UUID)(body: => Unit): Unit = value.leftover(generation)(body)
  def headSnapshot(reader: String,id: UUID): IngestRequest = value.headSnapshot(reader,id)
  def ingestLegacy(owner: String,request: IngestRequest): IngestReceipt = value.ingestLegacy(owner,request)
  def raw(reader: String,id: UUID,revision: Int): RawResult = value.raw(reader,id,Some(revision))
  def raws(windowBytes: Int): RawStore = storage.rawsWithWindow(windowBytes)
  def messagesWithin(reader: String,id: UUID,offset: Int,limit: Int,view: ContentView,pageBytes: Long): MessagesResult = value.messagesWithin(reader,id,offset,limit,Some(view),ReadBudget.unrestricted,pageBytes)
  def job(id: UUID): JobRecord = value.jobRecord(id)
  def ledger(job: UUID,window: Int): List[LedgerRecord] = value.ledgerRecords(job,window)
  def partials(job: UUID): List[PartialRecord] = value.partialRecords(job)
  def chainMarkers(job: UUID): List[Option[UUID]] = value.chainMarkers(job)
  def written(job: UUID): List[String] = value.writtenOf(job)
  def failureStage(job: UUID): Option[IndexingStage] = value.failureStage(job)
  def acceptedParts(job: UUID,stage: IndexingStage): Int = value.acceptedParts(job,stage)
  def references(job: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = value.referenceRecords(job)
  def references(job: UUID,run: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = value.referenceRecords(job,run)
  def staged(job: UUID): Option[UUID] = value.stagedGeneration(job)
  def resumeHint(job: UUID): Option[String] = value.resumeHint(job)
  def evidence(job: UUID): WorkerEvidence = value.workerEvidence(job)
}
object MemoryStore {
  def withPlacement(config: Config,form: SpaceForm,placement: chronicle.storage.memory.MemoryFilePlacement.Selection): (MemoryStore,DummyArchive) = {
    val clock=new StoreClock(start)
    val archive=new DummyArchive(config,IndexProfileCatalog.current(config),clock,form,placement)
    (new MemoryStore(config,clock,archive),archive)
  }
  /** Where an in-memory store's clock starts: an instant of its own, so that no case reads it as this process's time, and
    * one after every time the suites plant as a past one (since when a job waits), as PostgreSQL's clock is. */
  val start: Instant = Instant.parse("2030-01-01T00:00:00Z")
}
