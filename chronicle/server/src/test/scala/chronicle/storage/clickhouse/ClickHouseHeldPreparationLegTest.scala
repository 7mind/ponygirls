package chronicle.storage.clickhouse

import chronicle.{HeldRestorePreparationContract, HeldRestoreWork, SessionArchive, StorageFailure}
import java.lang.management.ManagementFactory
import java.util.UUID
import scala.concurrent.duration.*

/** The held restore preparation contract without its physically reclaiming cases (owner decision Q639: Chronicle on
  * ClickHouse runs without physical collection for now), registered whole as 32 cases over classes partitioned by
  * case-name prefix; the last class takes every case no other selects. */
sealed abstract class ClickHouseHeldPreparationLegTest private[clickhouse] (part: Option[ClickHouseHeldPreparationLegTest.Part])
    extends HeldRestorePreparationContract(ClickHouseHeldPreparationLegFixture) {
  import ClickHouseHeldPreparationLegFixture as Fixture
  import ClickHouseHeldPreparationLegTest.Part

  // The Identity part's slowest case, "Piece width 1: reproduce the exact earlier publication and stop uninstalled",
  // completed in 110.7 s at a host load of 30.6 on 14 December 2026: three times that, rounded up to 15 s (Q626). Set
  // by the coordinator. Every other part's slowest case (86.3 s) stays under a third of the leg's standing bound.
  override val munitTimeout = if (part.contains(Part.Identity)) 345.seconds else ClickHouseAdapter.LegBound

  private lazy val registered = {
    val tests = super.munitTests().filter(test => Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  private var started = 0L
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    started = System.nanoTime()
    println(f"held preparation leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"held preparation leg end (${(System.nanoTime() - started) / 1e9}%.3f s, load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)

  def lane(a: SessionArchive): HeldRestoreWork.Lane = Fixture.lane(a)
  def maintenance(a: SessionArchive): Unit = Fixture.maintenance(a)
  def damagePosting(a: SessionArchive, chunk: UUID): Unit = Fixture.damagePosting(a, chunk)
  def ordinals(a: SessionArchive, generation: UUID, count: Int): Vector[Option[Int]] = Fixture.ordinals(a, generation, count)
  def clearDisabledTarget(a: SessionArchive): Unit = Fixture.clearDisabledTarget(a)
  override protected def abortPreparationBeforeSubmit[A](a: SessionArchive, real: HeldRestoreWork.Lane, id: UUID, proofWrite: Boolean)
      (action: HeldRestoreWork.Scope => A)(simulated: => StorageFailure): Nothing = Fixture.abort(a, real, id, proofWrite)(action)(simulated)
}

import ClickHouseHeldPreparationLegTest.Part.*

final class ClickHouseHeldPreparationLegCheckpointAbortTest extends ClickHouseHeldPreparationLegTest(Some(CheckpointAbort))
final class ClickHouseHeldPreparationLegCheckpointCommitTest extends ClickHouseHeldPreparationLegTest(Some(CheckpointCommit))
final class ClickHouseHeldPreparationLegDescriptionTest extends ClickHouseHeldPreparationLegTest(Some(Description))
final class ClickHouseHeldPreparationLegIdentityTest extends ClickHouseHeldPreparationLegTest(Some(Identity))
final class ClickHouseHeldPreparationLegMovementTest extends ClickHouseHeldPreparationLegTest(Some(Movement))
final class ClickHouseHeldPreparationLegRefusalTest extends ClickHouseHeldPreparationLegTest(Some(Refusal))
final class ClickHouseHeldPreparationLegRecoveryTest extends ClickHouseHeldPreparationLegTest(Some(Recovery))
final class ClickHouseHeldPreparationLegRemainderTest extends ClickHouseHeldPreparationLegTest(None)

private object ClickHouseHeldPreparationLegTest {
  enum Part(val prefixes: List[String]) {
    case CheckpointAbort extends Part(List("commit=false:"))
    case CheckpointCommit extends Part(List("commit=true:"))
    case Description extends Part(List("lost description begin", "rolled-back description begin", "resume from a generated-tag", "a publication without description"))
    case Identity extends Part(List("Piece width", "a replacement-bearing", "consent cycles", "missing source", "zero pieces"))
    case Movement extends Part(List("purge at", "late creator"))
    case Refusal extends Part(List("substituting", "handoff probes", "an occupied head", "disabled owner", "caught restore refusal"))
    case Recovery extends Part(List("lost final seal", "fresh observation", "journal failure", "two workers"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
