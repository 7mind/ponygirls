package ponygirls.retrieval.clickhouse {

import ponygirls.clickhouse.{KeyRange, ReadView, Row}
import ponygirls.retrieval.{RetrievalError, UnavailableReason}

/** Test-only structural readback of both Manifest namespaces, including roots without installed heads. */
object ChronicleTransitionCensus {
  // The contract plants only a few publications with hundreds of pieces. This is a fixture census bound,
  // not a store limit. A full lookahead (or the engine's typed answer refusal) fails the observation.
  private val RowsPerPrefix = 4096
  private val kinds = ManifestRows.Kinds ++ Vector(Names.AdmissionEnabled, Names.AdmissionMembership)

  def read(view: ReadView, namespaces: Vector[String]): Vector[Row] = {
    val keys = namespaces.map(Names.base64)
    val markers = keys.map(Names.Rule -> _)
    // Each KeyRange visits the whole encoded namespace/kind prefix, including all its versions and granules.
    val ranges = for (key <- keys; kind <- kinds) yield KeyRange(kind, key + "/", None, RowsPerPrefix + 1, reverse = false)
    val found = view.getAll(markers, ranges)
    if (found.rows.exists(_.isEmpty) || found.ranges.exists(_.size > RowsPerPrefix))
      throw RetrievalError.unavailable(UnavailableReason.Incomplete)
    // Range rows include the immutable physical part names, not only the installed pin or its digest.
    found.rows.flatten ++ found.ranges.flatten
  }
}
}

