package chronicle.storage.clickhouse

import chronicle.SearchVerifyContract
import java.lang.management.ManagementFactory

/** The whole ordinary-verification contract on the real ClickHouse verifier, as several classes that select its cases by
  * name prefix; the last takes every case that no other selects. The two page-crossing cases and the displaced receipt
  * stand alone because they publish or ingest a whole page of records. */
sealed abstract class ClickHouseVerifyLegTest private[clickhouse] (part: Option[ClickHouseVerifyLegTest.Part])
    extends SearchVerifyContract(ClickHouseVerifyLegFixture) {
  override val munitTimeout = ClickHouseAdapter.LegBound

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseVerifyLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"verify leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"verify leg end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHouseVerifyLegTest.Part.*

final class ClickHouseVerifyLegHoldsTest extends ClickHouseVerifyLegTest(Some(Holds))
final class ClickHouseVerifyLegHeadsTest extends ClickHouseVerifyLegTest(Some(Heads))
final class ClickHouseVerifyLegPiecesTest extends ClickHouseVerifyLegTest(Some(Pieces))
final class ClickHouseVerifyLegReceiptsTest extends ClickHouseVerifyLegTest(Some(Receipts))
final class ClickHouseVerifyLegAdmissionTest extends ClickHouseVerifyLegTest(Some(Admission))
final class ClickHouseVerifyLegPagesTest extends ClickHouseVerifyLegTest(Some(Pages))
final class ClickHouseVerifyLegMovingTest extends ClickHouseVerifyLegTest(Some(Moving))
final class ClickHouseVerifyLegDisplacedReceiptTest extends ClickHouseVerifyLegTest(Some(DisplacedReceipt))
final class ClickHouseVerifyLegDisplacementTest extends ClickHouseVerifyLegTest(Some(Displacement))
final class ClickHouseVerifyLegRemainderTest extends ClickHouseVerifyLegTest(None)

private object ClickHouseVerifyLegTest {
  enum Part(val prefixes: List[String]) {
    case Holds extends Part(List("a published session held by"))
    case Heads extends Part(List("tombstone-live", "head-", "orphan:"))
    case Pieces extends Part(List("pieces-"))
    case Receipts extends Part(List("receipt-"))
    case Admission extends Part(List("admission-", "a real membership"))
    case Pages extends Part(List("piece readback passes"))
    case Moving extends Part(List("plain verification reads no pieces"))
    case DisplacedReceipt extends Part(List("a receipt finding displaced"))
    case Displacement extends Part(List("an orphan displaced", "an extra edge displaced", "fresh second looks"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
