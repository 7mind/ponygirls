package chronicle.storage.clickhouse

import chronicle.EmbeddingSpaceStartContract
import java.lang.management.ManagementFactory

sealed abstract class ClickHouseSpaceStartLeg private[clickhouse] (part: Option[ClickHouseSpaceStartLeg.Part])
    extends EmbeddingSpaceStartContract(ClickHouseManifestSearchFixture) {
  override final def munitTests() = super.munitTests().filter(test => ClickHouseSpaceStartLeg.Part.of(test.name) == part)

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeAll(): Unit = {
    super.beforeAll()
    munitTests().foreach(test => println(s"${getClass.getSimpleName}: ${test.name}"))
  }
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse space start case start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"ClickHouse space start case end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHouseSpaceStartLeg.Part.*

final class ClickHouseSpaceStartLegMatrixTest extends ClickHouseSpaceStartLeg(Some(Matrix))
final class ClickHouseSpaceStartLegThirdTest extends ClickHouseSpaceStartLeg(Some(Third))
final class ClickHouseSpaceStartLegReturnTest extends ClickHouseSpaceStartLeg(Some(Return))
final class ClickHouseSpaceStartLegReseedTest extends ClickHouseSpaceStartLeg(Some(Reseed))
final class ClickHouseSpaceStartLegSearchTest extends ClickHouseSpaceStartLeg(Some(Search))
final class ClickHouseSpaceStartLegTest extends ClickHouseSpaceStartLeg(None)

private object ClickHouseSpaceStartLeg {
  enum Part(val prefix: String) {
    case Matrix extends Part("U7.R4,")
    case Third extends Part("U7.R24, a third space")
    case Return extends Part("U7.R24, a return")
    case Reseed extends Part("U7.R15:")
    case Search extends Part("N30:")
  }
  object Part {
    // The complement owns any new prefix until it gets a dedicated suite.
    def of(name: String): Option[Part] = values.find(part => name.startsWith(part.prefix))
  }
}
