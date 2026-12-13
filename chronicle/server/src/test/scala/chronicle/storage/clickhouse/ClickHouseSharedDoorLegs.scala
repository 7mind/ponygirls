package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import scala.concurrent.duration.Duration

private object ClickHouseSharedDoorAdapter extends StoreAdapter {
  override val parts: Set[StorePart] = ClickHouseAdapter.parts + StorePart.Archive
  override def lastPhase: Boolean = ClickHouseAdapter.lastPhase
  override def caseBound(own: Duration): Duration = ClickHouseAdapter.caseBound(own)
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = ClickHouseAdapter.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = ClickHouseAdapter.hints(seed)(run)
  def store(config: Config)(run: ContractStore => Unit): Unit =
    ManifestArchiveClickHouseFixture(config)(fixture => run(new ClickHouseSharedDoorStore(fixture)))
}

private final class ClickHouseSharedDoorStore(fixture: ManifestArchiveClickHouseFixture) extends ContractStore {
  private val joined = fixture.store
  export joined.{search as _, under as _, disable as _, enable as _, *}
  lazy val search: SearchIndex = fixture.mcpSearch()
  def under(declared: Config): ContractStore = new ClickHouseSharedDoorStore(fixture.restart(declared))

  // Use the same joined projection update as ChronicleSessions.updated, not the legacy native-only hook.
  def disable(user: String): Unit = setEnabled(user, false)
  def enable(user: String): Unit = setEnabled(user, true)
  private def setEnabled(user: String, enabled: Boolean): Unit = accounts.write { unit =>
    val credential = unit.taken(user).getOrElse(throw DomainError("test", "the account projection is missing"))
    Check(unit.updated(user, credential, enabled), "test", "the account projection was not updated")
  }
}

private trait ClickHouseSharedDoorLoads extends munit.FunSuite {
  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse shared door start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"ClickHouse shared door end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

sealed abstract class EmbeddingSpaceSearchCommonClickHouseSuite private[clickhouse] (partition: Option[EmbeddingSpaceSearchCommonClickHouseSuite.Part])
    extends EmbeddingSpaceSearchCommonContract(ClickHouseSharedDoorAdapter) with ClickHouseSharedDoorLoads {
  override final def munitTests() = super.munitTests().filter(test => EmbeddingSpaceSearchCommonClickHouseSuite.Part.of(test.name) == partition)
}

private object EmbeddingSpaceSearchCommonClickHouseSuite {
  enum Part(val prefix: String) {
    case Standing extends Part("N")
    case Retry extends Part("WR")
    case MassRetry extends Part("MR")
  }
  object Part {
    // Any case outside the dedicated prefixes belongs to Rest.
    def of(name: String): Option[Part] = values.find(part => name.startsWith(part.prefix))
  }
}

import EmbeddingSpaceSearchCommonClickHouseSuite.Part

final class EmbeddingSpaceSearchCommonClickHouseNTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.Standing))
final class EmbeddingSpaceSearchCommonClickHouseWRTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.Retry))
final class EmbeddingSpaceSearchCommonClickHouseMRTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.MassRetry))
final class EmbeddingSpaceSearchCommonClickHouseRestTest extends EmbeddingSpaceSearchCommonClickHouseSuite(None)
