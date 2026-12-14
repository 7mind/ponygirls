package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID

/** The whole omission contract (its 13 common cases) on ClickHouse, as several classes that select its cases by name
  * prefix; the last takes every case that no other selects. The two cases of `SeparatelyStoredHeldOmissionMapping`
  * are not mixed in: this store derives the origin pin and the target authority from the seal inputs. */
sealed abstract class ClickHouseHeldOmissionLegTest private[clickhouse] (part: Option[ClickHouseHeldOmissionLegTest.Part])
    extends HeldOmissionContract(ClickHouseHeldOmissionLegFixture, ClickHouseHeldOmissionLegFixture) {
  import PiecesPreparationContract.{Fixture as PublicationFixture, rows}
  private val fixture = ClickHouseHeldOmissionLegFixture
  override val munitTimeout = ClickHouseAdapter.LegBound

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseHeldOmissionLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  private var started = 0L
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    started = System.nanoTime()
    println(f"held omission leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"held omission leg end (load ${os.getSystemLoadAverage}%.2f, ${(System.nanoTime() - started) / 1e9}%.1f s): ${context.test.name}")
  } finally super.afterEach(context)

  protected def lane(a: SessionArchive): HeldRestoreSwitch.Lane = fixture.lane(a)
  protected def reconciliation(a: SessionArchive): HeldOmissionReconcile.Lane = fixture.reconciliation(a)
  protected def holdWriter(a: SessionArchive, id: UUID)(work: => Unit): Unit = fixture.holdWriter(a, id)(work)
  protected def omitted(f: PublicationFixture, a: SessionArchive, c: Claim): Boolean = fixture.omit(a, c, rows(c, 1, List(3d, 4d, 0d)))
  protected def lose(f: PublicationFixture, a: SessionArchive, c: Claim, commit: Boolean, failure: StorageFailure)(ended: () => Unit): Boolean =
    fixture.lose(a, commit, failure, ended)(omitted(f, a, c))
  protected def changePublishedCount(a: SessionArchive, id: UUID, generation: UUID, before: Int, after: Int): Unit =
    fixture.changePublishedCount(a, id, generation, before, after)
}

import ClickHouseHeldOmissionLegTest.Part.*

final class ClickHouseHeldOmissionLegRecoveryTest extends ClickHouseHeldOmissionLegTest(Some(Recovery))
final class ClickHouseHeldOmissionLegAuthorityTest extends ClickHouseHeldOmissionLegTest(Some(Authority))
final class ClickHouseHeldOmissionLegRemainderTest extends ClickHouseHeldOmissionLegTest(None)

private object ClickHouseHeldOmissionLegTest {
  enum Part(val prefixes: List[String]) {
    case Recovery extends Part(List("omission reply lost", "a changed held receipt", "a writer still holding"))
    case Authority extends Part(List("missing receipt", "birth cannot", "life cannot", "metadata cannot", "an intact installed receipt"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
