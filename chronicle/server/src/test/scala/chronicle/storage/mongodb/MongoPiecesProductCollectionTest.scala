package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace
import chronicle.PiecesPreparationContract.{Owner, ReaderFault, Step, SwitchStop, TransitionJob}
import chronicle.PiecesPreparationJournal.{Journal, Key}
import chronicle.api.{ContentView, JobState}
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import java.util.concurrent.{CountDownLatch, TimeUnit}
import ponygirls.mongodb.{MongoStore, ServerSuite, WriteUnit}
import ponygirls.retrieval.{CollectionBacklog, RetrievalReads, RetrievalUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoPiecesProductCollectionTest extends PiecesCollectionContract(MongoPiecesProductCollectionTest.Backend)

private object MongoPiecesProductCollectionTest {
  object Backend extends PiecesCollectionContract.Backend {
    def use(config: Config, budget: Int)(work: PiecesCollectionContract.Store => Unit): Unit =
      MongoFixture(database => work(new CollectionCase(database, config, budget)))
  }

  private final class CollectionCase(database: MongoFixture, config: Config, steps: Int)
      extends MongoPiecesUpkeepFixture(database, config) with PiecesCollectionContract.Store with PiecesPreparationContract.Fixture {
    import munit.Assertions.*

    def preparation: PiecesPreparationContract.Fixture = this
    val collectionClock = new StoreClock(MemoryStore.start)
    def logger: logstage.IzLogger = log.logger
    def lines: List[String] = log.lines.filter(_.startsWith("index collection: "))
    def backlog(namespace: Namespace): CollectionBacklog = search.collectionBacklogs(namespace)

    // Only the dark upkeep entry is under test; the real MongoStorage maintenance is not changed or scheduled.
    val maintenance: StorageMaintenance = new StorageMaintenance {
      def pruneCandidates: IO[Unit] = IO.unit
      def deletePurged: IO[Unit] = IO.unit
      def sweepUploads: IO[Unit] = IO.unit
      def tune: IO[Unit] = IO.unit
      def sweepStaged: IO[Unit] = IO.unit
      def retire: IO[Unit] = IO.unit
      def collectIndex: IO[Unit] = IO.defer(upkeep.run(steps, logger, collectionClock))
    }

    private def count(unit: SearchNative.Reading, ns: Namespace): Int = {
      val prefix = piecePrefix(ns)
      Math.toIntExact(unit.in(MongoRetrieval.Staged).count(Filters.and(Filters.gte("_id", prefix), Filters.lt("_id", prefix + "~")), None))
    }
    private def stored(unit: SearchNative.Reading): (Int, Int) = count(unit, Namespace.Pieces) -> count(unit, Namespace.Heads)
    def storedRows: Option[(Int, Int)] = Some(search.readForFill((native, _, _, _) => stored(native)))

    def overlapRead(reader: RetrievalReads => Unit)(collect: => Unit): Unit = search.readForFill { (native, _, p, _) =>
      val before = stored(native)
      reader(p)
      val (_, writing) = UploadHooks.started("product purge and collection beside a snapshot")(collect)
      UploadHooks.outcome(writing)
      assertEquals(stored(native), before)
      reader(p)
    }

    def collectorFirst[A](namespace: Namespace)(write: SessionArchive => A): A = {
      val step = MongoPiecesCollection.stepName(namespace)
      val reached = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      beforeCommit = (name, unit) => if (name == step && unit.wrote && reached.getCount != 0L) {
        reached.countDown()
        if (!release.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS)) throw new IllegalStateException("collector was not released")
      }
      val (_, collecting) = UploadHooks.started("product collection before writer")(maintenance.collectIndex.unsafeRunSync())
      try {
        val entered = reached.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS)
        assert(entered, "collection did not reach a writing step")
        val (writer, writing) = UploadHooks.started("writer on the collecting runtime")(write(archive))
        try {
          val waiting = UploadHooks.await {
            writer.getState == Thread.State.TIMED_WAITING && writer.getStackTrace.exists(frame =>
              frame.getClassName == "ponygirls.mongodb.Gate" && frame.getMethodName == "run")
          }
          if (!waiting && writing.isDone) UploadHooks.outcome(writing)
          assert(waiting, "product writer did not wait for the collecting unit")
        } finally release.countDown()
        UploadHooks.outcome(writing)
      } finally {
        release.countDown()
        try UploadHooks.outcome(collecting) finally beforeCommit = (_, _) => ()
      }
    }

    def refuseCollection[A](error: RuntimeException)(work: => A): A = {
      beforeCommit = (name, unit) => if (name == MongoPiecesCollection.stepName(Namespace.Pieces) && unit.wrote) throw error
      try work finally beforeCommit = (_, _) => ()
    }

    // The neutral collection contract only uses publication, checkpoint observation and reader fixtures.
    private def outsideCollection: Nothing = throw new UnsupportedOperationException("not a collection fixture operation")
    def competing: SessionArchive = outsideCollection
    def legacy(id: UUID, text: String): List[(ContentView, UUID)] = outsideCollection
    def removedTagsPage(work: => Boolean): Boolean = outsideCollection
    def interrupted(step: Step, nth: Int)(work: => Boolean): Boolean = outsideCollection
    def withoutIndexInstall(work: => Boolean): Boolean = outsideCollection
    def withoutPreparation(work: => Boolean): Boolean = outsideCollection
    def fill(session: UUID, limit: Int): PiecesFill.Outcome = outsideCollection
    def fillFrom(archive: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = outsideCollection
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = outsideCollection
    def verifyLane(candidate: SessionArchive, settings: Config): SearchVerify.Lane = outsideCollection
    def verifyWrite[A](work: (RetrievalUnit, RetrievalUnit) => A): A = outsideCollection
    def verifyOwners: OwnerMutations = outsideCollection
    def shared: SearchIndex = outsideCollection
    def purgeFilled(session: UUID): Unit = outsideCollection
    def retireFilled(generation: UUID): Unit = outsideCollection
    def addFillTail(key: Key): Unit = outsideCollection
    def overlapFillOrigins(origin: Key, current: Key): Unit = outsideCollection
    def attemptsUsed(job: UUID): Int = outsideCollection
    def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean = outsideCollection
    def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean = outsideCollection
    def limitCount(limit: Int)(work: => Boolean): Boolean = outsideCollection
    def refuseSingleton(work: => Boolean): Boolean = outsideCollection
    def reindex: OwnerReindex = outsideCollection
    def retirements: Int = outsideCollection
    def heldIndex[A](work: RetrievalUnit => A): A = outsideCollection
    def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean = outsideCollection
    def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean = outsideCollection
    def byteCeiling: Boolean = outsideCollection
    def job(id: UUID): JobState = outsideCollection
    def verdict(id: UUID): Option[String] = outsideCollection
    def overlapping[A](current: Claim)(work: => A): A = outsideCollection
    def expire(claim: Claim): Unit = outsideCollection
    def sweep(claim: Claim): Unit = outsideCollection
    def indexing(on: Boolean): Unit = outsideCollection
    def retarget(profile: String, epoch: Long): Unit = outsideCollection
    def abandoned(key: Key): Boolean = outsideCollection
    def readTransition[A](work: (Journal, RetrievalReads, RetrievalReads, AnyRef) => A): A = outsideCollection
    def observeTransitionWrites[A](observe: (String, String) => Unit)(work: => A): A = outsideCollection
    def transitionJob(id: UUID): TransitionJob = outsideCollection
    def positionTransitionHold(claim: Claim, pastEnd: Boolean): Unit = outsideCollection
    def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A = outsideCollection
    def transitionAuth: Auth = outsideCollection
    def startTransitionProfile(config: Config): (SessionArchive, Auth) = outsideCollection
  }
}

