package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID

/** The whole held fill walk contract (its 21 cases) on the real ClickHouse walk and the real held verifier, as several
  * classes that select its cases by name prefix; the last takes every case that no other selects. The contract's own names
  * are the cases' names. */
sealed abstract class ClickHouseHeldWalkLegTest private[clickhouse] (part: Option[ClickHouseHeldWalkLegTest.Part])
    extends HeldFillWalkContract(ClickHouseHeldWalkLegFixture) {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val leg = ClickHouseHeldWalkLegFixture

  protected def lane(a: SessionArchive): HeldFillWalk.Lane = leg.lane(a)
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture = ClickHouseHeldSwitchLegFixture.mixed(a)
  protected def nativePointer(a: SessionArchive, id: UUID): Option[UUID] = leg.nativePointer(a, id)
  protected def postingPresent(a: SessionArchive, id: UUID): Boolean = leg.postingPresent(a, id)
  protected def generationRetired(a: SessionArchive, generation: UUID): Boolean = leg.generationRetired(a, generation)
  protected def dropPosting(a: SessionArchive, id: UUID): Unit = leg.dropPosting(a, id)
  protected def rawClearPointer(a: SessionArchive, id: UUID): Unit = leg.rawClearPointer(a, id)
  protected def installForeign(f: PiecesPreparationContract.Fixture, plant: HeldMixedInstallFixture.ForeignInstall): Unit = leg.installForeign(f, plant)
  override protected def runVerification(reading: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit])
    (report: HeldSearchVerify.Finding => Unit): IO[Boolean] = leg.verify(reading, beforeSecondLook)(report)

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseHeldWalkLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  private val started = new ThreadLocal[Long]
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    started.set(System.nanoTime())
    println(f"held walk leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"held walk leg end (load ${os.getSystemLoadAverage}%.2f, ${(System.nanoTime() - started.get) / 1e9}%.1f s): ${context.test.name}")
  } finally super.afterEach(context)
}

final class ClickHouseHeldWalkLegAppendTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Append))
final class ClickHouseHeldWalkLegRestoresTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Restores))
final class ClickHouseHeldWalkLegReopenTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Reopen))
final class ClickHouseHeldWalkLegOrdinaryTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Ordinary))
final class ClickHouseHeldWalkLegClearingTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Clearing))
final class ClickHouseHeldWalkLegLostTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Lost))
final class ClickHouseHeldWalkLegRemainderTest extends ClickHouseHeldWalkLegTest(None)

private object ClickHouseHeldWalkLegTest {
  /** The first part whose prefix the name starts with: the append case, with its 129 pieces, is selected before the other
    * checkpoint cases. */
  enum Part(val prefixes: List[String]) {
    case Append extends Part(List("reopens the durable append"))
    case Restores extends Part(List("restores"))
    case Reopen extends Part(List("reopens the durable"))
    case Ordinary extends Part(List("an ordinary omission", "an installed", "an ended"))
    case Clearing extends Part(List("raw clearing", "a successor", "a stable unreadable"))
    case Lost extends Part(List("a committed switch", "a rolled back switch", "a mixed switch"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
