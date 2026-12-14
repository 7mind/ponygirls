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
  protected def ties(a: SessionArchive, generation: UUID, count: Int): Vector[Option[Int]] = ClickHouseHeldSwitchLegFixture.ties(a, generation, count)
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

/** The lane's record of its own returned calls lives with the lane instance and names the nonce of the row it wrote. After a lost
  * reply, a recovery read on another (fresh) instance has none and refuses at once; and on the same instance a row of the recorded
  * content under another nonce is not this call's receipt. In both the original failure stands and nothing is acknowledged. */
final class ClickHouseHeldSwitchLegFreshLaneTest extends munit.FunSuite {
  import ClickHouseHeldInstallFixture.*
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def lostAfterCommit(reading: (Earlier, ClickHouseHeldRestoreSwitch) => ClickHouseHeldRestoreSwitch, between: (Earlier, UUID) => Unit): Unit = ClickHouseFixture { f =>
    val w = world(f); val (key, _) = w.root(1); val e = new Earlier(f, w)
    val id = key.session; val h = e.seal(id)
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new java.io.IOException("install reply lost"))
    val calling = e.lane(); val recovering = reading(e, calling)
    val split = new HeldRestoreSwitch.Lane {
      def preparation = calling.preparation
      def write[A](id: UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = { calling.write(id)(work); between(e, id); throw lost }
      def read[A](id: UUID, ended: Option[String])(work: HeldRestoreSwitch.Read => A): A = recovering.read(id, ended)(work)
    }
    val failure = intercept[StorageFailure](new HeldRestoreSwitch(split).install(h))
    assert(failure eq lost)
    assert(failure.getSuppressed.exists(_.isInstanceOf[ClickHouseHeldRestoreSwitch.NoExclusion]), "the recovery read did not refuse")
    assert(e.point(id).head.nonEmpty, "the install was not committed")
  }

  test("a recovery read on a fresh lane after a lost reply refuses, and the original uncertainty stands") {
    lostAfterCommit((e, _) => e.lane(), (_, _) => ())
  }

  test("a row of the recorded content under another nonce is not the receipt the lane wrote") {
    lostAfterCommit((_, same) => same, (e, id) => {
      val before = e.row(id)
      e.storage.writing { view =>
        val entry = ClickHouseHeldRestoreJournal.readEntry(view, id).get
        view.put(entry.copy(columns = entry.columns.copy(s1 = UUID.randomUUID().toString)))
      }
      assertEquals(e.row(id), before)
    })
  }
}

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
