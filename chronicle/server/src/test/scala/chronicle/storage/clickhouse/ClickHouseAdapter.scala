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
  /** An engine whose statements pass through `wrap` of the database's wire, a wire of the case's own (one that changes
    * an answer); it makes the engine's two tables. */
  def over(wrap: Wire => Wire, units: UnitLimits = Engines.Units): ClickHouseEngine = opened(Engines.over(db, units, wrap(db.wire())))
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
  def storage(engine: ClickHouseEngine, config: Config, limits: StorageLimits): ClickHouseStorage = storage(engine, config, limits, UnitSeam.none)
  /** The same with a case's place around the units of a claimed job's operations. */
  def storage(engine: ClickHouseEngine, config: Config, limits: StorageLimits, seam: UnitSeam): ClickHouseStorage =
    new ClickHouseStorage(engine, config, IndexProfileCatalog.current(config), global, limits, seam)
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

  /** The engine's statement that follows each statement of the storage's own and each staged read. */
  val Floor = "floor"
  /** The engine's read of the server's clock for the stages of a staging call outside a unit, one for the call. */
  val Clock = "clock"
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
    // The engine's statement after a staged read and after a statement of the storage's own: the recorded floor
    // of collection against the unit's head. And the server's clock, read once for the stages of a staging call outside a unit.
    else if (text.startsWith("SELECT (SELECT throwIf(max(n1) > {head:UInt64}, {snapshot_collected:String})")) Floor
    else if (text.startsWith("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp")) Clock
    else if (text.startsWith("SELECT arrayMap(link -> link.1, links) AS slots")) "chain page"
    else if (parameters.contains("param_kind") && parameters.contains("param_key")) s"key of ${parameters("param_kind")}"
    else if (parameters.contains("param_kind") && parameters.contains("param_limit")) s"range of ${parameters("param_kind")}"
    else if (count("param_k") + count("param_r") > 0) "several reads"
    else if (text.startsWith("INSERT INTO ch_")) "staged " + text.stripPrefix("INSERT INTO ").takeWhile(char => char.isLetterOrDigit || char == '_')
    else if (text.startsWith("SELECT ordinal, ") && text.contains(" FROM ch_")) "stage of " + text.substring(text.indexOf(" FROM ch_") + 6).takeWhile(char => char.isLetterOrDigit || char == '_')
    else if (text.startsWith("WITH ")) statement(text)
    else text.take(60)
  }
  /** A statement of the storage's own: what it selects, and of which tables. */
  private def statement(text: String): String = {
    val select = text.indexOf(") SELECT ")
    val selected = if (select < 0) text else text.substring(select + 2)
    // What a generation holds (`Generations`): by the staged table and by what is selected of its rows.
    def held: Option[String] = Option.when(selected.contains(" AS r ALL INNER JOIN (SELECT p.s1 AS stage")) {
      val table = selected.substring(selected.indexOf(" FROM ch_") + 6).takeWhile(char => char.isLetterOrDigit || char == '_')
      if (table.startsWith("ch_vectors")) "vectors of pieces" else if (table == "ch_spans") "spans of a passage" else if (table == "ch_passages") (if (selected.contains("r.passage_id = ")) "a passage by its id" else "passages")
      else if (table == "ch_pieces") (if (selected.contains("toUInt64(r.cost)")) "costs of chunks" else if (selected.contains("r.link AS link")) "pieces" else "chunks") else table
    }
    // The statements of the search index (`SearchStatements`), and what a publication reads for it.
    def search: Option[String] =
      if (selected.contains("JSONExtract(r.value, 'tags', 'Array(String)') AS tags")) Some("tags of pieces")
      else if (selected.startsWith("SELECT p.s1 AS stage, p.s2 AS vectors, greatest(")) Some("runs of pieces")
      else if (selected.contains(" AS named, ") && selected.contains("SELECT named AS ids")) Some(if (selected.contains("FROM heads") || selected.contains("FROM producers")) "sessions of a scope" else "facts of the corpus")
      else if (selected.contains("{wanted:Array(Float32)}")) Some(if (selected.contains(" AS lexical")) "hybrid search" else if (selected.contains(" AS ordered")) "hybrid search without words" else "semantic search")
      else if (selected.contains(" AS matched,") && selected.contains(" AS page,")) Some("lexical search")
      else if (selected.contains("SELECT source, toUInt64(ordinal) AS ordinal, value FROM ch_pieces")) Some("chunks of hits")
      else if (selected.contains(" AS tagged")) Some("facets")
      else if (selected.contains(" AS listed")) Some("tag page")
      else if (selected.contains(" AS fitting")) Some("published tags")
      else None
    val what = if (search.nonEmpty) search.get else if (held.nonEmpty) held.get else if (selected.contains(" FROM segs WHERE n2 = ")) "open segments" else if (selected.contains(" FROM revs WHERE position(")) "extents of revisions"
      else if (selected.contains(" FROM vers WHERE ")) "runs of the lineage's versions" else if (selected.contains(" FROM parts WHERE s2 != ''")) "parts that name vectors"
      else if (selected.startsWith("SELECT count() AS collectors FROM c")) "collectors of an owner" else if (selected.contains("count() OVER () AS seen")) "a page of rows" else if (selected.contains("position(fold, {needle:String})")) "find" else if (selected.startsWith("SELECT ordinal, message_id FROM ch_messages WHERE")) "ids of a page"
      else if (selected.contains(" AS valid, ")) "the anchor's message" else if (selected.contains(" AS remaining ")) "messages beside the anchor"
      else if (selected.contains(" AS excerpt FROM ")) (if (selected.contains(" AS cost FROM (")) "costs of excerpts" else "excerpts")
      else if (selected.startsWith("SELECT body FROM jobs WHERE n1 IN")) "unfinished jobs" else if (selected.contains(" FROM q WHERE n1 = 1")) "candidates"
      else if (selected.contains("base64Encode(substring(value")) "a window of a value"
      else if (selected.startsWith("SELECT ordinal, value ")) "values"
      else if (selected.contains("toUInt64(cost)")) "costs" else if (selected.contains("message_id = ")) "locate" else if (selected.contains("n2 AS described")) "cost of a description"
      else if (selected.contains("s2 AS segments")) "extent of a revision"
      else if (selected.contains("FROM jobs")) (if (selected.contains("key, body AS body")) "jobs" else "costs of jobs") else selected.take(40)
    s"statement: $what"
  }
}

