package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock, Instant}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, FaultProxy, OwnedServer, ReadView, RecordingWire, SnapshotQuery, TestDatabase, UnitLimits, Wire, WireAnswer, WireRequest}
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
  def engine(): ClickHouseEngine = engine(Engines.Units)
  /** The same with these bounds of a unit in the place of production's. */
  def engine(units: UnitLimits): ClickHouseEngine = opened(ClickHouseEngine.resource(Engines.config(db, units)))
  /** An engine whose statements are recorded; opening it makes the engine's two tables, which records two statements. */
  def recorded(): (ClickHouseEngine, RecordingWire) = {
    val wire = new RecordingWire(db.wire())
    opened(Engines.over(db, Engines.Units, wire)) -> wire
  }
  /** An engine whose statements are recorded with the bytes the server answered each. */
  def answered(): (ClickHouseEngine, AnsweredWire) = {
    val wire = new AnsweredWire(db.wire())
    opened(Engines.over(db, Engines.Units, wire)) -> wire
  }
  /** An engine opened with the suites' configuration as `change` made it, with the limits of a storage on that engine. */
  def configured(change: EngineConfig => EngineConfig): (ClickHouseEngine, StorageLimits) = {
    val config = change(Engines.config(db, Engines.Units))
    // The limits first: a configuration that a storage has no limits on opens no engine.
    val limits = StorageLimits.of(config)
    opened(ClickHouseEngine.resource(config)) -> limits
  }
  /** The limits of a storage on an engine of the suites' configuration, stated from that configuration as a wiring
    * states them: every engine this fixture opens has its answer bound and its bounds of a statement, which are
    * production's, but one that [[configured]] opened with others. */
  val limits: StorageLimits = StorageLimits.of(Engines.config(db, Engines.Units))
  /** A storage over `engine`, an engine of the suites' configuration, as a server configured with `config` has it. */
  def storage(engine: ClickHouseEngine, config: Config): ClickHouseStorage = storage(engine, config, limits)
  /** The same with these limits: another bound of the ports', or the limits of an engine of another configuration. */
  def storage(engine: ClickHouseEngine, config: Config, limits: StorageLimits): ClickHouseStorage = new ClickHouseStorage(engine, config, IndexProfileCatalog.current(config), global, limits)
  def storage(engine: ClickHouseEngine): ClickHouseStorage = storage(engine, ClickHouseFixture.config)
  /** A storage over an engine of its own. */
  def storage(): ClickHouseStorage = storage(engine())
  /** An engine whose statements pass through a proxy, which a case arms with the faults it wants; opening it makes the
    * engine's two tables. */
  def proxied(units: UnitLimits = Engines.Units): (ClickHouseEngine, FaultProxy) = {
    val proxy = new FaultProxy(db.server.uri)
    releases.push(cats.effect.IO(proxy.close()))
    opened(Engines.over(db, units, db.wire(proxy.uri))) -> proxy
  }
  def close(): Unit = try while (!releases.isEmpty) releases.pop().unsafeRunSync() finally db.close()
}
/** The real wire, with a record of what the server answered: each statement by its name ([[ClickHouseFixture.named]])
  * with the bytes of its answer's body, in the order of the answers. */
final class AnsweredWire(inner: Wire) extends Wire {
  private val record = new java.util.concurrent.CopyOnWriteArrayList[(String, Long)]
  def answers: List[(String, Long)] = { import scala.jdk.CollectionConverters.*; record.asScala.toList }
  def send(request: WireRequest): WireAnswer = {
    val answer = inner.send(request)
    record.add(ClickHouseFixture.named(request) -> answer.body.length.toLong)
    answer
  }
}
object ClickHouseFixture {
  def apply[A](work: ClickHouseFixture => A): A = { val fixture = new ClickHouseFixture; try work(fixture) finally fixture.close() }
  /** The suites' configuration, for a storage whose case gives none. */
  lazy val config: Config = Fixtures.config()

