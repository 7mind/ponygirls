package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.management.ManagementFactory
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RecordingWire, UnitLimits}
import ponygirls.retrieval.{RetrievalReads, RetrievalUnit}

private[clickhouse] final class ClickHouseSearchAdmissionFixture(fixture: ClickHouseFixture, bounds: UnitLimits) {
  import ClickHouseSearchAdmission.{CensusCharge, Observer, ReplyBudget}

  private val charge = new AtomicReference[Option[CensusCharge]](None)
  private val fence = new AtomicReference[Option[() => Unit]](None)
  val meter = new ActivityReadWire(fixture.db.wire())
  val wire = new RecordingWire(meter)
  val engine: ClickHouseEngine = fixture.over(_ => wire, bounds)
  private val limits = StorageLimits.of(Engines.config(fixture.db, bounds))
  val clock: Clock = Clock.systemUTC()
  def handle(config: Config): ClickHouseStorage = ClickHouseStorage.withHeadWrites(engine, config,
    IndexProfileCatalog.current(config), global, limits, UnitSeam.none, None, () => ())
  def independent(config: Config): ClickHouseStorage = fixture.storage(fixture.engine(), config)
  def search(storage: ClickHouseStorage): ClickHouseSearchUnits = storage.searchUnits.get
  def port(storage: ClickHouseStorage, observer: ClickHouseStorage, config: Config): SearchUnits = new SearchUnits {
    private val reads = reader(observer, config, () => fence.getAndSet(None).foreach(_()))
    def read[A](work: (AccountReading, RetrievalReads, RetrievalReads) => A): A = reads.read(work)
    def write[A](work: (AccountUnit, RetrievalUnit, RetrievalUnit) => A): A = search(storage).write(work)
  }
  def lastCharge: CensusCharge = charge.get().get
  def observing[A](storage: ClickHouseStorage, after: (String, String) => Unit, budget: Option[ReplyBudget])(run: => A): A =
    storage.accountUnits.observingAdmission(Observer(after, measured => charge.set(Some(measured)), budget))(run)
  def reader(storage: ClickHouseStorage, config: Config, beforeFence: () => Unit): ClickHouseSearchUnits =
    new ClickHouseSearchUnits(storage, IndexProfileCatalog.current(config).preferred, beforeFence)
  def beforeFence[A](run: => A)(pause: () => Unit): A = {
    require(fence.compareAndSet(None, Some(pause)), "fixture fence already held")
    try run finally fence.set(None)
  }
  def start(storage: ClickHouseStorage, config: Config, report: String => Unit): Unit =
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), report)
  def auth(storage: ClickHouseStorage, config: Config): Auth =
    Auth.over(storage.accounts, storage.mutations, config, new JobBudget(JobLimits.production, clock), clock)
}

/** Load at the beginning and end of each run, alongside the cases' unmodified JUnit timings. */
private[clickhouse] trait ClickHouseAdmissionLoad extends munit.FunSuite {
  private val os = ManagementFactory.getOperatingSystemMXBean
  private var beforeLoad = 0d
  override def beforeEach(context: munit.BeforeEach): Unit = {
    super.beforeEach(context)
    beforeLoad = os.getSystemLoadAverage
  }
  override def afterEach(context: munit.AfterEach): Unit = try {
    println(f"ClickHouse admission '${context.test.name}': load $beforeLoad%.2f -> ${os.getSystemLoadAverage}%.2f (1 min)")
  } finally super.afterEach(context)
}
