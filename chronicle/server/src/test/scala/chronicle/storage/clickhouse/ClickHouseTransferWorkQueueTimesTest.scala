package chronicle.storage.clickhouse

import chronicle.*
import java.time.Instant
import scala.concurrent.duration.*

final class ClickHouseTransferWorkQueueTimesTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val profiles = IndexProfileCatalog.current(config).knownProfiles

  test("two fresh jobs one microsecond apart retain their waits and the earlier wait beats the source tie-break") { ClickHouseFixture { fixture =>
    val db = started(fixture)
    val receipts = Vector.fill(2)(db.ingest("a", Fixtures.snapshot())).sortBy(_.sessionId.toString)
    val tick = Instant.parse("2026-01-01T00:00:00Z")
    val waits = Vector(tick.plusNanos(1000), tick)
    receipts.zip(waits).foreach { (receipt, wait) =>
      store(db).plant(receipt.jobId)(_.copy(waitingSince = Some(wait), bulk = Some(false)))
    }
    val reopened = fixture.storage(fixture.engine(), config)
    val observed = receipts.map(r => jobOf(reopened, r.jobId).ruled.waitingSince)
    val winner = reopened.claimInLane(profiles, ClaimScope.Owner("a"), 300, ClaimLane.of(2, 1, 1)) match {
      case ClaimOutcome.Claimed(claim) => Some(claim.jobId)
      case _ => None
    }
    assertEquals((observed, winner), (waits.map(Some(_)), Some(receipts.last.jobId)))
  }}

  test("a recorded provider hold retains its absolute microsecond end on replay after reopen") { ClickHouseFixture { fixture =>
    val db = started(fixture)
    val id = db.ingest("a", Fixtures.snapshot()).jobId
    val claim = db.claim(profiles, ClaimScope.Owner("a"), 300).get
    val failure = ProviderFailure("model-timeout", IndexingStage.Embedding, ProviderFailureClass.Charged, None)
    val (count, end) = db.holdProvider(claim, failure, Deadline.now + 30.seconds) match {
      case ProviderOutcome.Held(n, until) => n -> until.plusNanos(1000)
      case other => fail(s"not held: $other")
    }
    store(db).plant(id)(_.copy(until = Some(end)))
    val reopened = fixture.storage(fixture.engine(), config)
    val replay = reopened.holdProvider(claim, failure, Deadline.now + 30.seconds)
    assertEquals((jobOf(reopened, id).ruled.until, replay), (Some(end), ProviderOutcome.Held(count, end)))
  }}
}