/** What the double of a failing store reports as the origin of a failure it raised. */
final class ClickHouseStoreFault(operation: StoreOperation) extends RuntimeException(s"the ClickHouse store's double failed $operation")
/** A view of a unit that counts what the unit writes: how a double tells whether an operation's unit took anything. */
final class CountingView(inner: ponygirls.clickhouse.WriteView) extends ponygirls.clickhouse.WriteView {
  var changes = 0
  def unitLimits: ponygirls.clickhouse.UnitLimits = inner.unitLimits
  def maxAnswerBytes: Long = inner.maxAnswerBytes
  def head: Long = inner.head
  def stamp: Long = inner.stamp
  def get(kind: String, key: String): Option[ponygirls.clickhouse.Row] = inner.get(kind, key)
  def range(range: ponygirls.clickhouse.KeyRange): Vector[ponygirls.clickhouse.Row] = inner.range(range)
  def getAll(keys: Seq[(String, String)], ranges: Seq[ponygirls.clickhouse.KeyRange]): ponygirls.clickhouse.Found = inner.getAll(keys, ranges)
  def staged(table: ponygirls.clickhouse.StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[ponygirls.clickhouse.StagedRow] =
    inner.staged(table, namespace, source, stage, from, limit)
  def select[A](query: SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] = inner.select(query)(decode)
  def put(row: ponygirls.clickhouse.Row): Unit = { changes += 1; inner.put(row) }
  def delete(kind: String, key: String): Unit = { changes += 1; inner.delete(kind, key) }
  def relyOnLease(until: Long): Unit = inner.relyOnLease(until)
  def record(stage: ponygirls.clickhouse.Stage): String = inner.record(stage)
  def staging: ponygirls.clickhouse.Staging = inner.staging
  def attempt[A](work: => A): A = inner.attempt(work)
}
/** The faults a case asks of its ClickHouse store (ContractStore.failing): the double raises the class, as the
  * in-memory store's does, around the storage's own unit of the operation ([[UnitSeam]]). The next `times` units of
  * the operation that take something fail with a storage failure of the fault's class: a refused one inside the
  * unit, before its block, so that nothing of it exists; a lost one once the unit has committed. A unit that writes
  * nothing fails nothing, and a claim's unit only when it took a job, as in memory. The class is the case's: the
  * engine's own failures and how the storage classifies them are ClickHouseJobsTest's and ClickHouseIngestTest's. */
final class StoreFaults extends UnitSeam {
  private var armed = Option.empty[StoreFault]
  private var left = 0
  /** The operations whose unit has committed and whose caller is still to be told that it failed. */
  private val lost = new java.util.concurrent.ConcurrentLinkedQueue[(String, StoreFault)]
  def arm(fault: StoreFault): Unit = synchronized { armed = Some(fault); left = fault.times }
  private def name(operation: StoreOperation): Option[String] = operation match {
    case StoreOperation.Claim => Some(Units.Claim)
    case StoreOperation.Fail => Some(Units.Fail)
    case StoreOperation.ReserveAnnotation => Some(Units.ReserveAnnotation)
    case StoreOperation.RejectAnnotation => Some(Units.RejectAnnotation)
    case StoreOperation.HoldTransient => Some(Units.HoldTransient)
    case StoreOperation.HoldProvider => Some(Units.HoldProvider)
    case _ => None
  }
  private def failure(fault: StoreFault): StorageFailure = StorageFailure(fault.failureClass, None, new ClickHouseStoreFault(fault.operation))
  /** The armed fault of the operation `unit`, taken: one failure fewer is left. */
  private def taken(unit: String): Option[StoreFault] = synchronized {
    armed.filter(fault => left > 0 && name(fault.operation).contains(unit)).map { fault => left -= 1; fault }
  }
  def unit[A](unit: String, work: ponygirls.clickhouse.WriteView => A): ponygirls.clickhouse.WriteView => A = view => {
    val counted = new CountingView(view)
    val result = work(counted)
    val took = result match { case claimed: Option[?] if unit == Units.Claim => claimed.nonEmpty; case _ => counted.changes > 0 }
    if (took) taken(unit).foreach(fault => if (fault.effect == FaultEffect.Refused) throw failure(fault) else { lost.add(unit -> fault); () })
    result
  }
  /** The unit runs on a thread of the engine and its operation answers on its caller's: the lost fault is kept
    * between the two under the operation's name. */
  /** A part of a publication is refused whole, inside its record's unit: nothing of it exists. */
  override def part(part: StagedPart): Unit = {
    def named(operation: StoreOperation): Boolean = (operation, part) match {
      case (StoreOperation.StagePassages(ordinal), StagedPart.Passages(ordinals)) => ordinals(ordinal)
      case (StoreOperation.StagePieces(ordinal), StagedPart.Pieces(ordinals)) => ordinals(ordinal)
      case _ => false
    }
    synchronized(armed.filter(fault => left > 0 && named(fault.operation)).map { fault => left -= 1; fault }).foreach(fault => throw failure(fault))
  }
  def left(unit: String): Unit = {
    val entries = lost.iterator
    var found = Option.empty[(String, StoreFault)]
    while (found.isEmpty && entries.hasNext) { val entry = entries.next(); if (entry._1 == unit && lost.remove(entry)) found = Some(entry) }
    found.foreach(entry => throw failure(entry._2))
  }
}

/** Chronicle's storage on ClickHouse as the contract suites' third backend: [[ClickHouseStorage]] over an engine of
  * its own, in a database of its own for each case, started with the case's configuration as the other backends'
  * stores are. It has the parts of the archive that the storage has built ([[parts]]): a contract case that needs
  * another is no case of this backend, and a member of [[ClickHouseStore]] for a part that is not built raises
  * [[NotBuilt]]. */
object ClickHouseAdapter extends StoreAdapter {
  /** Beside the start, the users and the epochs, which every store has (slice A0): sources and their revisions, with
    * the reads of a session's description and messages and the status page (slice A1); jobs, with their claims in
    * both orders, the operations of a claim, the failure records and holds, the annotation ledger and the accepted
    * work of a run (slice A2); publications, the generations a read selects, retirement and the maintenance over
    * them (slice A3); Find within a session and the context of a message (slice A4a); the search index with
    * what it keeps of a published generation (slice A4b-1). Not yet: the archive index (A4b-2), the account plane
    * (A5), uploads (A6), the removal of the embedding parts of ended runs (StorePart.PartRetirement) and what a
    * store does where a second embedding space of an annotation identity is registered (StorePart.SecondSpace,
    * slice A3-4: this storage refuses the read of a window's decision there). And in no slice: the stored form of
    * a space's vectors (StorePart.StoredForm): this storage keeps a vector for each piece, and the specification of
    * the forms builds nothing here (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24). */
  override val parts: Set[StorePart] = Set(StorePart.Content, StorePart.Jobs, StorePart.Publications, StorePart.Find, StorePart.Context, StorePart.Search)
  /** A piece is found by a search when a published generation holds it: a publication has no last phase here. */
  override val lastPhase: Boolean = false
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = ClickHouseFixture { fixture =>
    val storage=fixture.storage(fixture.recorded()._1,config)
    run(storage,storage)
  }