  /** What a statement of the engine is, by its text and its parameters: the names the cases of a unit's cost use. */
  /** The text of a statement as it was sent. */
  def text(request: WireRequest): String = request.query.toMap.getOrElse("query", new String(request.body, UTF_8))
  def named(request: WireRequest): String = {
    val parameters = request.query.toMap
    val text = this.text(request)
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
    else if (text.startsWith("INSERT INTO ch_")) "staged " + text.stripPrefix("INSERT INTO ").takeWhile(char => char.isLetterOrDigit || char == '_')
    else if (text.startsWith("WITH ")) statement(text)
    else text.take(60)
  }
  /** A statement of the storage's own: what it selects, and of which tables. */
  private def statement(text: String): String = {
    val select = text.indexOf(") SELECT ")
    val selected = if (select < 0) text else text.substring(select + 2)
    val what = if (selected.startsWith("SELECT body FROM jobs WHERE n1 IN")) "unfinished jobs" else if (selected.contains("base64Encode(substring(value")) "a window of a value"
      else if (selected.startsWith("SELECT ordinal, value ")) "values"
      else if (selected.contains("toUInt64(cost)")) "costs" else if (selected.contains("message_id = ")) "locate" else if (selected.contains("n2 AS described")) "cost of a description"
      else if (selected.contains("s2 AS segments")) "extent of a revision"
      else if (selected.contains("FROM jobs")) (if (selected.contains("key, body AS body")) "jobs" else "costs of jobs") else selected.take(40)
    s"statement: $what"
  }
}

/** Chronicle's storage on ClickHouse as the contract suites' third backend: [[ClickHouseStorage]] over an engine of
  * its own, in a database of its own for each case, started with the case's configuration as the other backends'
  * stores are. It has the parts of the archive that the storage has built ([[parts]]): a contract case that needs
  * another is no case of this backend, and a member of [[ClickHouseStore]] for a part that is not built raises
  * [[NotBuilt]]. */
object ClickHouseAdapter extends StoreAdapter {
  /** Beside the start, the users and the epochs, which every store has (slice A0): sources and their revisions, with
    * the reads of a session's description and messages and the status page (slice A1). */
  override val parts: Set[StorePart] = Set(StorePart.Content)
  def store(config: Config)(run: ContractStore => Unit): Unit = ClickHouseFixture { fixture =>
    val store = new ClickHouseStore(config, fixture.storage(fixture.engine(), config), () => fixture.storage(fixture.engine(), config))
    store.lifecycle.start(store.declaration(config), _ => ())
    run(store)
  }
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = throw new NotBuilt("ActivityIndex", "A4a")
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = throw new NotBuilt("ExpressionHintStore", "A4a")
  /** The bound of a case of a contract suite on this leg: 5 minutes (owner decision Q323: the bound of Chronicle's
    * contract suites is a value of the leg, munit's 30 s on the in-memory and the PostgreSQL leg as before, and on this
    * leg Q265's and Q297's value). munit fails a case that outlasts its bound and reports it when the case's body ends.
    *
    * The measurement (slice A1's runs of this leg's lane, chronicle/scripts/test-clickhouse.sh, each on a server it
    * owned): `SessionReadsContract`, "while revisions and sessions arrive every answer is of one state" (60 ingests
    * beside 200 reads), under munit's default of 30 s took 25.8 s here (the first lane run, load about 60), 8.0 s,
    * 22.5 s (load 64 to 88), 8.2 s, 7.4 s, 9.9 s and 8.4 s, where PostgreSQL takes 0.6 to 1.0 s and the in-memory store
    * 0.01 to 0.05 s. It passed in every run, and it can exceed that bound on a loaded host. Its parts as a temporary
    * case (load 90 to 124): the 60 ingests alone 14.8 s, the 200 reads alone 12.8 s, both at once 20.1 s. */
  val LegBound: FiniteDuration = FiniteDuration(5, java.util.concurrent.TimeUnit.MINUTES)
  /** The larger of the suite's own bound and [[LegBound]]: a suite that declares a longer one keeps it. */
  override def caseBound(own: scala.concurrent.duration.Duration): scala.concurrent.duration.Duration = own.max(LegBound)
}

/** One started store for one case. What a case arranges or observes beside the ports is read and written through the
  * storage's own units and building blocks, in this file and not in the suites. */
