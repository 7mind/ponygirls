package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import scala.concurrent.duration.*

/** The store-neutral job contract (EmbeddingSpaceJobContract) on ClickHouse, behind the shared door
  * ([[ClickHouseSharedDoorAdapter]]): its 25 common cases, partitioned by case-name prefix into classes, the last
  * taking what no other selects. The PostgreSQL cases of the neutral file are not a part of the contract. */
sealed abstract class ClickHouseEmbeddingJobLeg private[clickhouse] (part: Option[ClickHouseEmbeddingJobLeg.Part])
    extends EmbeddingSpaceJobContract(ClickHouseSharedDoorAdapter) {
  // The Resized part's one case completed in 178 s at a host load of 34 and in 165 s in an earlier run on 14 December
  // 2026: three times the largest, rounded up to 15 s (Q626). Set by the coordinator. Every other part's slowest case
  // (81 s) stays under a third of the leg's standing bound.
  override val munitTimeout =
    if (part.contains(ClickHouseEmbeddingJobLeg.Part.Resized)) 540.seconds else ClickHouseAdapter.LegBound
  override final def munitTests() = super.munitTests().filter(test => ClickHouseEmbeddingJobLeg.Part.of(test.name) == part)

  protected def resized(dimensions: Int)(run: (ContractStore, ContractStore => Unit) => Unit): Unit =
    ClickHouseEmbeddingJobLegFixture.resized(Fixtures.config(), dimensions)(run)

  private val os = ManagementFactory.getOperatingSystemMXBean
  private var began = 0L
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    began = System.nanoTime()
    println(f"ClickHouse embedding job case start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name.take(60)}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"ClickHouse embedding job case end (load ${os.getSystemLoadAverage}%.2f, ${(System.nanoTime() - began) / 1e9}%.3f s): ${context.test.name.take(60)}")
  } finally super.afterEach(context)
}

import ClickHouseEmbeddingJobLeg.Part.*

final class ClickHouseEmbeddingJobLegResizedTest extends ClickHouseEmbeddingJobLeg(Some(Resized))
final class ClickHouseEmbeddingJobLegThirdTest extends ClickHouseEmbeddingJobLeg(Some(Third))
final class ClickHouseEmbeddingJobLegReturnTest extends ClickHouseEmbeddingJobLeg(Some(Return))
final class ClickHouseEmbeddingJobLegUnmatchedTest extends ClickHouseEmbeddingJobLeg(Some(Unmatched))
final class ClickHouseEmbeddingJobLegWindowsTest extends ClickHouseEmbeddingJobLeg(Some(Windows))
final class ClickHouseEmbeddingJobLegAppendTest extends ClickHouseEmbeddingJobLeg(Some(Append))
final class ClickHouseEmbeddingJobLegPublishedTest extends ClickHouseEmbeddingJobLeg(Some(Published))
final class ClickHouseEmbeddingJobLegRenewTest extends ClickHouseEmbeddingJobLeg(Some(Renew))
final class ClickHouseEmbeddingJobLegSupersededTest extends ClickHouseEmbeddingJobLeg(Some(Superseded))
final class ClickHouseEmbeddingJobLegQueuedTest extends ClickHouseEmbeddingJobLeg(Some(Queued))
final class ClickHouseEmbeddingJobLegFailedTest extends ClickHouseEmbeddingJobLeg(Some(FailedMember))
final class ClickHouseEmbeddingJobLegPinsTest extends ClickHouseEmbeddingJobLeg(Some(Pins))
final class ClickHouseEmbeddingJobLegRetirementTest extends ClickHouseEmbeddingJobLeg(Some(Retirement))
final class ClickHouseEmbeddingJobLegTest extends ClickHouseEmbeddingJobLeg(None)

private object ClickHouseEmbeddingJobLeg {
  /** A class selects the cases whose names begin with one of its prefixes (a unique leading clause, or a K number
    * with the comma or colon that follows it). The complement takes any case that none selects. */
  enum Part(val prefixes: String*) {
    case Resized extends Part("U7.R7, U7.R19")
    case Third extends Part("U7.R24, U7.R30, a third space")
    case Return extends Part("U7.R24, U7.R30, a return")
    case Unmatched extends Part("N1, N2, N4")
    case Windows extends Part("N29, and the two windows")
    case Append extends Part("U7.R18:")
    case Published extends Part("U7.R13, U7.R14", "U7.R13, U7.R30", "U7.R11's")
    case Renew extends Part("K1,", "K2,")
    case Superseded extends Part("K3,", "K4,")
    case Queued extends Part("K5:", "K6:", "K7:")
    case FailedMember extends Part("K8,")
    case Pins extends Part("K11,", "K12,")
    case Retirement extends Part("K13,")
  }
  object Part {
    def of(name: String): Option[Part] = values.find(_.prefixes.exists(name.startsWith))
  }
}