/** A single owning runtime for real archive writers, sweep and both queue turns, replaced only on restart. */
private[mongodb] class MongoPiecesUpkeepFixture(val database: MongoFixture, val config: Config,
    sweepBudget: Int = PiecesSweep.attemptsPerPass) {
  val log = new WorkerLog
  private val catalog = IndexProfileCatalog.current(config)
  private var trace = Option.empty[PiecesCarryFixture.Trace]
  private var committed = () => ()
  private var legacyOnly = false
  @volatile var beforeCommit: (String, WriteUnit) => Unit = (_, _) => ()
  @volatile var afterMutation: (String, String) => Unit = (_, _) => ()
  private val seam = new UnitSeam {
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
      val a = work(unit)
      beforeCommit(name, unit)
      a
    }
    def left(name: String): Unit = if (name == MongoPiecesPreparation.Checkpoint) committed()
    def part(part: StagedPart): Unit = ()
  }
  private val hooks = MongoSearchUnits.Hooks((ns, op) => afterMutation(ns, op), () => ())
  private val prepare = MongoPiecesPreparation.Hooks(lane = lane =>
    if (legacyOnly) PiecesFillFixture.noPreparation(lane) else trace.fold(lane)(_.lane(lane)))
  private val switching = MongoPiecesSwitch.Hooks(install = install => if (!legacyOnly) install())
  private var runtime = database.store()
  runtime.direct.prepare()
  MongoRetrieval.initialize(runtime)
  private val journal = MongoPiecesJournalDocs.collection
  runtime.direct.ensure(journal.name, journal.indexes)

  private def open(store: MongoStore, bounds: UnitBounds): MongoStorage = MongoStorage.withSearchUnits(store, config, catalog,
    Limits.production.copy(unit = bounds), seam, hooks, MongoFilePlacement.Native, prepare, switching)
  private var active = open(runtime, Limits.production.unit)
  active.start(ArchiveDeclaration.of(config, catalog), _ => ())
  private var upkeepLane = new MongoPiecesUpkeep(active, sweepBudget)

  def archive: MongoStorage = active
  def search: MongoSearchUnits = active.searchUnits.get
  def upkeep: MongoPiecesUpkeep = upkeepLane
  def restart(bounds: UnitBounds): Unit = {
    runtime.close()
    runtime = database.db.store(ServerSuite.Limits.copy(unitDocuments = bounds.documents, unitIndexEntries = bounds.indexEntries))
    active = open(runtime, bounds)
    upkeepLane = new MongoPiecesUpkeep(active, sweepBudget)
  }
  def restart(): Unit = restart(Limits.production.unit)

  def purge(id: UUID): Unit = MongoAccountHooks.purge(archive, id)
  def claim(): Claim = archive.claim(Set(config.profile), ClaimScope.Owner(Owner), 300).get
  def staged(claim: Claim): UUID = archive.reading(StagedDocs.get(_, claim.jobId, claim.runId)).get.generation
  def legacyPublication(work: => Boolean): Boolean = { legacyOnly = true; try work finally legacyOnly = false }
  def traceCarry(t: PiecesCarryFixture.Trace)(work: => Boolean): Boolean = { trace = Some(t); try work finally trace = None }
  def afterCommit(action: () => Unit)(work: => Boolean): Boolean = { committed = action; try work finally committed = () => () }
  def read[A](work: PublicationPieces => A): A = archive.reading(unit => work(new MongoPublicationPieces(unit, archive.standing(unit, _))))
  def readIndex[A](work: (RetrievalReads, RetrievalReads) => A): A = search.readForFill((_, _, pieces, heads) => work(pieces, heads))
  def joined[A](work: (Journal, RetrievalUnit) => A): A = search.writeJoined(MongoSearchUnits.Switches.Facts) { (native, _, pieces, _) =>
    work(MongoPiecesJournal.write(native), pieces)
  }
  def latest(key: Key): Option[PiecesPreparationJournal.Attempt] = search.readForFill((native, _, _, _) => MongoPiecesJournal.read(native).latest(key))
  def cursors: (Long, Long) = readIndex((p, h) => p.collectionCheckpoint -> h.collectionCheckpoint)
  def journalRows = database.db.rows(journal.name)
  def indexRows = database.db.rows(MongoRetrieval.Staged)
  def piecePrefix(ns: Namespace): String = s"b/${Base64.getUrlEncoder.withoutPadding().encodeToString(ns.label.getBytes(UTF_8))}/"
}
