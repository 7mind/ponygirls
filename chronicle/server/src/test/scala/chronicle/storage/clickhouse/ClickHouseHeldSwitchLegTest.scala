package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID

/** The whole held-switch contract on the real ClickHouse switch, as several classes that select its cases by name prefix;
  * the last takes every case that no other selects. */
sealed abstract class ClickHouseHeldSwitchLegTest private[clickhouse] (part: Option[ClickHouseHeldSwitchLegTest.Part])
    extends HeldRestoreSwitchContract(ClickHouseHeldSwitchLegFixture.backend) {
  override val munitTimeout = ClickHouseAdapter.LegBound

  protected def lane(a: SessionArchive): HeldRestoreSwitch.Lane = ClickHouseHeldSwitchLegFixture.lane(a)
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture = ClickHouseHeldSwitchLegFixture.mixed(a)
  protected def ties(a: SessionArchive, generation: UUID, count: Int): Vector[Option[Int]] = ClickHouseHeldSwitchLegFixture.ties(a, generation)
  protected def contest(f: PiecesPreparationContract.Fixture, a: SessionArchive, trace: PiecesCarryFixture.Trace, c: Claim): Boolean =
    ClickHouseHeldSwitchLegFixture.contest(a, next, trace, c, PiecesPreparationContract.rows(c, 2, List(3d, 4d, 0d)))

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseHeldSwitchLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  private val started = new ThreadLocal[Long]
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    started.set(System.nanoTime())
    println(f"held switch leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"held switch leg end (load ${os.getSystemLoadAverage}%.2f, ${(System.nanoTime() - started.get) / 1e9}%.1f s): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHouseHeldSwitchLegTest.Part.*

final class ClickHouseHeldSwitchLegMixedTest extends ClickHouseHeldSwitchLegTest(Some(Mixed))
final class ClickHouseHeldSwitchLegLossTest extends ClickHouseHeldSwitchLegTest(Some(Loss))
final class ClickHouseHeldSwitchLegPublicationTest extends ClickHouseHeldSwitchLegTest(Some(Publication))
final class ClickHouseHeldSwitchLegRaceTest extends ClickHouseHeldSwitchLegTest(Some(Race))
final class ClickHouseHeldSwitchLegRemainderTest extends ClickHouseHeldSwitchLegTest(None)

private object ClickHouseHeldSwitchLegTest {
  enum Part(val prefixes: List[String]) {
    case Mixed extends Part(List("receipt alone", "head only before"))
    case Loss extends Part(List("lost switch reply", "an unavailable fresh"))
    case Publication extends Part(List("Piece/", "the installed child"))
    case Race extends Part(List("competing ordinary"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
