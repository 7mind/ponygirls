package ponygirls.clickhouse {
  /** Keep queue observation in the engine's package, without adding a product admission hook. */
  object ChronicleUpkeepWriterProbe {
    def waiting(engine: ClickHouseEngine): Int = engine.waiting
  }
}

package chronicle.storage.clickhouse {

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace
import chronicle.PiecesPreparationJournal.Journal
import chronicle.api.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.{ChronicleUpkeepWriterProbe, ClickHouseEngine, Engines, WriteView}
import ponygirls.retrieval.{CollectionBacklog, RetrievalReads, RetrievalUnit}

/** A single owning engine for publication and joined maintenance. Restart releases it before opening a new one. */
private[clickhouse] abstract class ClickHousePiecesUpkeepFixture(database: ClickHouseFixture, config: Config, steps: Int)
    extends PiecesCollectionContract.Store {
  import munit.Assertions.*
  import ClickHouseSweepFixture.namespaceKey

  private val catalog = IndexProfileCatalog.current(config)
  private val declaration = ArchiveDeclaration.of(config, catalog)
  private val log = new WorkerLog
  val collectionClock = new StoreClock(MemoryStore.start)
  def logger: logstage.IzLogger = log.logger
  def lines: List[String] = log.lines.filter(_.startsWith("index collection: "))
  @volatile private var trace = Option.empty[PiecesCarryFixture.Trace]
  @volatile private var onCheckpoint = () => ()
  @volatile private var beforeCommit: (String, WriteView) => Unit = (_, _) => ()
  private val seam = new UnitSeam {
    def unit[A](name: String, work: WriteView => A): WriteView => A = view => {
      val answer = work(view)
      beforeCommit(name, view)
      answer
    }
    def left(name: String): Unit = if (name == ClickHousePiecesPreparation.Checkpoint) onCheckpoint()
  }

  private def open(engine: ClickHouseEngine): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(engine, config, catalog, global, database.limits, seam, None, () => (),
      ClickHousePiecesUpkeep.Settings(logger, collectionClock, steps))

  private val engineResource = ClickHouseEngine.resource(Engines.config(database.db, Engines.Units))
  private var active = Option.empty[(ClickHouseEngine, IO[Unit], ClickHouseStorage)]

  def initialize(): Unit = {
    connect()
    native.start(declaration, _ => ())
    active.get._1.createTables(search.tables).unsafeRunSync()
    native.writing(search.initialize)
  }
  private def connect(): Unit = {
    val (engine, close) = engineResource.allocated.unsafeRunSync()
    try active = Some((engine, close, open(engine)))
    catch { case scala.util.control.NonFatal(error) => close.unsafeRunSync(); throw error }
  }
  private def disconnect(): Unit = {
    val prior = active
    active = None
    prior.foreach(_._2.unsafeRunSync())
  }
  def restart(): Unit = { disconnect(); connect(); active.get._1.createTables(search.tables).unsafeRunSync() }
  def close(): Unit = disconnect()
  private def native: ClickHouseStorage = active.get._3
  private def search: ClickHouseSearchUnits = native.searchUnits.get
  protected final def owningEngine: ClickHouseEngine = active.get._1
  protected final def owningStorage: ClickHouseStorage = native
  def maintenance: StorageMaintenance = native.maintenance
  def backlog(namespace: Namespace): CollectionBacklog = readIndex((p, h) => (if (namespace == Namespace.Pieces) p else h).collectionBacklog)

  def archive: SessionArchive & SessionReads = {
    val store = native
    val units = store.searchUnits.get
    val prepare = new ClickHousePiecesPreparation(store, units, catalog, lane => trace.fold(lane)(_.lane(lane)))
    val complete = new ClickHousePiecesSwitch(store, units)
    new ForwardingArchive(store) with SessionReads {
      def readSession(reader: String, id: UUID, view: Option[ContentView], budget: ReadBudget): SessionResult = store.readSession(reader, id, view, budget)
      def messages(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): MessagesResult =
        store.messages(reader, id, from, limit, view, budget)
      def pageChunks(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): ChunksResult =
        store.pageChunks(reader, id, from, limit, view, budget)
      export store.{locateMessage, passages, passageSpans}
      def statuses(reader: String, from: Int, limit: Int, budget: ReadBudget): StatusResult = store.statuses(reader, from, limit, budget)
      def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget): MessageContextResult =
        store.readMessageContext(reader, id, view, anchor, before, after, budget)
      def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int,
          budget: ReadBudget): SessionMessageSearchResult = store.searchSessionMessages(reader, id, view, literal, cursor, limit, budget)
      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = complete.publish(claim, rows)(prepare.prepare(claim, _))
    }
  }
  def staged(claim: Claim): UUID = native.reading(view => view.get(ChronicleKinds.SGen.name, SGenRow.key(claim.jobId, claim.runId)).map(SGenRow.value).get.generation)
  def traceCarry(t: PiecesCarryFixture.Trace)(work: => Boolean): Boolean = { trace = Some(t); try work finally trace = None }
  def afterCommit(action: () => Unit)(work: => Boolean): Boolean = { onCheckpoint = action; try work finally onCheckpoint = () => () }
  def read[A](work: PublicationPieces => A): A = native.reading(view => ClickHousePublicationPieces.read(view, native)(work))
  def readIndex[A](work: (RetrievalReads, RetrievalReads) => A): A = search.readSnapshot((_, _, pieces, heads) => work(pieces, heads))
  def joined[A](work: (Journal, RetrievalUnit) => A): A = native.writing { view =>
    search.writeJoinedOn(view)((archive, pieces) => work(ClickHousePiecesJournal.write(archive), pieces))
  }

  def purge(id: UUID): Unit = ClickHouseSweepFixture.purge(native, config, id)

  // Native upkeep unlinks names, not the physical staged chunks. The snapshot case additionally checks
  // that those same physical rows still exist after the retired session has lost its logical range names.
  def storedRows: Option[(Int, Int)] = None
  private def stagedPayload: List[(Long, Long)] = search.tables.map { table =>
    val cols = table.columns.map(c => s"`${c.name}`").mkString(", ")
    val row = database.db.rows(s"SELECT count() AS n, sum(length(toJSONString(tuple($cols)))) AS bytes FROM ${table.name}").head
    row.whole("n") -> row.whole("bytes")
  }
  private def rangeKeys(view: ponygirls.clickhouse.ReadView): Vector[String] =
    view.range(ponygirls.clickhouse.KeyRange("retrieval.stage-range", namespaceKey(Namespace.Pieces), None, 100, reverse = false)).map(_.key)
  def overlapRead(reader: RetrievalReads => Unit)(collect: => Unit): Unit = {
    val physical = stagedPayload
    assert(physical.exists { case (rows, bytes) => rows > 0L && bytes > 0L })
    val logical = search.readSnapshot { (view, _, pieces, _) =>
      val keys = rangeKeys(view)
      reader(pieces)
      val (_, writing) = UploadHooks.started("product purge and collection beside a snapshot")(collect)
      UploadHooks.outcome(writing)
      assertEquals(rangeKeys(view), keys)
      reader(pieces)
      keys
    }
    val remaining = search.readSnapshot((view, _, _, _) => rangeKeys(view))
    assert(remaining.nonEmpty && remaining.toSet.subsetOf(logical.toSet) && remaining.size < logical.size)
    assertEquals(stagedPayload, physical)
  }

  private def atChangingStep[A](namespace: Namespace)(hook: => Unit)(work: => A): A = {
    val name = ClickHousePiecesCollection.stepName(namespace)
    val at = readIndex((p, h) => (if (namespace == Namespace.Pieces) p else h).collectionCheckpoint)
    beforeCommit = (step, view) => if (step == name && view.get("retrieval.stage-checkpoint", namespaceKey(namespace)).exists(_.columns.n1 > at)) hook
    try work finally beforeCommit = (_, _) => ()
  }
  def refuseCollection[A](error: RuntimeException)(work: => A): A = atChangingStep(Namespace.Pieces)(throw error)(work)
  def collectorFirst[A](namespace: Namespace)(write: SessionArchive => A): A = {
    val reached = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val engine = active.get._1
    atChangingStep(namespace)({
      if (reached.getCount != 0L) { reached.countDown(); Engines.await(release) }
    }) {
      val (_, collecting) = UploadHooks.started("collection on owning runtime")(maintenance.collectIndex.unsafeRunSync())
      try {
        Engines.await(reached)
        val (_, writing) = UploadHooks.started("product writer on collecting runtime")(write(archive))
        try {
          val waiting = PiecesCollectionContract.observed(ChronicleUpkeepWriterProbe.waiting(engine) == 1 || writing.isDone)
          if (writing.isDone) UploadHooks.outcome(writing)
          assert(waiting && ChronicleUpkeepWriterProbe.waiting(engine) == 1, "product writer did not enter the owning queue")
        } finally release.countDown()
        UploadHooks.outcome(writing)
      } finally { release.countDown(); UploadHooks.outcome(collecting) }
    }
  }
}
}
