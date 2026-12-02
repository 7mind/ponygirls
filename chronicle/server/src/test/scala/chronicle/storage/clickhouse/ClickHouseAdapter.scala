package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock, Instant}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Engines, OwnedServer, RecordingWire, TestDatabase, WireRequest}
import scala.concurrent.duration.FiniteDuration

/** A database of its own on the ClickHouse server the runner owns (`nix/tests/with-owned-clickhouse.py`, started by
  * `chronicle/scripts/test-clickhouse.sh`), for one case, with the engines the case opens over it; all are closed and the
  * database is removed when the case ends. Without the runner's server a case fails here: it never skips. */
final class ClickHouseFixture extends AutoCloseable {
  val db = new TestDatabase(OwnedServer.required)
  private val releases = new java.util.concurrent.ConcurrentLinkedDeque[cats.effect.IO[Unit]]
  private def opened[A](resource: cats.effect.Resource[cats.effect.IO, A]): A = {
    val (value, release) = resource.allocated.unsafeRunSync()
    releases.push(release)
    value
  }
  /** An engine over the database: a writer of its own, as a process is. It makes no table. */
  def engine(): ClickHouseEngine = opened(ClickHouseEngine.resource(Engines.config(db, Engines.Units)))
  /** An engine whose statements are recorded; opening it makes the engine's two tables, which records two statements. */
  def recorded(): (ClickHouseEngine, RecordingWire) = {
    val wire = new RecordingWire(db.wire())
    opened(Engines.over(db, Engines.Units, wire)) -> wire
  }
  def storage(engine: ClickHouseEngine): ClickHouseStorage = new ClickHouseStorage(engine, global)
  /** A storage over an engine of its own. */
  def storage(): ClickHouseStorage = storage(engine())
  def close(): Unit = try while (!releases.isEmpty) releases.pop().unsafeRunSync() finally db.close()
}
object ClickHouseFixture {
  def apply[A](work: ClickHouseFixture => A): A = { val fixture = new ClickHouseFixture; try work(fixture) finally fixture.close() }

  /** What a statement of the engine is, by its text and its parameters: the names the cases of a unit's cost use. */
  def named(request: WireRequest): String = {
    val parameters = request.query.toMap
    val text = parameters.getOrElse("query", new String(request.body, UTF_8))
    def count(prefix: String): Int = parameters.keysIterator.count(_.startsWith(prefix))
    if (text.startsWith("CREATE TABLE IF NOT EXISTS ")) "create " + text.stripPrefix("CREATE TABLE IF NOT EXISTS ").takeWhile(char => char.isLetterOrDigit || char == '_')
    else if (text.startsWith("INSERT INTO incarnation")) "registration"
    else if (text.startsWith("SELECT ifNull((SELECT seq FROM control")) "opening read"
    else if (text == "INSERT INTO control FORMAT JSONEachRow") "block"
    else if (text.startsWith("SELECT groupArray(commit_id)")) "read-back"
    else if (text.startsWith("SELECT arrayMap(link -> link.1, links) AS slots")) "chain page"
    else if (parameters.contains("param_kind") && parameters.contains("param_key")) s"key of ${parameters("param_kind")}"
    else if (parameters.contains("param_kind") && parameters.contains("param_limit")) s"range of ${parameters("param_kind")}"
    else if (count("param_k") + count("param_r") > 0) "several reads"
    else text.take(60)
  }
}

/** Chronicle's storage on ClickHouse as the contract suites' third backend: [[ClickHouseStorage]] over an engine of
  * its own, in a database of its own for each case, started with the case's configuration as the other backends'
  * stores are. It has the parts of the archive that the storage has built ([[parts]]): a contract case that needs
  * another is no case of this backend, and a member of [[ClickHouseStore]] for a part that is not built raises
  * [[NotBuilt]]. */
object ClickHouseAdapter extends StoreAdapter {
  /** None beside the start, the users and the epochs, which every store has (slice A0). */
  override val parts: Set[StorePart] = Set.empty
  def store(config: Config)(run: ContractStore => Unit): Unit = ClickHouseFixture { fixture =>
    val store = new ClickHouseStore(config, fixture.storage())
    store.lifecycle.start(store.declaration(config), _ => ())
    run(store)
  }
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = throw new NotBuilt("ActivityIndex", "A4a")
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = throw new NotBuilt("ExpressionHintStore", "A4a")
}

/** One started store for one case. What a case arranges or observes beside the ports is read and written through the
  * storage's own units and building blocks, in this file and not in the suites. */
final class ClickHouseStore(val config: Config, val storage: ClickHouseStorage) extends ContractStore {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
  val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
  val epochs: AccessEpochs = storage
  val lifecycle: ArchiveLifecycle = storage
  def declaration(declared: Config): ArchiveDeclaration = ArchiveDeclaration.of(declared, IndexProfileCatalog.current(declared))
  /** The store's clock: the server's, as a unit reads it with its head. */
  def now: Instant = Instant.ofEpochMilli(storage.reading(_.stamp))
  /** The users as owners, each with its target, at one head. The store keeps no job yet, and no owner has made an
    * indexing choice: the account plane is not built, so every owner's indexing is the configuration's default. */
  def queue: QueueSnapshot = storage.reading { view =>
    val targets = Users.rest(view, TargetRow.kind, view.range(TargetRow.kind.page()(None, Users.PageRows))).map(TargetRow.value).toMap
    val owners = Users.all(view).flatMap(user => targets.get(user.id).map(target =>
      user.id -> QueueSnapshot.Owner(user.id, user.enabled, target.profile, target.epoch, config.indexingPolicy.defaultEnabled, 0L)))
    QueueSnapshot(Instant.ofEpochMilli(view.stamp), Nil, owners.toMap)
  }
  def disable(user: String): Unit = storage.writing(Users.enable(_, user, false))
  def enable(user: String): Unit = storage.writing(Users.enable(_, user, true))

