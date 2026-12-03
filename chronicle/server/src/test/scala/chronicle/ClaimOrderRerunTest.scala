package chronicle

import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

/** T7 (claim-order DESIGN §9; spec R6): cases of today's suites rerun under the waiting order (`indexing.claimOrder`
  * "waiting"), every claim a lane's: holds, attempts, lease exhaustion and the older-Running wait (PostgresBehaviorTest,
  * TransientPublicationTest A2). The suites themselves stay as they are, under the default order.
  *
  * On both stores (slice F7): every claim of these cases is the port's lane claim (JobClaims.claimInLane: ClaimOrder's
  * on PostgreSQL, the rule's in memory); a case reads its jobs through the owner's status read (SessionReads.statuses), as
  * before the contract, each read held against the store's record of the job; it retries a job as its owner and sets a
  * hold's end through the store (ContractStore.job, queueRow, retry, plant). The supersession at a start of the database
  * is the PostgreSQL leg's (ClaimOrderRerunTest). What a hold, a
  * failed attempt and an ended lease are under today's order, JobHoldsContract states on both stores. */
abstract class ClaimOrderRerunContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  import ClaimOrderFixtures.*
  /** How a case reads a job: its state and the code of its last failure. */
  protected type JobRead = UUID => (JobState,Option[String])
  /** The job as the store keeps it. */
  protected def kept(s: ContractStore)(id: UUID): (JobState,Option[String]) = { val job=s.job(id); (job.state,job.error) }
  /** One empty store for one case under the waiting order on four lanes, with the read of its jobs: what the owner's
    * status read shows of a job, which is what the store keeps of it. */
  protected def rerun(f: (ContractStore,JobRead) => Unit): Unit = store(adapter) { s =>
    f(s,id => { val shown=s.archive.statuses("a",0,100).jobs.find(_.id==id).map(job => (job.state,job.error)); assertEquals(shown,Some(kept(s)(id))); shown.get })
  }
  private def revise(a: SessionArchive,request: IngestRequest,head: Int): IngestReceipt = a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=head))
  protected def any(c: Config,a: SessionArchive,lease: Int = 300): Option[Claim] = claimAs(c,a,Set(c.profile),ClaimScope.AllOwners,lease)

  on(StorePart.Content,StorePart.Jobs)("T7 (TransientPublicationTest A2): a held job, the oldest of all, is claimed by no lane until its time has come, then by its lane's order") { rerun { (s,_) =>
    val a=s.archive
    val held=ClaimOrderFixtures.job(s,"a",0,false)
    val first=claimed(claim(a,freshLane))
    assertEquals(first.jobId,held)
    assert(a.holdTransient(first,Some(IndexingStage.Publication),Deadline.now+30.seconds).isInstanceOf[TransientOutcome.Held])
    assertEquals((s.queueRow(held).state,s.queueRow(held).attempts),(JobState.Queued,0))
    val younger=ClaimOrderFixtures.job(s,"b",5,false)
    assertEquals(taken(a,lane0),younger,"lane 0 passes the held job for a younger one")
    for(lane <- List(lane0,bulkLane,freshLane,freshLane2)) assertEquals(claim(a,lane),ClaimOutcome.Idle,s"lane ${lane.index} refuses the held job")
    // The held job's time has come: its hold ends at the store's clock now.
    s.plant(held)(row => if(row.state==JobState.Queued) row.copy(until=Some(s.now)) else row)
    assertEquals(taken(a,freshLane),held)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("T7 (PostgresBehaviorTest): resumed heads terminalize superseded Queued jobs") { rerun { (s,job) =>
    val c=s.config; val a=s.archive
    val request=Fixtures.snapshot(); val old=a.ingest("a",request)
    revise(a,request,1)
    val current=any(c,a).get; assertEquals(current.revision,2); assert(a.publish(current,Nil))
    assertEquals(any(c,a),None)
    assertEquals(job(old.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    assertEquals(job(current.jobId),(JobState.Complete,None))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("T7 (PostgresBehaviorTest): a Running job with a valid lease survives newer heads and publishes its revision; the head job waits for it") { rerun { (s,job) =>
    val c=s.config; val a=s.archive
    val request=Fixtures.snapshot(); val first=a.ingest("a",request)
    val running=any(c,a).get
    val second=revise(a,request,1); val third=revise(a,request,2)
    assertEquals(job(second.jobId),(JobState.Failed,Some(Jobs.supersededRevision)),"the next ingest supersedes a queued head job")
    for(lane <- List(lane0,bulkLane,freshLane)) assertEquals(claim(a,lane),ClaimOutcome.Idle,"the head job waits while a job of its source is Running")
    val key=IndexCheckpoints.key(running,IndexingStage.Annotation,0,0,ProblemPassages.identity,io.circe.Json.fromString("window"))
    assert(a.renew(running,300)); assert(a.progress(running,1,1))
    a.checkpoint(running,key,io.circe.Json.fromString("accepted")); assertEquals(a.checkpoint(running,key),Some(io.circe.Json.fromString("accepted")))
    assert(a.publish(running,Nil))
    assertEquals(job(first.jobId),(JobState.Complete,None)); assertEquals(a.session("a",first.sessionId).indexedRevision,Some(1))
    val head=any(c,a).get; assertEquals(head.jobId,third.jobId)
    assert(a.publish(head,Nil)); assertEquals(a.session("a",first.sessionId).indexedRevision,Some(3))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("T7 (PostgresBehaviorTest): five failed attempts fail the job; no lane claims it again; a retry queues it afresh") { rerun { (s,job) =>
    val a=s.archive
    val out=a.ingest("a",Fixtures.snapshot())
    (1 to 5).foreach(n => a.fail(claimed(claim(a,if(n%2==0) lane0 else freshLane)),"model-http"))
    assertEquals(job(out.jobId)._1,JobState.Failed)
    assertEquals(s.queueRow(out.jobId).attempts,5)
    for(lane <- List(lane0,bulkLane,freshLane)) assertEquals(claim(a,lane),ClaimOutcome.Idle)
    s.retry(out.jobId)
    assertEquals(taken(a,freshLane),out.jobId)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("T7 (PostgresBehaviorTest): expired leases fence old workers; the final crashed attempt becomes a visible lease-exhausted failure") { rerun { (s,job) =>
    val c=s.config; val a=s.archive
    val out=a.ingest("a",Fixtures.snapshot())
    val old=any(c,a,0).get
    val fresh=any(c,a,0).get
    assert(fresh.fence>old.fence); assert(!a.publish(old,Nil))
    (1 to 3).foreach(_ => assert(any(c,a,0).isDefined))
    for(lane <- List(lane0,bulkLane,freshLane)) assertEquals(claim(a,lane,lease=0),ClaimOutcome.Idle)
    assertEquals(job(out.jobId),(JobState.Failed,Some("lease-exhausted")))
    s.retry(out.jobId); assert(any(c,a).isDefined)
  }}
}
final class ClaimOrderRerunDummyTest extends ClaimOrderRerunContract(MemoryAdapter)
/** The PostgreSQL leg, with what only PostgreSQL has: the supersession a start of the database makes. Without the owned
  * database of scripts/test-postgres.sh every case fails, as before the contract. */
final class ClaimOrderRerunTest extends ClaimOrderRerunContract(PostgresAdapter) with ClaimOrderRequiresPostgres {
  import ClaimOrderFixtures.*

  // PostgreSQL-only: a start of the database (Database.initialize), and the Running job of an older revision that it ends, planted by SQL with a failure's code and stage.
  test("T7 (PostgresBehaviorTest): start-up supersession ends pre-existing obsolete unfinished jobs without rewriting terminal verdicts; the waiting order then claims the head") { postgres { (s,db,a) =>
    val c=s.config
    def revise(request: IngestRequest,head: Int): IngestReceipt = a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=head))
    val request=Fixtures.snapshot(); val first=a.ingest("a",request)
    assert(a.publish(any(c,a).get,Nil))
    val published=a.session("a",first.sessionId).view
    val second=revise(request,1); val third=revise(request,2)
    a.fail(any(c,a).get,IndexingBudget.exceededCode,IndexingStage.Embedding)
    val fourth=revise(request,3)
    val verdict=a.statuses("a",0,100).jobs.find(_.id==third.jobId).get
    assertEquals((verdict.state,verdict.error,verdict.failureStage),(JobState.Failed,Some(IndexingBudget.exceededCode),Some(IndexingFailureStage.Embedding)))
    db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET state='Running',error='model-timeout',failure_stage='Embedding',lease_until=now()+interval '300 seconds' WHERE id=?",second.jobId))
    db.initialize()
    val jobs=a.statuses("a",0,100).jobs
    assertEquals((jobs.find(_.id==second.jobId).get.state,jobs.find(_.id==second.jobId).get.error,jobs.find(_.id==second.jobId).get.failureStage),(JobState.Failed,Some("superseded-revision"),None))
    assertEquals(jobs.find(_.id==third.jobId).get,verdict,"an older terminal job keeps its verdict and stage")
    assertEquals(jobs.find(_.id==first.jobId).get.state,JobState.Complete)
    assertEquals(a.readSession("a",first.sessionId,Some(published)).session.view,published)
    assertEquals(taken(a,freshLane),fourth.jobId)
  }}
}
final class ClaimOrderRerunClickHouseTest extends ClaimOrderRerunContract(chronicle.storage.clickhouse.ClickHouseAdapter)
