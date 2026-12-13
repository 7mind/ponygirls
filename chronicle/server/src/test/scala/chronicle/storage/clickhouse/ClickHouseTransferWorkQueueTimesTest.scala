package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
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

  test("Activity pages, ranks, oldest wait and claim facts agree across a legacy and a fractional wait after rewrite") { ClickHouseFixture { fixture =>
    val db = started(fixture)
    val Vector(later, earlier) = Vector.fill(2)(db.ingest("a", Fixtures.snapshot())).sortBy(_.sessionId.toString): @unchecked
    val tick = Instant.parse("2026-01-02T03:04:05.321Z")
    val before = tick.minusNanos(1000)
    store(db).plant(later.jobId)(_.copy(waitingSince=Some(tick),bulk=Some(false)))
    store(db).plant(earlier.jobId)(_.copy(waitingSince=Some(before),bulk=Some(false)))
    val reopened = fixture.storage(fixture.engine(),config)
    for (r <- Vector(later,earlier)) store(reopened).plant(r.jobId)(_.copy(completed=1))
    val read = store(reopened).activity(ActivityClaimOrderView(ClaimOrderMode.Waiting(1,1),4),java.time.Clock.fixed(tick,java.time.ZoneOffset.UTC))
    val expected = List((earlier.jobId,Some(before.toString),Some(0L)),(later.jobId,Some(tick.toString),Some(1L)))
    for (dir <- List(SortDirection.Asc,SortDirection.Desc)) {
      val query = ActivityJobsQuery(None,ActivityJobScope.All,"",ActivityJobSort.JobId,dir,None,1)
      def page(cursor: Option[String]) = read.claimOrderJobs("a",ActivityClaimOrderJobsQuery(query.copy(cursor=cursor),Some(ActivityClaimOrderSort.WaitingSince)))
      val first = page(None); assert(first.page.nextCursor.nonEmpty)
      val last = page(first.page.nextCursor); assertEquals(last.page.nextCursor,None)
      assertEquals((first.jobs ++ last.jobs).map(j => (j.jobId,j.waitingSince,j.ahead)),if (dir == SortDirection.Asc) expected else expected.reverse)
    }
    assertEquals(read.claimOrderSummary(UserInfo("a","a",List(Scope.Read))).queue.fresh.oldestWaitingSince,Some(before.toString))
    val outcome = reopened.claimInLane(profiles,ClaimScope.Owner("a"),300,ClaimLane.of(2,1,1))
    val claim = outcome match { case ClaimOutcome.Claimed(c) => c; case other => fail(s"no earlier job: $other") }
    assertEquals((claim.jobId,claim.facts.flatMap(_.waitingSince)),(earlier.jobId,Some(before)))
  }}

  test("queued holds are inclusive, a current-epoch lease is reclaimable strictly after end and invalid for writes at equality") { ClickHouseFixture { fixture =>
    val db = started(fixture); val id = db.ingest("a",Fixtures.snapshot()).jobId
    val claim = db.claim(profiles,ClaimScope.Owner("a"),300).get
    val running = jobOf(db,id)
    db.writing { view =>
      val tick = ClickHouseJobTimes.fromMillis(view.stamp)
      for ((state, offset, offered) <- List((JobState.Queued,1L,false),(JobState.Queued,0L,true),(JobState.Queued,-1L,true),
        (JobState.Running,1000L,false),(JobState.Running,0L,false),(JobState.Running,-1000L,true))) {
        JobRows.put(view,running.copy(state=state,until=Some(tick+offset)))
        val standing = Authority.read(view,claim,db.indexingPolicy,profiles)._1
        assertEquals(standing.leased.nonEmpty,state == JobState.Running && offset > 0)
        for (order <- List(Claims.Order.Today(LargeJobs.Admitted),Claims.Order.Waiting(ClaimLane.of(2,1,1))))
          assertEquals(Claims.read(view,profiles,ClaimScope.Owner("a"),order,db.indexingPolicy).winner.map(_._2.id),Option.when(offered)(id))
      }
    }
  }}
}
