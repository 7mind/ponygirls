package chronicle

import chronicle.api.*
import cats.effect.unsafe.implicits.global
import java.util.UUID

/** The owner's mass retry through the application's operations, on PostgreSQL (Application.operation with
  * `PreviewMassRetry`, `ApplyMassRetry`, `Receipt` and `GetReindexStatus`): who is answered, what a repeat and a
  * refused request are answered, and what a process answers whose deployment no longer executes the owner's target.
  * The rules of the port under them, on both stores, are OwnerMutationsContract's; a token at the job operations'
  * route is JobOperationsHttpTest's. */
final class MassRetryActionsTest extends munit.FunSuite {
  import ApplicationFixture.{Context,call,database,ingest}
  import MassRetryCases.{stored,unmatched}
  private def preview(c: Context,i: Identity): MassRetryPlan = call(c,i,Operation.PreviewMassRetry()) match {
    case Result.MassRetryPreview(plan) => plan
    case other => fail(s"a plan of a mass retry was to be answered: $other")
  }
  /** The job made a failure's by SQL, under the fence 7. */
  private def fail(c: Context,job: UUID,error: String,total: Int): Unit = c.db.transaction { connection =>
    Sql.exec(connection,"UPDATE ch_jobs SET state='Failed',attempts=5,fence=7,lease_until=now()+interval '60 seconds',error=?,failure_stage='Annotation',completed_windows=0,total_windows=? WHERE id=?",error,total,job)
    ()
  }
  private def envelope(plan: MassRetryPlan,confirm: Boolean): ClientEnvelope = ClientEnvelope(UUID.randomUUID(),Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,confirm))
  private def answered(c: Context,i: Identity,request: ClientEnvelope): Result = c.app.operation(i,request).unsafeRunSync()
  private def refused(c: Context,i: Identity,request: ClientEnvelope): DomainError = intercept[DomainError](answered(c,i,request))
  private def job(c: Context,id: UUID): (String,Long) = c.db.transaction(connection => Sql.one(connection,"SELECT state,fence FROM ch_jobs WHERE id=?",id)(r => (r.getString(1),r.getLong(2))).get)
  private def receipts(c: Context): Long = c.db.transaction(connection => Sql.one(connection,"SELECT count(*) FROM ch_mutations")(_.getLong(1)).get)

  test("MR.R10, MR.R12, MR.R13, MR.R15: through the application a browser session is answered the plan of its own failed jobs, which writes nothing, and the apply of that plan, which queues them and no job of another owner; the request's status is of the renewed job alone; the same request is answered its stored result, also as its receipt, and queues nothing more; another payload under its id is refused conflict") { database { c =>
    val (renewing,plain,foreign)=(ingest(c,"a","renewed"),ingest(c,"a","re-queued"),ingest(c,"b","foreign"))
    fail(c,renewing.jobId,unmatched,4); fail(c,plain.jobId,"model-http",2); fail(c,foreign.jobId,unmatched,6)
    val plan=preview(c,c.owner)
    assertEquals((plan.targetProfile,plan.counts),(c.config.profile,MassRetryCounts(1L,1L,4L,0L,RetryFailedCounts(2L,0L,0L,0L,0L,0L,0L))))
    assertEquals((receipts(c),List(renewing,plain,foreign).map(receipt => job(c,receipt.jobId))),(0L,List.fill(3)(("Failed",7L))))
    val request=envelope(plan,true)
    val applied=Result.MassRetried(MassRetryResult(request.requestId,plan.targetProfile,plan.counts))
    assertEquals(answered(c,c.owner,request),applied)
    assertEquals((receipts(c),List(renewing,plain,foreign).map(receipt => job(c,receipt.jobId))),(1L,List(("Queued",8L),("Queued",8L),("Failed",7L))))
    assertEquals(call(c,c.owner,Operation.GetReindexStatus(request.requestId)),Result.ReindexStatus(ReindexStatusResult(request.requestId,plan.targetProfile,1L,0L,0L,0L,1L)))
    // A failure of the owner's that comes later is no part of the request.
    val later=ingest(c,"a","later"); fail(c,later.jobId,unmatched,3)
    assertEquals((answered(c,c.owner,request),call(c,c.owner,Operation.Receipt(request.requestId)),receipts(c),job(c,later.jobId)),(applied,applied,1L,("Failed",7L)))
    assertEquals(refused(c,c.owner,request.copy(operation=Operation.ApplyMassRetry(plan.targetProfile,"0"*64,true))),DomainError("conflict","request ID bound to different payload"))
    assertEquals(preview(c,c.owner).counts,MassRetryCounts(0L,1L,3L,0L,RetryFailedCounts(1L,0L,0L,0L,2L,0L,0L)))
  }}

  test("MR.R10: only a browser session with Read is answered the plan and the apply of a mass retry: a bearer's identity is refused forbidden, browser session required, and a session without Read forbidden, scope required; an apply without the confirmation is refused invalid, and the plan and the apply of an owner that is not enabled unauthorized; none of them writes a job or keeps a receipt") { database { c =>
    val failed=ingest(c,"a","failed"); fail(c,failed.jobId,unmatched,4)
    val plan=preview(c,c.owner); val request=envelope(plan,true)
    val bearer=c.owner.copy(browser=false)
    val withoutRead=c.owner.copy(user=c.owner.user.copy(scopes=Nil))
    List(bearer -> DomainError("forbidden","browser session required"),withoutRead -> DomainError("forbidden","scope required")).foreach { (identity,refusal) =>
      assertEquals(intercept[DomainError](call(c,identity,Operation.PreviewMassRetry())),refusal)
      assertEquals(refused(c,identity,request),refusal)
      assertEquals(intercept[DomainError](c.auth.mutate(identity,request)),refusal)
    }
    assertEquals(refused(c,c.owner,envelope(plan,false)),DomainError("invalid","valid retry hash and explicit confirmation required"))
    c.db.transaction(connection => Sql.exec(connection,"UPDATE ch_users SET enabled=false WHERE id='a'"))
    assertEquals((intercept[DomainError](call(c,c.owner,Operation.PreviewMassRetry())).code,refused(c,c.owner,request).code),("unauthorized","unauthorized"))
    assertEquals((receipts(c),job(c,failed.jobId)),(0L,("Failed",7L)))
  }}

  test("MR.R12, MR.R13: a refused plan stays refused under its request's id when the selection returns to it: the apply of a plan beside which another job failed is refused conflict and the refusal recorded; after that job's source has a newer head the selection is the plan's again, with the plan's hash, and the request is answered the recorded refusal still, as its receipt, and queues nothing; a new request of the same plan is applied") { database { c =>
    val first=ingest(c,"a","A"); fail(c,first.jobId,unmatched,4)
    val plan=preview(c,c.owner); val request=envelope(plan,true)
    val second=ingest(c,"a","B"); fail(c,second.jobId,"model-http",2)
    assertEquals((answered(c,c.owner,request),receipts(c),job(c,first.jobId)),(stored,1L,("Failed",7L)))
    val source=c.archive.headSnapshot("a",second.sessionId)
    c.archive.ingest("a",source.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assertEquals(preview(c,c.owner).selectionHash,plan.selectionHash,"the selection is the plan's again")
    assertEquals((answered(c,c.owner,request),call(c,c.owner,Operation.Receipt(request.requestId)),receipts(c),job(c,first.jobId)),(stored,stored,1L,("Failed",7L)))
    // The plan made now has the first plan's selection and hash, and the populations as they are now: the other
    // job's failure is of a superseded revision, and its source's new head is queued.
    val fresh=preview(c,c.owner)
    val again=envelope(fresh,true)
    assertEquals(answered(c,c.owner,again),Result.MassRetried(MassRetryResult(again.requestId,fresh.targetProfile,fresh.counts)))
    assertEquals((receipts(c),job(c,first.jobId)),(2L,("Queued",8L)))
  }}

  test("MR.R12 (A3.4): after a start under another embedding space the apply of a plan that was made before is refused by the process of the earlier profile, unavailable, as its plan is: the owner's target is a profile that this process does not execute; that refusal is not recorded and writes nothing, and the request's id is free; the same request through the process that started is refused conflict, recorded and answered again") { PostgresAdapter.database(Fixtures.config()) { s =>
    import AccountFixtures.session
    val first=s.config; val next=EmbeddingSpaceCases.space(first,"space-2")
    val earlier=s.auth(first)
    val receipt=s.archive.ingest("a",Fixtures.snapshot())
    s.plant(receipt.jobId)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(unmatched),total=Some(2)))
    val plan=earlier.previewMassRetry(session(earlier,"a")._2)
    assertEquals((plan.targetProfile,plan.counts.renewed),(first.profile,1L))
    val request=ClientEnvelope(UUID.randomUUID(),Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,true))
    val changed=s.under(next)
    val before=s.queueRow(receipt.jobId)
    // A session of the earlier process, made after the start.
    val (_,old)=session(earlier,"a")
    val unserved=DomainError("unavailable","retained target profile is not executable by this deployment")
    assertEquals((intercept[DomainError](earlier.mutate(old,request)),intercept[DomainError](earlier.previewMassRetry(old))),(unserved,unserved))
    assertEquals((s.receipts("a"),s.queueRow(receipt.jobId)),(0,before))
    val auth=changed.auth(next)
    val (_,a)=session(auth,"a")
    assertEquals((auth.mutate(a,request),auth.mutate(a,request),auth.receipt(a,request.requestId),s.receipts("a"),s.queueRow(receipt.jobId)),(stored,stored,stored,1,before))
  }}
}
