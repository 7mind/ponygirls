package chronicle.storage.clickhouse

import chronicle.PiecesSweepContract
import java.lang.management.ManagementFactory
import scala.concurrent.duration.*

/** `PiecesSweepContract` whole (39 cases), as classes by case-name prefix; the last takes every case no other class selects. */
sealed abstract class ClickHouseSweepLegTest private[clickhouse] (part: Option[ClickHouseSweepLegTest.Part])
    extends PiecesSweepContract(ClickHouseSweepLegFixture) {
  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseSweepLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"sweep leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"sweep leg end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHouseSweepLegTest.Part.*

final class ClickHouseSweepLegTokensTest extends ClickHouseSweepLegTest(Some(Tokens)) {
  // PROVISIONAL (ruling F, 14 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout = 35.minutes
}
final class ClickHouseSweepLegOmissionsTest extends ClickHouseSweepLegTest(Some(Omissions)) {
  // PROVISIONAL (ruling F, 14 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout = 35.minutes
}
final class ClickHouseSweepLegBurstTest extends ClickHouseSweepLegTest(Some(Burst)) {
  // PROVISIONAL (ruling F, 14 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout = 35.minutes
}
final class ClickHouseSweepLegMovingTest extends ClickHouseSweepLegTest(Some(Moving)) {
  // PROVISIONAL (ruling F, 14 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout = 35.minutes
}
final class ClickHouseSweepLegVerificationTest extends ClickHouseSweepLegTest(Some(Verification)) {
  // PROVISIONAL (ruling F, 14 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout = 35.minutes
}
final class ClickHouseSweepLegClosingTest extends ClickHouseSweepLegTest(Some(Closing)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHouseSweepLegLiveTest extends ClickHouseSweepLegTest(Some(Live)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHouseSweepLegLostTest extends ClickHouseSweepLegTest(Some(Lost)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHouseSweepLegNeverPublishedTest extends ClickHouseSweepLegTest(Some(NeverPublished)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHouseSweepLegWrapTest extends ClickHouseSweepLegTest(Some(Wrap)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHouseSweepLegAnchorsTest extends ClickHouseSweepLegTest(Some(Anchors)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHouseSweepLegRefusalsTest extends ClickHouseSweepLegTest(Some(Refusals)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHouseSweepLegComplementTest extends ClickHouseSweepLegTest(None) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}

private object ClickHouseSweepLegTest {
  enum Part(val prefixes: List[String]) {
    case Tokens extends Part(List("swept Tokens"))
    case Omissions extends Part(List("swept Omissions"))
    case Burst extends Part(List("a burst without maintenance"))
    case Moving extends Part(List("a source whose incarnation keeps moving"))
    case Verification extends Part(List("verification is clean"))
    case Closing extends Part(List("a failed job", "a fenced job", "a reclaimed job"))
    case Live extends Part(List("live "))
    case Lost extends Part(List("lost "))
    case NeverPublished extends Part(List("never-published"))
    case Wrap extends Part(List("the cursor wraps", "open retirement", "a budget-one sweep"))
    case Anchors extends Part(List("an omission prunes", "a detached historical", "a tombstone prunes", "the first publication withdrawing"))
    case Refusals extends Part(List("a refusing port", "purge has already", "a pending switch", "a claimed omission"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