  def store(config: Config)(run: ContractStore => Unit): Unit = ClickHouseFixture { fixture =>
    // The fault a case asks of its store is raised in every archive opened on it afterwards: one seam for all of them.
    val faults = new StoreFaults
    def opened(): ClickHouseStorage = fixture.storage(fixture.engine(), config, fixture.limits, faults)
    // Another deployment on the store: a storage of another catalog over the same database, which no start of its own
    // prepared (ContractStore.activityOf).
    val store = new ClickHouseStore(config, opened(), () => opened(), faults, catalog => new ClickHouseStorage(fixture.engine(), config, catalog, global, fixture.limits, faults))
    store.lifecycle.start(store.declaration(config), _ => ())
    run(store)
  }
  /** Activity over a store that holds what `seed` plants: its heads, each a source with a row for every revision up
    * to its head (a tombstoned one is not listed under its owner, as a purge leaves it), its jobs as their rows keep
    * them, its collectors' reports; the users of the configuration, the seed's disabled ones disabled. The index
    * observes at the seed's instant. */
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val storage = fixture.storage(fixture.engine(), config, fixture.limits)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    seed.disabled.foreach(user => storage.writing(Users.enable(_, user, false)))
    storage.writing { view =>
      seed.heads.foreach { head =>
        val epoch = UUID.randomUUID()
        (1 to head.revision).foreach { revision =>
          val request = Fixtures.snapshot().copy(source = ActivityTestData.source(head, revision), metadata = ActivityTestData.metadata(head, revision), completion = Completion.Quiescent, redacted = false,
            messages = Nil, files = Nil)
          view.put(RevRow.row(StoredRevision(head.id, revision, UUID.randomUUID(), epoch, 0, 0, 0, 0L, 0L, Nil, "0" * 64, None, None, RevRow.described(request), chronicle.Wire.parse(EpochWriter.envelope(request)))))
        }
        view.put(SrcRow.row(StoredSource(head.id, head.owner, s"seed-${head.id}", head.revision, epoch, None, head.tombstone)))
        if (!head.tombstone) view.put(SrcByRow.row(HeadDescription(head.owner, head.id, head.revision, 0, ActivityTestData.activity(head, head.revision).map(_.toString), "")))
      }
    }
    seed.jobs.grouped(200).foreach(jobs => storage.writing { view =>
      jobs.foreach(job => seed.heads.find(_.id == job.info.sessionId).foreach { head =>
        JobRows.put(view, StoredJob(job.info.id, job.info.sessionId, head.owner, job.info.revision, job.profile, job.info.state, 1L, UUID.randomUUID(), job.info.attempts, job.lease.map(_.toEpochMilli),
          job.info.error, job.info.failureStage.map(_.toString), job.info.completedWindows, job.info.totalWindows, 0L, 0L, None, None, 0))
      })
    })
    storage.writing(view => seed.reports.foreach(report => view.put(CollectorRow.row(StoredReport(report.owner, report.value, report.received)))))
    run(new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), Clock.fixed(seed.observedAt, java.time.ZoneOffset.UTC)))
  }
  /** The hints of an expression over a store that holds what `seed` plants of what this storage has: its heads with
    * every revision's description and time (a tombstoned one is not listed under its owner), its jobs with their
    * reasons, its collectors' reports, every user of the seed with the seed's target profile, the disabled ones disabled; and
    * for a head with published tags a published generation of its first revision with the rows a switch writes for
    * search (slice A4b-1). Not planted: what is shared (groups, slice A5); the cases that assert it are registered
    * with that part. The index observes at the seed's instant. */
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val storage = fixture.storage(fixture.engine(), config, fixture.limits)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val clock = Clock.fixed(HintTestData.now, java.time.ZoneOffset.UTC)
    def revision(view: ponygirls.clickhouse.WriteView, head: UUID, epoch: UUID, of: HintTestData.Revision): Unit = {
      val request = Fixtures.snapshot().copy(source = of.source, metadata = of.metadata, completion = Completion.Quiescent, redacted = false, messages = Nil, files = Nil)
      view.put(RevRow.row(StoredRevision(head, of.number, UUID.randomUUID(), epoch, 0, 0, 0, 0L, 0L, Nil, "0" * 64, None, Some(of.time), RevRow.described(request), chronicle.Wire.parse(EpochWriter.envelope(request)))))
    }
    def reported(view: ponygirls.clickhouse.WriteView, owner: String, collector: String, received: Instant): Unit = view.put(CollectorRow.row(StoredReport(owner,
      CollectorProgressUpdate(collector, 1L, UUID.randomUUID(), CollectorPhase.Uploading, received.toString, CollectorCounters(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0L), 0L, 0L, None, None), received)))
    val epochs = seed.heads.map(head => head.id -> UUID.randomUUID()).toMap
    // What each head with published tags has published: a generation of its first revision, version 0 of a lineage of its own.
    val planted = seed.heads.filter(_.publishedTags.nonEmpty).map { head => val generation = UUID.randomUUID(); head.id -> PublishedGeneration(generation, 1, generation, 0) }.toMap
    storage.writing { view =>
      // The seed's users that the configuration does not declare are users of the store all the same, enabled.
      val known = Users.all(view).map(_.id).toSet
      seed.users.filterNot(known).foreach(user => Users.put(view, None, StoredUser(user, user, true, false, "seeded")))
      seed.users.foreach(user => view.put(TargetRow.row(user -> OwnerTarget(HintTestData.target, 0L))))
      seed.heads.foreach { head =>
        head.revisions.foreach(revision(view, head.id, epochs(head.id), _))
        view.put(SrcRow.row(StoredSource(head.id, head.owner, s"seed-${head.id}", head.current.number, epochs(head.id), planted.get(head.id), head.tombstone)))
        if (!head.tombstone) view.put(SrcByRow.row(HeadDescription(head.owner, head.id, head.current.number, 0, Some(head.current.time), "")))
        // The published tags of a head: a published generation of its first revision without pieces, with the rows a
        // switch writes for search (a purged source has none of them).
        planted.get(head.id).filterNot(_ => head.tombstone).foreach { published =>
          val first = head.revisions.minBy(_.number)
          val request = Fixtures.snapshot().copy(source = first.source, metadata = first.metadata, completion = Completion.Quiescent, redacted = false, messages = Nil, files = Nil)
          view.put(GenRow.row(StoredGeneration(head.id, published.generation, published.revision, HintTestData.target, PassageFormat.ContextAwareProblems.toString, published.lineage, Some(0),
            UUID.randomUUID(), UUID.randomUUID(), None, 0, 0, None, retired = false, published = true)))
          head.publishedTags.distinct.foreach(tag => view.put(TagCounts.row(ChronicleKinds.LTag, published.lineage, tag, 1L)))
          view.put(PubRow.row(PublishedScope(head.owner, head.id, published.generation, published.revision, published.lineage, 0, HintTestData.target, current = true, retired = false,
            RevRow.described(request), first.metadata.startedAt.flatMap(SearchPolicy.microsecond), first.metadata.project, first.metadata.gitBranch, Vector.empty)))
          view.put(PubTagRow.row(PubTagRow.of(head.owner, head.id, head.publishedTags, first.metadata.tags)))
        }
      }
      seed.jobs.foreach(job => seed.heads.find(_.id == job.session).foreach(head =>
        JobRows.put(view, StoredJob(job.id, job.session, head.owner, job.revision, job.profile, JobState.Failed, 1L, UUID.randomUUID(), 1, None, Some(job.reason), None, 0, None, 0L, 0L, None, None, 0))))
      seed.reports.foreach(report => reported(view, report.owner, report.collector, report.received))
    }
    seed.disabled.foreach(user => storage.writing(Users.enable(_, user, false)))
    var heads = seed.heads.map(head => head.id -> head).toMap
    run(new HintFixture {
      val index: ExpressionHintIndex = new CorpusExpressionHintIndex(new ClickHouseExpressionHints(storage, new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), clock), clock))
      def ingest(owner: String, request: IngestRequest): chronicle.api.IngestReceipt = storage.ingest(owner, request)
      def sharing(reader: String, owner: String, enabled: Boolean): Unit = throw new NotBuilt("groups and their members", "A5")
      def enabled(user: String, value: Boolean): Unit = storage.writing(Users.enable(_, user, value))
      def purge(id: UUID): Unit = throw new NotBuilt("OwnerMutations.purge", "A5")
      def append(id: UUID, project: String): Unit = {
        val head = heads(id)
        val next = head.current.copy(number = head.current.number + 1, metadata = head.current.metadata.copy(project = Some(project)))
        heads = heads.updated(id, head.copy(revisions = head.revisions :+ next))
        storage.writing { view =>
          revision(view, id, epochs(id), next)
          view.put(SrcRow.row(StoredSource(id, head.owner, s"seed-$id", next.number, epochs(id), planted.get(id), head.tombstone)))
          if (!head.tombstone) view.put(SrcByRow.row(HeadDescription(head.owner, id, next.number, 0, Some(next.time), "")))
        }
      }
      def report(owner: String, collector: String): Unit = storage.writing(reported(_, owner, collector, HintTestData.now))
      def target(owner: String, profile: String): Unit = storage.writing(_.put(TargetRow.row(owner -> OwnerTarget(profile, 1L))))
    })
  }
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
  /** The lease of a contract case's claims on this leg (owner decision Q387: "The lease is a value of the leg: 300 s in
    * memory and on PostgreSQL as today; on the ClickHouse leg the case's own bound there (20 minutes)."): the bound
    * that the leg declares for the case, as [[caseBound]] gives it here, in seconds and rounded up to a whole one;
    * the case's own lease where the leg declares none. So a lease the case gives is not shorter than the bound
    * declared for it (`caseBound` gives none shorter than it is asked about), and no lease can end before the case's
    * bound does: claims that outlast a lease have outlasted the bound. Asked by `ClaimOrderLargeContract`, "T11 (25 Nov
    * restart), flag off". */
  override def caseLease(own: Int, declared: Option[FiniteDuration]): Int =
    declared.fold(own)(bound => Math.toIntExact(Math.ceilDiv(caseBound(bound).toNanos, java.util.concurrent.TimeUnit.SECONDS.toNanos(1))))
  /** The longest wait of a contract case for what its own run does, on this leg (decided by the integrator under the
    * owner's decision Q394, as the lease above is by his Q387): the bound that the leg declares for the case, as
    * [[caseBound]] gives it here; the case's own wait where the leg declares none. So such a wait is not shorter than
    * the bound declared for the case, and a wait that ends by its time has outlasted the bound (it began after the
    * case did): a run that is only slow is failed by the case's bound on this leg, and by no wait inside it. Asked by
    * `ClaimOrderLargeContract`, "T5 worker run". */
  override def caseWait(own: FiniteDuration, declared: Option[FiniteDuration]): FiniteDuration =
    declared.fold(own)(bound => FiniteDuration(caseBound(bound).toNanos, java.util.concurrent.TimeUnit.NANOSECONDS).toCoarsest)
}

