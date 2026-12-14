package chronicle.storage.clickhouse

import chronicle.PiecesFillContract
import java.lang.management.ManagementFactory

/** The whole published-fill contract on the real ClickHouse fill, as several classes that select its cases by name prefix;
  * the last takes every case that no other selects. */
sealed abstract class ClickHouseFillLegTest private[clickhouse] (part: Option[ClickHouseFillLegTest.Part])
    extends PiecesFillContract(ClickHouseFillLegFixture) {
  override val munitTimeout = ClickHouseAdapter.LegBound

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseFillLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"fill leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"fill leg end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHouseFillLegTest.Part.*

final class ClickHouseFillLegPublicationTest extends ClickHouseFillLegTest(Some(Publication))
final class ClickHouseFillLegLossTest extends ClickHouseFillLegTest(Some(Loss))
final class ClickHouseFillLegLayoutTest extends ClickHouseFillLegTest(Some(Layout))
final class ClickHouseFillLegWalkTest extends ClickHouseFillLegTest(Some(Walk))
final class ClickHouseFillLegHoldsTest extends ClickHouseFillLegTest(Some(Holds))
final class ClickHouseFillLegRemainderTest extends ClickHouseFillLegTest(None)

private object ClickHouseFillLegTest {
  enum Part(val prefixes: List[String]) {
    case Publication extends Part(List("a prepared ordinary", "Piece: fill serves", "an inherited published", "a not-indexable", "a purge detaches", "a later ordinary"))
    case Loss extends Part(List("losing the final", "a lost install", "a different count limit", "a fill fault with"))
    case Layout extends Part(List("a published tag seek", "overlapping membership", "a layout with pieces", "a fill seeks and folds"))
    case Walk extends Part(List("walk ", "two overlapping fills"))
    case Holds extends Part(List("Count: omission", "Vector: omission", "Piece: omission", "StoredForm: held", "IndexingDisabled: held",
      "OwnerDisabled: held", "EmbeddingSpace: held", "a legacy profile", "a retained same-space", "a registered annotation"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