package chronicle.storage.clickhouse {

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationContract.{Owner, ReaderFault, Step, SwitchStop, TransitionJob}
import chronicle.PiecesPreparationJournal.{Attempt, Journal, Key, Receipt}
import chronicle.api.{ContentView, JobState}
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.ReadView
import ponygirls.retrieval.{Incarnation, RetrievalReads, RetrievalUnit}
import ponygirls.retrieval.clickhouse.ChronicleTransitionCensus
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

private[clickhouse] final class ClickHousePiecesTransitionFixture(database: ClickHouseFixture, config: Config)
    extends ClickHousePiecesUpkeepFixture(database, config, ClickHousePiecesTransitionFixture.UnusedCollectionSteps)
    with PiecesPreparationContract.Fixture {
  import ClickHousePiecesTransitionFixture.*
  import munit.Assertions.*

  def preparation: PiecesPreparationContract.Fixture = this

  private val clock = Clock.systemUTC()
  private val faults = new StoreFaults
  private var redeployed = Option.empty[ClickHouseStorage]
  private var observing = false

  // Distinct handles over the same owning engine: the callback runs after the old writer has left,
  // so a competing block can commit before the old caller resumes. No collector is started.
  private def open(settings: Config, catalog: IndexProfileCatalog, seam: UnitSeam): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(owningEngine, settings, catalog, global, database.limits, seam, None, () => ())
  private lazy val other = open(config, IndexProfileCatalog.current(config), faults)

  private def publishing(store: ClickHouseStorage): SessionArchive = new ForwardingArchive(store) {
    override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = store.publishWithPieces(claim, rows)
  }
  lazy val competing: SessionArchive = publishing(other)

  private def auth(store: ClickHouseStorage, settings: Config): Auth =
    Auth.over(store.accounts, store.mutations, settings, new JobBudget(JobLimits.production, clock), clock)
  def transitionAuth: Auth = auth(other, config)
  def startTransitionProfile(settings: Config): (SessionArchive, Auth) = {
    require(!observing && redeployed.isEmpty, "start the new deployment before observing its actions")
    val catalog = IndexProfileCatalog.current(settings)
    val next = open(settings, catalog, UnitSeam.none)
    next.start(ArchiveDeclaration.of(settings, catalog), _ => ())
    redeployed = Some(next)
    publishing(next) -> auth(next, settings)
  }

  def readTransition[A](work: (Journal, RetrievalReads, RetrievalReads, AnyRef) => A): A =
    owningStorage.searchUnits.get.readSnapshot { (view, _, pieces, heads) =>
      val drafts = ChronicleTransitionCensus.read(view, Namespaces)
      val reading = ClickHousePiecesJournal.read(view)
      val journal = new Journal {
        // Each read is confined to the requested (session, candidate) key prefix of the same snapshot.
        export reading.{history, latest}
        def openCount(key: Key): Int = outsideTransition
        def replacement(key: Key, fill: Boolean, version: String, life: Incarnation): Option[Attempt] = outsideTransition
        def record(attempt: Attempt, replaced: Option[Attempt]): Unit = outsideTransition
        def switched(attempt: Attempt, receipt: Receipt): Unit = outsideTransition
      }
      work(journal, pieces, heads, drafts)
    }

  def observeTransitionWrites[A](observe: (String, String) => Unit)(work: => A): A = {
    require(!observing, "a transition observation is already open")
    val handles = List(owningStorage, other) ++ redeployed.toList
    observing = true
    try handles.foldRight(() => work) { (store, run) =>
      () => store.accountUnits.observingRetrievalMutations(observe)(run())
    }() finally observing = false
  }

  def checkObservation(): Unit = {
    val seen = new ConcurrentLinkedQueue[(String, String)]
    def matched(): Unit = other.searchUnits.get.write { (_, pieces, heads) =>
      pieces.setAdmissionEnabled(Owner, true)
      heads.setAdmissionEnabled(Owner, true)
    }
    val before = other.reading(_.head)
    observeTransitionWrites((namespace, op) => { seen.add(namespace -> op); () })(matched())
    matched()
    assertEquals(other.reading(_.head), before, "the idempotent admission writes committed no rows")
    assertEquals(seen.iterator().asScala.toVector, Namespaces.map(_ -> "setAdmissionEnabled"))
  }

  private def stored(view: ReadView, id: UUID): StoredJob = {
    val kind = JobRows.kind
    view.get(kind.name, kind.key(id)).map(row => JobRows.value(kind, row.body)).getOrElse(Stored.broken(kind))
  }
  def job(id: UUID): JobState = other.reading(stored(_, id).state)
  def verdict(id: UUID): Option[String] = other.reading(stored(_, id).error)
  def transitionJob(id: UUID): TransitionJob = other.reading { view =>
    val j = stored(view, id)
    TransitionJob(j.state, j.run, j.fence, j.indexingEpoch, j.until.map(ClickHouseJobTimes.instant))
  }

  private def positionEnd(claim: Claim, state: JobState, offset: FiniteDuration): Unit = other.writing { view =>
    val job = stored(view, claim.jobId)
    assert(ClickHousePiecesSwitch.bound(claim, job) && job.owner == claim.owner && job.targetEpoch == claim.targetEpoch &&
      job.state == state && job.until.nonEmpty, "the named claim does not own this lease or hold")
    JobRows.put(view, job.copy(until = Some(ClickHouseJobTimes.fromMillis(Math.addExact(view.stamp, offset.toMillis)))))
  }
  def expire(claim: Claim): Unit = positionEnd(claim, JobState.Running, PastEnd)
  def positionTransitionHold(claim: Claim, pastEnd: Boolean): Unit =
    positionEnd(claim, JobState.Queued, if (pastEnd) PastEnd else FutureEnd)
  def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A = {
    val operation = if (provider) StoreOperation.HoldProvider else StoreOperation.HoldTransient
    faults.arm(StoreFault(operation, StorageFailureClass.Unavailable, FaultEffect.Lost, 1))
    work(competing)
  }
  def indexing(on: Boolean): Unit = other.accounts.write { unit =>
    unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy)
      .setChoice(Owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
    ()
  }

  // These entrances belong to the separate preparation, fill and verification suites.
  def legacy(id: UUID, text: String): List[(ContentView, UUID)] = outsideTransition
  def removedTagsPage(work: => Boolean): Boolean = outsideTransition
  def interrupted(step: Step, nth: Int)(work: => Boolean): Boolean = outsideTransition
  def withoutIndexInstall(work: => Boolean): Boolean = outsideTransition
  def withoutPreparation(work: => Boolean): Boolean = outsideTransition
  def fill(session: UUID, limit: Int): PiecesFill.Outcome = outsideTransition
  def fillFrom(archive: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = outsideTransition
  def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = outsideTransition
  def verifyLane(candidate: SessionArchive, settings: Config): SearchVerify.Lane = outsideTransition
  def verifyWrite[A](work: (RetrievalUnit, RetrievalUnit) => A): A = outsideTransition
  def verifyOwners: OwnerMutations = outsideTransition
  def shared: SearchIndex = outsideTransition
  def purgeFilled(session: UUID): Unit = outsideTransition
  def retireFilled(generation: UUID): Unit = outsideTransition
  def addFillTail(key: Key): Unit = outsideTransition
  def overlapFillOrigins(origin: Key, current: Key): Unit = outsideTransition
  def attemptsUsed(job: UUID): Int = outsideTransition
  def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean = outsideTransition
  def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean = outsideTransition
  def limitCount(limit: Int)(work: => Boolean): Boolean = outsideTransition
  def refuseSingleton(work: => Boolean): Boolean = outsideTransition
  def reindex: OwnerReindex = outsideTransition
  def retirements: Int = outsideTransition
  def heldIndex[A](work: RetrievalUnit => A): A = outsideTransition
  def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean = outsideTransition
  def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean = outsideTransition
  def byteCeiling: Boolean = outsideTransition
  def overlapping[A](current: Claim)(work: => A): A = outsideTransition
  def sweep(claim: Claim): Unit = outsideTransition
  def retarget(profile: String, epoch: Long): Unit = outsideTransition
  def abandoned(key: Key): Boolean = outsideTransition
}

private object ClickHousePiecesTransitionFixture {
  private val Namespaces = Vector(SessionProjection.piecesNamespace, SessionProjection.headsNamespace)
  private val UnusedCollectionSteps = 1
  private val PastEnd = -1.second
  private val FutureEnd = 10.minutes
  private def outsideTransition: Nothing = throw new UnsupportedOperationException("not a job-transition fixture operation")
}
}