/** One started store for one case. What a case arranges or observes beside the ports is read and written through the
  * storage's own units and building blocks, in this file and not in the suites. */
final class ClickHouseStore(val config: Config, val storage: ClickHouseStorage, another: () => ClickHouseStorage, faults: StoreFaults = new StoreFaults,
  deployment: IndexProfileCatalog => ClickHouseStorage = _ => throw new IllegalStateException("this store's fixture opens no other deployment")) extends ContractStore {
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
      QueueSnapshot.Row(job.ruled, source.owner, source.head, source.tombstone)
    }, owners.toMap, Claims.textOrder)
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
    val (source, _, _) = Reads.source(view, reader, id, storage.indexingPolicy)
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
    val (source, _, _) = Reads.source(view, reader, id, storage.indexingPolicy)
    Check(revision > 0, "invalid", "content revision must be positive")
    val stored = Reads.revision(view, id, revision)
    RawResult(files(view, Content.Held(source.owner, stored), stored.files), revision)
  }
  def messagesWithin(reader: String, id: UUID, offset: Int, limit: Int, view: ContentView, pageBytes: Long): MessagesResult =
    storage.messages(reader, id, offset, limit, Some(view), ReadBudget.unrestricted, pageBytes)
  def leftBehind(source: UUID): Int = later("the owner's purge", "A5")
  // Jobs (slice A2): what a case reads and arranges of the queue, the ledger and the accepted work, through the
  // storage's own rows.
  private def instant(milliseconds: Long): Instant = Instant.ofEpochMilli(milliseconds)
  private def stored(view: ReadView, job: UUID): StoredJob =
    view.get(JobRows.kind.name, JobRows.kind.key(job)).map(row => JobRows.value(JobRows.kind, row.body)).getOrElse(throw new NoSuchElementException(s"no job $job"))
  private def stage(job: StoredJob): Option[IndexingStage] = job.failureStage.map(IndexingStage.valueOf)
  private def rowsOf(view: ReadView, kind: Kind, job: UUID): Vector[ponygirls.clickhouse.Row] = Users.rest(view, kind, view.range(kind.page(job)(None, Users.PageRows)))
  private def queueRow(row: StoredJob): QueueRow =
    QueueRow(row.state, row.attempts, row.fence, row.until.map(instant), row.indexingEpoch, row.waitingSince.map(instant), row.bulk, row.total, row.completed, row.error, row.consecutive)
  def queueRow(job: UUID): QueueRow = storage.reading(view => queueRow(stored(view, job)))
  /** The job's rows written as `change` makes them of the row as one unit reads it, through the one place that writes a
    * job: the queue's row follows. */
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit = storage.writing { view =>
    val kept = stored(view, job); val row = change(queueRow(kept))
    JobRows.put(view, kept.copy(state = row.state, attempts = row.attempts, fence = row.fence, until = row.until.map(_.toEpochMilli), indexingEpoch = row.indexingEpoch,
      waitingSince = row.waitingSince.map(_.toEpochMilli), bulk = row.bulk, total = row.total, completed = row.completed, error = row.error, consecutive = row.consecutive))
  }
  def job(id: UUID): JobRecord = storage.reading { view => val row = stored(view, id); JobRecord(row.state, row.attempts, row.error, stage(row), row.consecutive, row.until.map(instant)) }
  def failureStage(job: UUID): Option[IndexingStage] = storage.reading(view => stage(stored(view, job)))
  private def ledgerOf(view: ReadView, job: UUID): Vector[StoredAttempt] = rowsOf(view, AttRow.kind, job).map(AttRow.value)
  private def windowsOf(view: ReadView, job: UUID): Vector[StoredWindow] = rowsOf(view, PartialRow.kind, job).map(PartialRow.value)
  private def checkpointsOf(view: ReadView, job: UUID): Vector[StoredCheckpoint] = rowsOf(view, CkptRow.kind, job).map(CkptRow.value)
  def ledger(job: UUID, window: Int): List[LedgerRecord] = storage.reading { view =>
    ledgerOf(view, job).filter(_.window == window).sortBy(row => (row.epoch, row.attempt)).map(row => LedgerRecord(row.reason, row.kept.nonEmpty, row.accepted)).toList
  }
  def partials(job: UUID): List[PartialRecord] = storage.reading { view =>
    windowsOf(view, job).sortBy(row => (row.run.toString, row.epoch, row.window)).flatMap(row => row.partial.map { kept =>
      PartialRecord(row.window, kept.covered, kept.continuations, kept.stops.toList, kept.chain, kept.attempt)
    }).toList
  }
  def chainMarkers(job: UUID): List[Option[UUID]] = storage.reading(view => windowsOf(view, job).sortBy(_.window).map(_.active).toList)
  /** The job as it is queued, then its ledger, its windows' rows and its accepted parts, each a line of the row's key
    * and body: the same as long as none of it changed. */
  def written(job: UUID): List[String] = storage.reading { view =>
    val row = stored(view, job)
    s"${row.state}|${row.attempts}|${row.fence}|${row.run}|${row.error}|${row.failureStage}|${row.consecutive}|${row.until}|${row.completed}|${row.total}" ::
      List(AttRow.kind, PartialRow.kind, CkptRow.kind, CkRefRow.kind).flatMap(kind => rowsOf(view, kind, job).map(found => s"${kind.name}|${found.key}|${found.body}|${found.columns.s2}").sorted)
  }
  def acceptedParts(job: UUID, stage: IndexingStage): Int = storage.reading(view => checkpointsOf(view, job).count(_.stage == stage))
  def references(job: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = storage.reading { view =>
    val run = stored(view, job).run
    rowsOf(view, CkRefRow.kind, job).map(CkRefRow.value).filter(_.run == run).map(row => (row.stage, row.window, row.part) -> (row.sourceJob, row.sourceWindow, row.sourcePart)).toMap
  }
  def evidence(job: UUID): WorkerEvidence = storage.reading { view =>
    val rows = ledgerOf(view, job)
    WorkerEvidence(stored(view, job).attempts, rows.size, rows.count(_.reason.nonEmpty))
  }
  /** The server's clock runs on by itself and cannot be moved: every stored end of a lease or a hold moves back by
    * `duration` instead, as on PostgreSQL. A job's rows are written through the one place that writes them. */
  def advance(duration: FiniteDuration): Unit = storage.writing { view =>
    Users.rest(view, JobRows.kind, view.range(JobRows.kind.page()(None, Users.PageRows))).map(row => JobRows.value(JobRows.kind, row.body)).filter(_.until.nonEmpty)
      .foreach(job => JobRows.put(view, job.copy(until = job.until.map(_ - duration.toMillis))))
  }
  /** The double raises the class (as the in-memory store's does), around the storage's own unit of the operation
    * ([[StoreFaults]]), a part of a publication inside the unit of its record. This store has no last phase: a fault
    * of a part of it is refused, as PostgreSQL's fixture refuses a fault that no statement of an operation ends with. */
  def failing(fault: StoreFault): FaultNames = {
    fault.operation match { case StoreOperation.SearchEntries(_) => throw DomainError("test", "a publication on this store has no last phase"); case _ => () }
    faults.arm(fault)
    FaultNames(classOf[ClickHouseStoreFault].getName, None)
  }
  private def target(view: ReadView, owner: String): OwnerTarget =
    view.get(TargetRow.kind.name, TargetRow.kind.key(owner)).map(TargetRow.value(_)._2).getOrElse(throw new NoSuchElementException(s"no target of $owner"))
  def targetEpoch(owner: String, epoch: Long): Unit = storage.writing(view => view.put(TargetRow.row(owner -> target(view, owner).copy(epoch = epoch))))
  def retarget(owner: String, profile: String): Unit = storage.writing(view => view.put(TargetRow.row(owner -> OwnerTarget(profile, target(view, owner).epoch + 1))))
  // A change of the embedding space (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R27): it
  // is not built on this store, so its start retargets nobody, and the contracts of a change have no leg here.
  def under(declared: Config): ContractStore = later("a process of another embedding space", "A3-4")
  def register(declared: Config): Unit = later("a second registered embedding space", "A3-4")
  def run(job: UUID): UUID = later("the runs that a run continues", "A3-4")
  def continuations: Map[(UUID, UUID), (UUID, UUID)] = later("the runs that a run continues", "A3-4")
  def spaceChanges: List[EmbeddingSpaceChange.Record] = later("the record of a retargeting", "A3-4")
  def references(job: UUID, run: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = later("the runs that a run continues", "A3-4")
  // Publications (slice A3): what a case arranges and reads of the generations, through the storage's own rows.
  private def generationOf(view: ReadView, id: UUID): StoredGeneration =
    Users.rest(view, GenRow.kind, view.range(GenRow.kind.page()(None, Users.PageRows))).map(GenRow.value).find(_.id == id).getOrElse(throw new NoSuchElementException(s"no generation $id"))
  /** The chunks as a published generation without passages, version 0 of a lineage of its own that has no cut (so it
    * is no parent), in the place of what the source had published, and the claim's job Complete: the pieces and their
    * vectors staged, and one unit that names them. */
  def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit = {
    val generation = UUID.randomUUID()
    val pieces = chunks.zipWithIndex.map((indexed, ordinal) => ProblemRows.Piece(0, ordinal, indexed.chunk, ProblemRows.Embedded.Accepted(indexed.vector), ProblemPassages.SourceSpan("", 0, 0, 0)))
    val stages = Option.when(pieces.nonEmpty)(storage.staging { staging =>
      val staged = staging.open(ChronicleTables.Pieces, claim.owner, claim.sessionId.toString)
      staged.insert(pieces.map(Generations.pieceRow))
      val vectors = staging.open(ChronicleTables.vectors(config.embedding.dimensions), claim.owner, claim.sessionId.toString)
      vectors.insert(pieces.map(Generations.vectorRow))
      (staged, vectors)
    })
    storage.writing { view =>
      val job = stored(view, claim.jobId)
      Check(job.state == JobState.Running && job.run == claim.runId, "test", "stored publication fixture job missing")
      val source = view.get(SrcRow.kind.name, SrcRow.kind.key(claim.sessionId)).map(SrcRow.value).getOrElse(throw DomainError("test", "stored publication fixture source missing"))
      stages.foreach((staged, vectors) => view.put(BatchRow.row(StoredBatch(generation, GenerationRows.Kind.Piece, generation, 0, view.record(staged), view.record(vectors), (0, 0L),
        (0, pieces.size.toLong), 0, staged.rows))))
      Points.kinds.foreach(kind => view.put(LSegRow.row(Segment(generation, kind, 0, (0, 0L), Points.Open, generation, Segment.Open))))
      view.put(LVerRow.row(StoredVersion(generation, 0, generation, claim.runId, claim.jobId)))
      val row = StoredGeneration(source.id, generation, claim.revision, claim.profile, PassageFormat.ContextAwareProblems.toString, generation, Some(0), claim.runId, claim.jobId, None, 0,
        pieces.size, None, retired = false, published = true)
      view.put(GenRow.row(row))
      // What a switch writes for search: the lineage's tag counts and the source's scope row and tags. The counts of
      // the lineage this one replaces go here, where a switch leaves them to a retirement.
      source.published.foreach(previous => TagCounts.all(view, ChronicleKinds.LTag, previous.lineage).foreach((key, _, _) => view.delete(ChronicleKinds.LTag.name, key)))
      val counted = TagCounts.counted(chunks.map(_.chunk.tags))
      counted.foreach((tag, count) => view.put(TagCounts.row(ChronicleKinds.LTag, generation, tag, count)))
      PublishedRows.publish(view, claim, row, counted.keysIterator.toVector, fixtureRuns)
      view.put(SrcRow.row(source.copy(published = Some(PublishedGeneration(generation, claim.revision, generation, 0)))))
      JobRows.put(view, job.copy(state = JobState.Complete, error = None, failureStage = None, until = None))
    }
  }
  def maintenance: StorageMaintenance = storage.maintenance
  /** The entries that the switches left: of the lineages that a root's switch replaced. */
  def retirements: Int = storage.reading(view => Users.rest(view, RetireRow.kind, view.range(RetireRow.kind.page()(None, Users.PageRows))).map(RetireRow.value).count(_.what == RetireRow.Lineage))
  /** The most runs of pieces a published generation of a fixture holds. */
  private val fixtureRuns = 16384
  /** A generation's row written again, with what a search reads of it (`PublishedRows.relabel`). */
  private def relabel(view: ponygirls.clickhouse.WriteView, generation: UUID)(change: StoredGeneration => StoredGeneration): Unit = {
    val stored = generationOf(view, generation)
    val owner = view.get(SrcRow.kind.name, SrcRow.kind.key(stored.source)).map(SrcRow.value).getOrElse(throw new NoSuchElementException(s"no source of generation $generation")).owner
    PublishedRows.relabel(view, owner, change(stored))
  }
  def retire(generation: UUID): Unit = storage.writing(view => relabel(view, generation)(_.copy(retired = true)))
  def leftover(generation: UUID)(body: => Unit): Unit = {
    def label(format: PassageFormat): Unit = storage.writing(view => relabel(view, generation)(_.copy(format = format.toString)))
    label(PassageFormat.LegacyAnnotations)
    try body finally label(PassageFormat.ContextAwareProblems)
  }
  /** The staged generation of the job's current run, while a run continues it. */
  def staged(job: UUID): Option[UUID] = storage.reading { view =>
    view.get(SGenRow.kind.name, SGenRow.key(job, stored(view, job).run)).map(SGenRow.value).filterNot(_.abandoned).map(_.generation)
  }
  /** A publication on this store has no last phase: a job's resume hint names nothing. */
  def resumeHint(job: UUID): Option[String] = None
  // Search, Activity and collectors (A4a, A4b).
  def search: SearchIndex = storage
  def archiveIndex: ArchiveIndex = later("ArchiveIndex", "A4b-2")
  /** `tags`: the rows of the lineages' tag counts, one for each distinct tag of a lineage. `entries`: this store
    * keeps no search entry beside a piece (a publication has no last phase): the pieces that the published
    * generations hold, the sum of the runs of the scope rows. A case that asserts entries of what is not published
    * is a case of the stores that have the phase. */
  def searchRows: SearchRows = storage.reading { view =>
    val published = Users.rest(view, PubRow.kind, view.range(PubRow.kind.page()(None, Users.PageRows))).map(PubRow.value)
    SearchRows(Math.toIntExact(published.iterator.flatMap(_.runs).map(run => run.hi - run.lo).sum), Users.rest(view, ChronicleKinds.LTag, view.range(ChronicleKinds.LTag.page()(None, Users.PageRows))).size)
  }
  def vectorWidths(session: UUID): Set[Int] = later("the widths of a session's vectors", "A4b-3")
  /** This store has no stored form of a space's vectors (StorePart.StoredForm): a read of one is refused, as a
    * fault of a last phase is ([[failing]]). */
  def form: SpaceForm = throw DomainError("test", "an embedding space on this store has no stored form")
  def textVectors: Set[(String, String)] = throw DomainError("test", "an embedding space on this store has no stored form")
  val collectors: CollectorProgressStore = new ClickHouseCollectorProgress(storage)
  def activity(view: ActivityClaimOrderView, clock: Clock): ActivityIndex = new ClickHouseActivity(storage, catalog, view, clock)
  def activityOf(executed: IndexProfileCatalog)(run: ((ActivityClaimOrderView, Clock) => ActivityIndex) => Unit): Unit = {
    val other = deployment(executed)
    run((view, clock) => new ClickHouseActivity(other, executed, view, clock))
  }
  // The account plane and the owner's mutations (A5).
  def reindex: OwnerReindex = later("OwnerReindex", "A5")
  def share(owner: String, reader: String): Unit = later("groups and their members", "A5")
  def revokeSharing(owner: String, reader: String): Unit = later("groups and their members", "A5")
  def indexing(owner: String, allowed: Boolean, epoch: Long): Unit = later("the owners' indexing preferences", "A5")
  def chooseIndexing(owner: String, on: Boolean): Unit = later("the owners' indexing preferences", "A5")
  def retry(job: UUID): Unit = later("OwnerMutations", "A5")
  def retryFailed(owner: String): Long = later("OwnerMutations", "A5")
  def purge(id: UUID): Unit = later("OwnerMutations", "A5")
  def accounts: AccountUnits = later("the account units", "A5")
  def auth(declared: Config): Auth = later("the account units", "A5")
  def auth(declared: Config, jobs: JobBudget): Auth = later("the account units", "A5")
  def mutations: OwnerMutations = later("OwnerMutations", "A5")
  def receipts(owner: String): Int = later("OwnerMutations", "A5")
  def endInvitation(invitation: UUID): Unit = later("OwnerMutations", "A5")
  // Uploads (A6).
  def uploads(config: Config, policy: UploadPolicy): UploadStore = later("UploadStore", "A6")
  def raws(windowBytes: Int): RawStore = later("RawStore", "A6")
  def uploadRecord(upload: UUID): Option[UploadRecord] = later("UploadStore", "A6")
  def stagedMessages(upload: UUID): Int = later("UploadStore", "A6")
  def liveUploads(owner: String): Int = later("UploadStore", "A6")
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = later("UploadStore", "A6")
  def arriving[A](unit: => A): Arrival[A] = later("UploadStore", "A6")
  def passLease(upload: UUID): Unit = later("UploadStore", "A6")
}
