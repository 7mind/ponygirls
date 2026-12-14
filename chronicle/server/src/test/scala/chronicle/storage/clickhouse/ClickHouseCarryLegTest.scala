package chronicle.storage.clickhouse

import chronicle.PiecesCarryContract
import java.lang.management.ManagementFactory
import scala.concurrent.duration.*

/** `PiecesCarryContract` whole, as classes by case-name prefix; the last takes every case no other class selects. */
sealed abstract class ClickHouseCarryLegTest private[clickhouse] (part: Option[ClickHouseCarryLegTest.Part])
    extends PiecesCarryContract(ClickHouseCarryLegFixture) {
  // Two classes hold a case longer than a third of the leg bound. Origins (its one case): 122.4 s at a host load of 26 to 43
  // and 107.9 s at 17, on 14 December 2026. Capacity ("carried append capacity splits without advancing"): 101.8 s at 26 to 43
  // and 87.1 s at 16 to 12. Three times the largest completed time, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout =
    if (part.contains(ClickHouseCarryLegTest.Part.Origins)) 375.seconds
    else if (part.contains(ClickHouseCarryLegTest.Part.Capacity)) 315.seconds
    else ClickHouseAdapter.LegBound

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseCarryLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"carry leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"carry leg end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHouseCarryLegTest.Part.*

final class ClickHouseCarryLegOriginsTest extends ClickHouseCarryLegTest(Some(Origins))
final class ClickHouseCarryLegRootTest extends ClickHouseCarryLegTest(Some(Root))
final class ClickHouseCarryLegIncompatibleTest extends ClickHouseCarryLegTest(Some(Incompatible))
final class ClickHouseCarryLegContradictionTest extends ClickHouseCarryLegTest(Some(Contradiction))
final class ClickHouseCarryLegMovementTest extends ClickHouseCarryLegTest(Some(Movement))
final class ClickHouseCarryLegStatusTest extends ClickHouseCarryLegTest(Some(Status))
final class ClickHouseCarryLegCapacityTest extends ClickHouseCarryLegTest(Some(Capacity))
final class ClickHouseCarryLegReplayTest extends ClickHouseCarryLegTest(None)

private object ClickHouseCarryLegTest {
  enum Part(val prefixes: List[String]) {
    case Origins extends Part(List("Piece: carry split"))
    case Root extends Part(List("root stages", "no inherited", "no receipt", "not-indexable", "restored parent"))
    case Incompatible extends Part(List("different ", "compatible parent too short"))
    case Contradiction extends Part(List("a well-formed changed", "a receipt contradicting"))
    case Movement extends Part(List("parent replaced", "authority lost", "incomplete parent", "a replaced parent after", "a same-generation",
      "metadata movement", "pin movement", "a metadata refresh"))
    case Status extends Part(List("a parent proof", "a parent status"))
    case Capacity extends Part(List("singleton sample", "carried append", "singleton carried"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
