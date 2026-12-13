package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.storage.transfer.{Manifest as M, Refusal, TransferFailure}
import io.circe.Json
import java.time.{Clock, Instant, ZoneOffset}
import java.util.UUID

final class ClickHouseTransferWorkQueueReviewTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val owner = "a"

  test("a legacy wait beyond signed epoch microseconds survives reopen, claim ordering and rewrite") { ClickHouseFixture { f =>
    val db = started(f)
    val Vector(first, second) = Vector.fill(2)(db.ingest(owner, Fixtures.snapshot())).sortBy(_.sessionId.toString): @unchecked
    val legacy = Long.MaxValue / 1000 + 1
    // Plant the three old millisecond bodies and the old untagged decimal queue column. Neither
    // input goes through a microsecond conversion in the fixture.
    for ((r, ms) <- Vector(first -> legacy, second -> 0L)) {
      val j = jobOf(db,r.jobId).copy(bulk=Some(false))
      db.writing { v =>
        JobRows.rows(j).foreach { row => v.put(row.copy(body = io.circe.parser.parse(row.body).toOption.get.mapObject(_.add("waitingSince", Json.fromLong(ms))).noSpaces)) }
        val q = JobRows.queue(j); v.put(q.copy(columns=q.columns.copy(a1=q.columns.a1.updated(2,ms.toString))))
      }
    }
    val reopened = f.storage(f.engine(),config)
    val legacyAt = Instant.ofEpochMilli(legacy)
    val profile = reopened.knownProfiles
    val activity = store(reopened).activity(ActivityClaimOrderView(ClaimOrderMode.Waiting(1,1),4),Clock.fixed(WorkQueueWitness.at,ZoneOffset.UTC))
    def order(cursor: Option[String]) = activity.claimOrderJobs(owner,ActivityClaimOrderJobsQuery(
      ActivityJobsQuery(None,ActivityJobScope.All,"",ActivityJobSort.JobId,SortDirection.Desc,cursor,1),Some(ActivityClaimOrderSort.WaitingSince)))
    val head = order(None)
    assertEquals(head.jobs.map(j => (j.jobId,j.waitingSince)), List((first.jobId,Some(legacyAt.toString))))
    assertEquals(order(head.page.nextCursor).jobs.map(_.jobId),List(second.jobId))
    val stored = jobOf(reopened,first.jobId); reopened.writing(v => JobRows.put(v,stored.copy(completed=1)))
    assertEquals(jobOf(reopened,first.jobId).ruled.waitingSince,Some(legacyAt))
    val k = M.Key(M.Kind.Job,Vector(M.Part.Id(first.jobId))); val witness=WorkQueueWitness.fixed(f)
    val refusal=intercept[TransferFailure](f.engine().read(ClickHouseTransferWorkQueue.page(_,witness,M.Kind.Job,None,M.Bounds.Production)).unsafeRunSync())
    assertEquals((refusal.code,refusal.kind,refusal.range),(Refusal.QueuePrecision,Some(M.Kind.Job),Some(M.rangeOf(k))))
    def take() = reopened.claimInLane(profile,ClaimScope.Owner(owner),300,ClaimLane.of(2,1,1)) match {
      case ClaimOutcome.Claimed(c) => c
      case other => fail(s"no claim: $other")
    }
    assertEquals(take().jobId,second.jobId)
    assertEquals(activity.claimOrderSummary(UserInfo(owner,owner,List(Scope.Read))).queue.fresh.oldestWaitingSince,Some(legacyAt.toString))
    assertEquals(take().facts.flatMap(_.waitingSince),Some(legacyAt))
  }}

  test("a first raw ingest still fits the pre-existing aligned-job reservation") { ClickHouseFixture { f =>
    started(f)
    // For this request the original 19-digit millisecond allowance is 12,452 bytes.
    // The fractional placeholder alone raised it to 12,463 without changing the product rows.
    val db = f.storage(f.engine(),config,f.limits.copy(unitBytes=12452L))
    val r = db.ingest(owner,Fixtures.snapshot()); assertEquals(r.revision,1)
  }}

  test("a duplicated stored report member is refused before a JSON object can erase the first value") { ClickHouseFixture { f =>
    val db=started(f); val at=WorkQueueWitness.at
    val report=CollectorProgressUpdate("collector",2L,UUID.randomUUID(),CollectorPhase.Uploading,at.toString,
      CollectorCounters(1,1,0,0,0,0,2,0,0,0,0,0,7L),100L,90L,Some(10L),None)
    new ClickHouseCollectorProgress(db).update(owner,report,at)
    val k=ClickHouseTransferWorkQueueScan.collectorKey(owner,report.collectorId)
    val row=CollectorRow.row(StoredReport(owner,report,at)); val damaged=row.body.replace("\"sequence\":","\"sequence\":1,\"sequence\":")
    assertNotEquals(damaged,row.body); db.writing(_.put(row.copy(body=damaged)))
    val w=WorkQueueWitness.fixed(f)
    val error=intercept[TransferFailure](f.engine().read(ClickHouseTransferWorkQueue.page(_,w,M.Kind.Collector,None,M.Bounds.Production)).unsafeRunSync())
    assertEquals((error.code,error.kind,error.range),(Refusal.InvalidRecord,Some(M.Kind.Collector),Some(M.rangeOf(k))))
  }}

  test("the over-population refusal names the overflowing manifest range, not an empty range") { ClickHouseFixture { f =>
    val db=started(f); val cap=ClickHouseTransferWorkQueueScan
    val jobs=Vector.tabulate(cap.Jobs+1) { n =>
      val bucket=1+n/cap.JobPrefix
      ClaimPopulation.job(n+1,n+1,owner,config.profile,0).copy(id=new UUID(bucket.toLong << 56,n.toLong))
    }
    ClaimPopulation.plant(db,Fixtures.snapshot().copy(messages=Nil,files=Nil),jobs)
    val ranges=jobs.groupBy(_.id.getMostSignificantBits >>> 56).toVector.sortBy(_._1).map { (n,js) =>
      M.RangeSummary(n.toInt,js.size,0,M.Digest.hash(Vector.empty)) }
    val frozen=intercept[TransferFailure](ClickHouseTransferWorkQueue.jobsCensus(ranges))
    val observed=intercept[TransferFailure](f.engine().read(cap.census(_,ChronicleKinds.Job)).unsafeRunSync())
    assertEquals((observed.code,observed.kind,observed.range),(Refusal.Limit,Some(M.Kind.Job),frozen.range)); assertEquals(frozen.range,Some(9))
  }}
}
