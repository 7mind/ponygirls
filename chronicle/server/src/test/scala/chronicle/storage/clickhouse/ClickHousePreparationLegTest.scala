package chronicle.storage.clickhouse

import chronicle.*
import chronicle.PiecesPreparationContract.{Owner, SwitchStop}
import chronicle.PiecesPreparationJournal.{Key, Receipt, State}
import java.lang.management.ManagementFactory
import ponygirls.retrieval.RetrievalError
import scala.concurrent.duration.*

/** `PiecesPreparationContract` whole (its common cases), as classes by case-name prefix; the last takes every case no other class
  * selects. The case "joint replacement: caught stale refusal" is not among them: it moved to the stores whose switch reaches its final
  * completion inside the guarded scope (owner rule Q647); this store pins its own answer in [[ClickHousePreparationLegCaughtRefusalTest]]. */
sealed abstract class ClickHousePreparationLegTest private[clickhouse] (part: Option[ClickHousePreparationLegTest.Part])
    extends PiecesPreparationContract(ClickHousePreparationLegFixture) {
  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHousePreparationLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"preparation leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"preparation leg end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHousePreparationLegTest.Part.*

final class ClickHousePreparationLegWholeTest extends ClickHousePreparationLegTest(Some(Whole)) {
  // Its one case completed in 34.6 s on 14 December 2026 (host load 33 to 62): the leg bound holds (Q626). Set by the coordinator.
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegRefusalsTest extends ClickHousePreparationLegTest(Some(Refusals)) {
  // Its one case completed in 31.6 s on 14 December 2026 (host load 33 to 62): the leg bound holds (Q626). Set by the coordinator.
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegSameVersionTest extends ClickHousePreparationLegTest(Some(SameVersion)) {
  // Its one case completed in 56.8 s on 14 December 2026 (host load 33 to 62): the leg bound holds (Q626). Set by the coordinator.
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegReplacedParentTest extends ClickHousePreparationLegTest(Some(ReplacedParent)) {
  // Its one case completed in 25.6 s on 14 December 2026 (host load 33 to 62): the leg bound holds (Q626). Set by the coordinator.
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegIncrementalTest extends ClickHousePreparationLegTest(Some(Incremental)) {
  // Its one case completed in 30.6 s on 14 December 2026 (host load 33 to 62): the leg bound holds (Q626). Set by the coordinator.
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegReasonGapTest extends ClickHousePreparationLegTest(Some(ReasonGap)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegCountGapTest extends ClickHousePreparationLegTest(Some(CountGap)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegJointTest extends ClickHousePreparationLegTest(Some(Joint)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegSealedTest extends ClickHousePreparationLegTest(Some(Sealed)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegEndingTest extends ClickHousePreparationLegTest(Some(Ending)) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
final class ClickHousePreparationLegComplementTest extends ClickHousePreparationLegTest(None) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}

private object ClickHousePreparationLegTest {
  enum Part(val prefixes: List[String]) {
    case Whole extends Part(List("Piece: whole pieces"))
    case Refusals extends Part(List("begin, pair, leaf"))
    case SameVersion extends Part(List("confirmed same-version"))
    case ReplacedParent extends Part(List("a replaced parent"))
    case Incremental extends Part(List("incremental legacy publication"))
    case ReasonGap extends Part(List("Count gap with", "Piece gap with", "Vector gap with", "Profile gap with"))
    case CountGap extends Part(List("Piece gap cannot", "Count gap cannot", "count gap preserves"))
    case Joint extends Part(List("joint replacement:"))
    case Sealed extends Part(List("a sealed attempt"))
    case Ending extends Part(List("lease ends", "sweep ends", "target ends", "off/on ends", "W ends", "a newer published revision"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}

/** The store's own answer where its switch differs from the contract's case "joint replacement: caught stale refusal".
  *
  * On this store the switch's guard stands at the exit of the index scope, before the final completion is written: a refusal that
  * passed the scope can no longer reach the last write, so the case's assertion "the switch reaches its final completion" is not true here.
  * Each case arranges a `stale-claim` refusal right after the install's index mutation, inside the switch's unit, and reads the
  * committed state through the proof leg's handle (another engine than the publisher's). */
final class ClickHousePreparationLegCaughtRefusalTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def refused(caught: Boolean): Unit = {
    val config = Fixtures.config()
    ClickHousePreparationLegFixture.use(config, SpaceForm.Piece) { f =>
      val id = f.archive.ingest(Owner, PiecesPreparationContract.request(1, None, 0)).sessionId
      val claim = PiecesPreparationContract.claim(f, config)
      val supplied = RetrievalError("stale-claim", "refusal after index mutation")
      var events = 0
      var continued = false
      def publish: Boolean = f.archive.publishProblems(claim, PiecesPreparationContract.rows(claim, 1, List(1.0, 0.0, 0.0)))
      def arranged(run: () => Boolean): Boolean = f.atSwitch(SwitchStop.Written)(() => { events += 1; throw supplied })(run())
      val failure = ProductCall.failed[StorageFailure](run =>
        if (caught) f.catchInsideSwitch(() => continued = true)(arranged(run)) else arranged(run))(publish)(assertEquals(events, 1))
      assertEquals(failure.failureClass, StorageFailureClass.Fault)
      assert(ProductCall.originates(failure, supplied))
      // The swallow happened (or, uncaught, did not), and the final completion was not reached.
      assertEquals(ClickHousePreparationLegFixture.swallowed(f), if (caught) Some(supplied) else None)
      assert(!continued, "the final completion was reached")
      assertEquals(f.job(claim.jobId), chronicle.api.JobState.Running)
      assertEquals(f.archive.session(Owner, id).view.generationId, None)
      val prepared = f.joined((journal, _) => journal.history(Key(id, f.staged(claim)))).last
      assertEquals((prepared.state, prepared.receipt), (State.Sealed, Option.empty[Receipt]))
      f.readIndex { (index, _) =>
        assertEquals(index.manifestHead(id.toString), None)
        assertEquals(index.stageStatus(prepared.stage.get).installed, None)
      }
    }
  }

  test("a stale-claim refusal thrown after the install and not caught: Fault with that origin, nothing of the candidate committed") {
    refused(caught = false)
  }
  test("the same refusal swallowed inside the completion callback after the index scope saw it: still Fault with that origin, the final completion is not reached") {
    refused(caught = true)
  }
}
