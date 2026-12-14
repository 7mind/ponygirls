package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import chronicle.api.JobState
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}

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

  private def lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new RuntimeException("lost ordinary switch reply"))

  // A writer that opened before the omission committed cannot commit after it: the hazard that a store with writer
  // exclusion guards (PendingWriterRecovery) does not exist here. Here it is run, not assumed.
  test("native: a writer of another engine held across the lost reply cannot commit after the omission, and nothing of its unit is stored") { plant { (f, a, c, h) =>
    val id = c.sessionId; new HeldRestoreSwitch(lane(a)).install(h)
    val original = lost
    val admitted = new CountDownLatch(1); val release = new CountDownLatch(1)
    var peer = Option.empty[java.util.concurrent.FutureTask[Unit]]
    try {
      // The writer is held inside its unit when the switch unit begins: it read the head before the omission's commit.
      val committed = fixture.lose(a, true, original, () => (), () => {
        peer = Some(UploadHooks.started("omission-writer")(fixture.heldWriter(a, id) {
          admitted.countDown(); require(release.await(munitTimeout.toMillis, TimeUnit.MILLISECONDS))
        })._2)
        ClickHouseFixture.arriving(admitted, peer.get, munitTimeout)
      })(omitted(f, a, c))
      assert(committed)
      assertEquals(f.transitionJob(c.jobId).state, JobState.Complete)
      assertEquals(fixture.heldWriterRow(a, id), None)
      release.countDown()
      val error = intercept[Throwable](ClickHouseFixture.ended(peer.get, munitTimeout))
      assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.ConflictWithWriter))
      assertEquals(fixture.heldWriterRow(a, id), None)
    } finally release.countDown()
  }}

  test("native: a read fault of the recovery observation keeps the original uncertainty with the fault suppressed") { plant { (f, a, c, h) =>
    val id = c.sessionId; new HeldRestoreSwitch(lane(a)).install(h)
    val original = lost
    val error = intercept[StorageFailure](fixture.lose(a, true, original, () => fixture.faultNextRead(a))(omitted(f, a, c)))
    assert(error eq original)
    assertEquals(error.getSuppressed.toList.map(StorageFailure.classOf), List(Some(StorageFailureClass.Unavailable)))
    assertEquals(fixture.unusedFaults(a), 0)
    // The unit committed; nothing concluded it.
    assertEquals(f.transitionJob(c.jobId).state, JobState.Complete)
  }}

  protected def lane(a: SessionArchive): HeldRestoreSwitch.Lane = fixture.lane(a)
  protected def reconciliation(a: SessionArchive): HeldOmissionReconcile.Lane = fixture.reconciliation(a)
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
    case Recovery extends Part(List("omission reply lost", "a changed held receipt", "native:"))
    case Authority extends Part(List("missing receipt", "birth cannot", "life cannot", "metadata cannot", "an intact installed receipt"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
