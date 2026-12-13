package chronicle.storage.clickhouse

import chronicle.*
import chronicle.PiecesPreparationContract.{ReaderFault, Step, SwitchStop, TransitionJob}
import chronicle.PiecesPreparationJournal.{Journal, Key}
import chronicle.api.{ContentView, JobState}
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.retrieval.{RetrievalReads, RetrievalUnit}

final class ClickHousePiecesProductCollectionTest extends PiecesCollectionContract(ClickHousePiecesProductCollectionTest.Backend) {
  private def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse product collection start (load $load%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = {
    println(f"ClickHouse product collection end (load $load%.2f): ${context.test.name}")
    super.afterEach(context)
  }
}

private object ClickHousePiecesProductCollectionTest {
  object Backend extends PiecesCollectionContract.Backend {
    def use(config: Config, budget: Int)(work: PiecesCollectionContract.Store => Unit): Unit = ClickHouseFixture { database =>
      val fixture = new CollectionCase(database, config, budget)
      try { fixture.initialize(); work(fixture) } finally fixture.close()
    }
  }
  private final class CollectionCase(database: ClickHouseFixture, config: Config, steps: Int)
      extends ClickHousePiecesUpkeepFixture(database, config, steps) with PiecesPreparationContract.Fixture {
    def preparation: PiecesPreparationContract.Fixture = this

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