  // Content (slice A1).
  def archive: SessionArchive & SessionReads = later("SessionArchive", "A1")
  def opened(): SessionArchive = later("SessionArchive", "A1")
  def headSnapshot(reader: String, id: UUID): IngestRequest = later("SessionArchive", "A1")
  def ingestLegacy(owner: String, request: IngestRequest): IngestReceipt = later("SessionArchive", "A1")
  def raw(reader: String, id: UUID, revision: Int): RawResult = later("RawStore", "A6")
  def messagesWithin(reader: String, id: UUID, offset: Int, limit: Int, view: ContentView, pageBytes: Long): MessagesResult = later("SessionReads", "A1")
  def leftBehind(source: UUID): Int = later("SessionArchive", "A1")
  // Jobs (A2).
  def queueRow(job: UUID): QueueRow = later("JobClaims", "A2")
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit = later("JobClaims", "A2")
  def job(id: UUID): JobRecord = later("JobClaims", "A2")
  def ledger(job: UUID, window: Int): List[LedgerRecord] = later("the annotation ledger", "A2")
  def partials(job: UUID): List[PartialRecord] = later("the annotation ledger", "A2")
  def chainMarkers(job: UUID): List[Option[UUID]] = later("the annotation ledger", "A2")
  def written(job: UUID): List[String] = later("JobClaims", "A2")
  def failureStage(job: UUID): Option[IndexingStage] = later("JobClaims", "A2")
  def acceptedParts(job: UUID, stage: IndexingStage): Int = later("IndexCheckpoints", "A2")
  def references(job: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = later("IndexCheckpoints", "A2")
  def evidence(job: UUID): WorkerEvidence = later("JobClaims", "A2")
  def advance(duration: FiniteDuration): Unit = later("the store's leases and holds", "A2")
  def failing(fault: StoreFault): FaultNames = later("a failing store under the ports", "A2")
  def targetEpoch(owner: String, epoch: Long): Unit = later("OwnerTargets", "A2")
  def retarget(owner: String, profile: String): Unit = later("OwnerTargets", "A2")
  // Publications (A3).
  def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit = later("publications", "A3")
  def maintenance: StorageMaintenance = later("StorageMaintenance", "A3")
  def retirements: Int = later("retirement", "A3")
  def retire(generation: UUID): Unit = later("retirement", "A3")
  def leftover(generation: UUID)(body: => Unit): Unit = later("generations", "A3")
  def staged(job: UUID): Option[UUID] = later("publications", "A3")
  def resumeHint(job: UUID): Option[String] = later("publications", "A3")
  // Search, Activity and collectors (A4a, A4b).
  def search: SearchIndex = later("SearchIndex", "A4b")
  def archiveIndex: ArchiveIndex = later("ArchiveIndex", "A4b")
  def searchRows: SearchRows = later("SearchIndex", "A4b")
  def collectors: CollectorProgressStore = later("CollectorProgressStore", "A4a")
  def activity(view: ActivityClaimOrderView, clock: Clock): ActivityIndex = later("ActivityIndex", "A4a")
  def activityOf(catalog: IndexProfileCatalog)(run: ((ActivityClaimOrderView, Clock) => ActivityIndex) => Unit): Unit = later("ActivityIndex", "A4a")
  // The account plane and the owner's mutations (A5).
  def reindex: OwnerReindex = later("OwnerReindex", "A5")
  def share(owner: String, reader: String): Unit = later("groups and their members", "A5")
  def revokeSharing(owner: String, reader: String): Unit = later("groups and their members", "A5")
  def indexing(owner: String, allowed: Boolean, epoch: Long): Unit = later("the owners' indexing preferences", "A5")
  def chooseIndexing(owner: String, on: Boolean): Unit = later("the owners' indexing preferences", "A5")
  def retry(job: UUID): Unit = later("OwnerMutations", "A5")
  def retryFailed(owner: String): Long = later("OwnerMutations", "A5")
  def purge(id: UUID): Unit = later("OwnerMutations", "A5")
  // Uploads (A6).
  def uploads(config: Config, policy: UploadPolicy): UploadStore = later("UploadStore", "A6")
  def uploadRecord(upload: UUID): Option[UploadRecord] = later("UploadStore", "A6")
  def stagedMessages(upload: UUID): Int = later("UploadStore", "A6")
  def liveUploads(owner: String): Int = later("UploadStore", "A6")
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = later("UploadStore", "A6")
  def arriving[A](unit: => A): Arrival[A] = later("UploadStore", "A6")
  def passLease(upload: UUID): Unit = later("UploadStore", "A6")
}