final class ClickHouseStore(val config: Config, val storage: ClickHouseStorage, another: () => ClickHouseStorage) extends ContractStore {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
  val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
  val epochs: AccessEpochs = storage
  val lifecycle: ArchiveLifecycle = storage
  def declaration(declared: Config): ArchiveDeclaration = ArchiveDeclaration.of(declared, IndexProfileCatalog.current(declared))
  /** The store's clock: the server's, as a unit reads it with its head. */
  def now: Instant = Instant.ofEpochMilli(storage.reading(_.stamp))
  /** The jobs with their sources and the users as owners, each with its target, at one head. No owner has made an
    * indexing choice: the account plane is not built, so every owner's indexing is the configuration's default. */
  def queue: QueueSnapshot = storage.reading { view =>
    val targets = Users.rest(view, TargetRow.kind, view.range(TargetRow.kind.page()(None, Users.PageRows))).map(TargetRow.value).toMap
    val owners = Users.all(view).flatMap(user => targets.get(user.id).map(target =>
      user.id -> QueueSnapshot.Owner(user.id, user.enabled, target.profile, target.epoch, config.indexingPolicy.defaultEnabled, 0L)))
    val sources = Users.rest(view, SrcRow.kind, view.range(SrcRow.kind.page()(None, Users.PageRows))).map(SrcRow.value).map(source => source.id -> source).toMap
    val jobs = Users.rest(view, JobRows.kind, view.range(JobRows.kind.page()(None, Users.PageRows))).map(row => JobRows.value(JobRows.kind, row.body))
    def instant(milliseconds: Long): Instant = Instant.ofEpochMilli(milliseconds)
    QueueSnapshot(instant(view.stamp), jobs.toList.map { job =>
      val source = sources(job.source)
      QueueSnapshot.Row(ClaimRule.Job(job.id, job.source, job.revision, job.profile, job.state, job.attempts, job.until.map(instant), job.indexingEpoch, job.total,
        Some(instant(job.waitingSince)), Some(job.bulk)), source.owner, source.head, source.tombstone)
    }, owners.toMap)
  }
  def disable(user: String): Unit = storage.writing(Users.enable(_, user, false))
  def enable(user: String): Unit = storage.writing(Users.enable(_, user, true))

  // Content (slice A1).
  def archive: SessionArchive & SessionReads = storage
  /** A storage over an engine of its own on the same database, as a process started beside the first has one. */
  def opened(): SessionArchive = another()
  /** The head revision as it is stored, for a reader that may read the source: its envelope, its messages by the
    * storage's own pages and its raw files from the staged rows that its segments name, all in one unit. */
  def headSnapshot(reader: String, id: UUID): IngestRequest = storage.reading { view =>
    val (source, _) = Reads.source(view, reader, id)
    stored(view, source, Reads.revision(view, id, source.head))
  }
  private def stored(view: ReadView, source: StoredSource, revision: StoredRevision): IngestRequest = {
    val held = Content.Held(source.owner, revision)
    val messages = (0 until revision.messages by 1000).toList.flatMap(from => Content.values(view, held, Content.sizes(view, held, from, math.min(revision.messages, from + 1000))).map(Content.message))
    revision.request.copy(messages = messages, files = files(view, held, revision.files))
  }
  /** The raw files of a revision: the rows of `ch_raw` under the stages its segments name, each file's in the order
    * of their offsets, which must follow one another from 0 to the file's bytes. Whole files in one answer: a case's
    * read, where the raw port reads windows (slice A6). */
  private def files(view: ReadView, held: Content.Held, stored: List[StoredFile]): List[RawFile] = {
    val place = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Raw) + 1
    val rows = view.select(SnapshotQuery(s"SELECT toUInt32(file) AS file, toUInt64(byte_offset) AS offset, content FROM ${ChronicleTables.Raw.name} WHERE ${held.rows(place)} LIMIT 100000",
      List(held.table), held.parameters))(record => (record.whole("file").toInt, record.whole("offset"), record.text("content")))
    stored.zipWithIndex.map { (file, index) =>
      val segments = rows.filter(_._1 == index).sortBy(_._2)
      val offsets = segments.scanLeft(0L)((offset, segment) => offset + segment._3.getBytes(UTF_8).length)
      Check(segments.map(_._2) == offsets.init && offsets.last == file.bytes, "test", s"the raw rows of file $index do not follow one another to its ${file.bytes} bytes")
      RawFile(file.path, file.sha256, segments.map(_._3).mkString)
    }
  }
  def ingestLegacy(owner: String, request: IngestRequest): IngestReceipt = storage.ingest(owner, request, LegacyStart.judged(request))
  def raw(reader: String, id: UUID, revision: Int): RawResult = storage.reading { view =>
    val (source, _) = Reads.source(view, reader, id)
    Check(revision > 0, "invalid", "content revision must be positive")
    val stored = Reads.revision(view, id, revision)
    RawResult(files(view, Content.Held(source.owner, stored), stored.files), revision)
  }
  def messagesWithin(reader: String, id: UUID, offset: Int, limit: Int, view: ContentView, pageBytes: Long): MessagesResult =
    storage.messages(reader, id, offset, limit, Some(view), ReadBudget.unrestricted, pageBytes)
  def leftBehind(source: UUID): Int = later("the owner's purge", "A5")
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
