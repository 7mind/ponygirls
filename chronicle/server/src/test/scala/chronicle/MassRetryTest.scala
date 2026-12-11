package chronicle

import chronicle.api.*
import io.circe.Json
import java.sql.Connection
import java.util.UUID
import scala.util.Using

/** The owner's mass retry on PostgreSQL, by its rows and its statements (MassRetry; OwnerMutations.massRetryPlan,
  * OwnerUnit.massRetry on PostgresOwnerMutations): what only this store can show of it. The rows that an apply
  * writes and those that it leaves, column by column; a re-queued job beside the job that Retry failed writes; the
  * hash of a plan, by its text; the apply's writes over a captured selection that no longer holds, which the API
  * cannot reach; an update that writes fewer jobs than the selection holds; the tables that the admitted apply and
  * the plan write; the state that the plan reads; and the refusal for the missing TEMP privilege in its place. What
  * the action is to a caller, on both stores, is OwnerMutationsContract's; what a worker then does,
  * EmbeddingSpaceJobContract's; the order of the tables beside a start, StartLockOrderTest's. */
final class MassRetryTest extends munit.FunSuite {
  import AccountFixtures.session
  import MassRetryCases.unmatched
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
  /** A store on a pool that records the statements of each transaction (RecordedTransactions), on the suite's
    * database. */
  private def recorded(run: (PostgresStore,RecordedTransactions) => Unit): Unit = database { base =>
    // The case's sessions are made through a store of its own pool: the fixture takes the accounts back for a case
    // that asked its store for them.
    base.accounts
    val transactions=new RecordedTransactions
    Using.resource(Database.withFactory(base.config,base.catalog,transactions)) { db =>
      val store=new PostgresStore(base.config,base.catalog,db)
      try run(store,transactions) finally store.close()
    }
  }
  /** The job's row made a failure's, with values that a retry writes over, each other than a retry's own: 5
    * attempts, the fence 7, a lease, a count of transient failures with their range, the retry number 3, a time
    * since which it waits, and not bulk; the two times are the same for every job. `stage` and `total`: the
    * failure's stage and its window count, or none. */
  private def fails(s: PostgresStore,job: UUID,error: String,stage: Option[IndexingStage],total: Option[Int],completed: Int): Unit = s.db.transaction { c =>
    Sql.exec(c,"""UPDATE ch_jobs SET state='Failed',attempts=5,fence=7,lease_until='2026-10-26T10:00:00Z',error=?,failure_stage=NULLIF(?,''),transient_failures=2,transient_range=1,
      annotation_retry_epoch=3,total_windows=NULLIF(?,-1),completed_windows=?,waiting_since='2026-10-26T09:00:00Z',bulk=false WHERE id=?""",error,stage.fold("")(_.toString),total.getOrElse(-1),completed,job)
    ()
  }
  /** A new source of `owner` whose job failed so. */
  private def failed(s: PostgresStore,owner: String,error: String,stage: Option[IndexingStage],total: Option[Int],completed: Int): IngestReceipt = {
    val receipt=s.archive.ingest(owner,Fixtures.snapshot())
    fails(s,receipt.jobId,error,stage,total,completed)
    receipt
  }
  /** Every job's row, whole, by the job's id. */
  private def jobs(s: PostgresStore): Map[UUID,Map[String,Json]] = s.db.transaction { c =>
    Sql.rows(c,"SELECT j.id,to_jsonb(j) AS value FROM ch_jobs j")(r => r.getObject(1,classOf[UUID]) -> Sql.json(r,"value").asObject.getOrElse(fail("a job's row is an object")).toMap).toMap
  }
  private def number(row: Map[String,Json],column: String): Long = row(column).asNumber.flatMap(_.toLong).getOrElse(fail(s"$column is no number: ${row(column)}"))
  /** The row `was` as a retry of the bulk kind writes it (RetryFailedJobs.apply): queued under the next fence and
    * the next retry number, with no attempt, lease, transient failure or window count, as bulk work that waits
    * since `since`; every other column as it was, the run and the recorded failure among them. */
  private def requeued(was: Map[String,Json],since: Json): Map[String,Json] = was++Map("state" -> Json.fromString("Queued"),"attempts" -> Json.fromInt(0),"lease_until" -> Json.Null,
    "transient_failures" -> Json.fromInt(0),"transient_range" -> Json.Null,"fence" -> Json.fromLong(number(was,"fence")+1),"annotation_retry_epoch" -> Json.fromLong(number(was,"annotation_retry_epoch")+1),
    "completed_windows" -> Json.fromInt(0),"total_windows" -> Json.Null,"waiting_since" -> since,"bulk" -> Json.True)
  /** The row `was` as a mass retry renews it: [[requeued]], under the run `run` and with no recorded failure. */
  private def renewed(was: Map[String,Json],since: Json,run: Json): Map[String,Json] = requeued(was,since)++Map("run_id" -> run,"error" -> Json.Null,"failure_stage" -> Json.Null)
  private final case class Request(id: UUID,profile: String,hash: String,result: Json)
  private def requests(s: PostgresStore): Map[String,List[Request]] = s.db.transaction { c =>
    Sql.rows(c,"SELECT owner,request_id,target_profile,selection_hash,result FROM ch_reindex_requests ORDER BY owner,request_id")(r => r.getString(1) -> Request(r.getObject(2,classOf[UUID]),r.getString(3),r.getString(4),Sql.json(r,"result")))
  }.groupMap(_._1)(_._2)
  private final case class Member(owner: String,request: UUID,session: UUID,revision: Int,job: UUID,run: UUID,epoch: Long,previous: Option[UUID],completed: Option[UUID],retirement: Option[UUID])
  private def members(s: PostgresStore): Set[Member] = s.db.transaction { c =>
    def id(r: java.sql.ResultSet,column: Int): Option[UUID] = Option(r.getObject(column,classOf[UUID]))
    Sql.rows(c,"SELECT owner,request_id,session_id,revision,job_id,run_id,target_epoch,previous_generation,completed_generation,retirement_generation FROM ch_reindex_members")(r =>
      Member(r.getString(1),id(r,2).get,id(r,3).get,r.getInt(4),id(r,5).get,id(r,6).get,r.getLong(7),id(r,8),id(r,9),id(r,10))).toSet
  }
  private def target(s: PostgresStore,owner: String): OwnerTarget = { val row=s.queue.owners(owner); OwnerTarget(row.profile,row.targetEpoch) }
  private def applied(s: PostgresStore,owner: String): (MassRetryPlan,MassRetryResult) = {
    val plan=s.mutations.massRetryPlan(owner)(_ => ())
    (plan,s.mutations.mutate(owner)(_.massRetry(UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true)))
  }
  /** The hash of a plan, by its text: SHA-256 over the canonical JSON of the version, the owner, its target profile
    * and epoch, its indexing epoch, and each selected job with its fence and whether it is renewed, in the order of
    * the jobs' ids as PostgreSQL orders them. */
  private def hash(owner: String,target: OwnerTarget,indexingEpoch: Long,selected: List[(UUID,Long,Boolean)]): String = Wire.hash(Wire.canonical(Json.arr(
    Json.fromString("mass-retry-current-failed-v1"),Json.fromString(owner),Json.fromString(target.profile),Json.fromLong(target.epoch),Json.fromLong(indexingEpoch),
    Json.fromValues(selected.sortBy(_._1.toString).map((job,fence,renewed) => Json.arr(Json.fromString(job.toString),Json.fromLong(fence),Json.fromBoolean(renewed)))))))

  test("MR.R1, MR.R3, MR.R14, MR.R22: the rows of an apply, column by column: a renewed job is queued under the next fence and the next retry number with no attempt, lease, transient failure, window count or recorded failure, under another run; a re-queued job the same with its run and its recorded failure; every selected job is bulk work that waits from one time; no other column of them and no other job's row is written; the request has one row, with the plan's hash and a result that reads as a rebuild's of the renewed jobs, and a member's row for each renewed job: its session and revision, the job with its new run, the owner's target epoch as it stands, the generation that the session publishes or none, and no completion and no retirement; the owner's target is as it was") { database { s =>
    s.targetEpoch("a",4L)
    // A renewed job of a session that is published at its head, and one of a session that publishes nothing.
    val published=s.archive.ingest("a",Fixtures.snapshot())
    assert(ArchiveStateFixtures.switched(s,ArchiveStateFixtures.claim(s,"a",300)))
    val generation=s.archive.session("a",published.sessionId).view.generationId.getOrElse(fail("the session publishes nothing"))
    fails(s,published.jobId,unmatched,Some(IndexingStage.Annotation),Some(3),2)
    val unpublished=failed(s,"a",unmatched,Some(IndexingStage.Annotation),None,0)
    val plain=List(failed(s,"a","model-http",Some(IndexingStage.Embedding),Some(5),5),failed(s,"a","lease-exhausted",None,None,0))
    val others=List(s.archive.ingest("a",Fixtures.snapshot()),failed(s,"b",unmatched,Some(IndexingStage.Annotation),Some(7),0))
    val before=jobs(s); val aimed=target(s,"a")
    val (plan,result)=applied(s,"a")
    assertEquals(result.counts,MassRetryCounts(2L,2L,3L,1L,RetryFailedCounts(4L,0L,0L,0L,1L,0L,0L)))
    val after=jobs(s)
    val since=after(published.jobId)("waiting_since")
    assert(!since.isNull,"the selected jobs wait since the apply")
    List(published,unpublished).foreach { receipt =>
      val run=after(receipt.jobId)("run_id")
      assert(run!=before(receipt.jobId)("run_id") && run.isString,s"a renewed job has another run: $run")
      assertEquals(after(receipt.jobId),renewed(before(receipt.jobId),since,run),"a renewed job")
    }
    plain.foreach(receipt => assertEquals(after(receipt.jobId),requeued(before(receipt.jobId),since),"a re-queued job"))
    others.foreach(receipt => assertEquals(after(receipt.jobId),before(receipt.jobId),"a job outside the selection"))
    assertEquals(after.keySet,before.keySet)
    assertEquals(requests(s),Map("a" -> List(Request(result.requestId,aimed.profile,plan.selectionHash,Wire.encode(OwnerReindexResult.codecJson,OwnerReindexResult(result.requestId,aimed.profile,2L,2L,0L,0L))))))
    def run(job: UUID): UUID = UUID.fromString(after(job)("run_id").asString.get)
    assertEquals(members(s),Set(Member("a",result.requestId,published.sessionId,1,published.jobId,run(published.jobId),4L,Some(generation),None,None),
      Member("a",result.requestId,unpublished.sessionId,1,unpublished.jobId,run(unpublished.jobId),4L,None,None,None)))
    assertEquals(target(s,"a"),aimed)
  }}

  test("MR.R2, MR.R3: a re-queued job is written exactly as Retry failed writes it: of two owners with the same failed jobs, none of the renewed kind, a mass retry of the one and a Retry failed of the other leave the same rows, column for column but for the ids and the apply's time, each job with its run; the mass retry renews nothing and writes no request row and no member's") { database { s =>
    val failures=List[(String,Option[IndexingStage],Option[Int],Int)](("model-http",Some(IndexingStage.Annotation),Some(5),3),("model-timeout",Some(IndexingStage.Embedding),Some(2),2),
      ("lease-exhausted",None,None,0),("annotation-attempts-exhausted",Some(IndexingStage.Annotation),Some(9),4),("embedding-space-superseded",None,None,0))
    def owned(owner: String): List[UUID] = failures.map((error,stage,total,completed) => failed(s,owner,error,stage,total,completed).jobId)
    val (mass,plainly)=(owned("a"),owned("b"))
    /** A job's row without what tells one job from its twin: its ids, and the time since which it waits. */
    def twin(row: Map[String,Json]): Map[String,Json] = row--List("id","session_id","run_id","waiting_since")
    val before=jobs(s)
    assertEquals(mass.map(job => twin(before(job))),plainly.map(job => twin(before(job))),"the two owners' jobs are the same before")
    val (_,result)=applied(s,"a")
    assertEquals((result.counts,s.retryFailed("b")),(MassRetryCounts(5L,0L,0L,0L,RetryFailedCounts(5L,0L,0L,0L,0L,0L,0L)),5L))
    val after=jobs(s)
    assertEquals(mass.map(job => twin(after(job))),plainly.map(job => twin(after(job))),"the rows of a mass retry beside those of Retry failed")
    (mass++plainly).foreach(job => assertEquals(after(job),requeued(before(job),after(job)("waiting_since")),"what either retry writes of a job"))
    assertEquals((mass.map(after(_)("waiting_since")).distinct.size,plainly.map(after(_)("waiting_since")).distinct.size),(1,1),"each apply's jobs wait from its one time")
    assertEquals((requests(s),members(s)),(Map.empty[String,List[Request]],Set.empty[Member]))
  }}

  test("MR.R11: the hash of a plan is of the version's text, the owner, its target profile and epoch, its indexing epoch, and each selected job with its fence and its treatment, in the order of the jobs' ids: computed from those it is the plan's, for a selection of both treatments under a target epoch and an indexing epoch that are not 0, and for an empty selection") { database { s =>
    s.targetEpoch("a",6L)
    s.chooseIndexing("a",false); s.chooseIndexing("a",true)
    val indexingEpoch=s.queue.owners("a").indexingEpoch
    assert(indexingEpoch>0,s"the owner's indexing epoch moved: $indexingEpoch")
    val selected=List.tabulate(12)(index => failed(s,"a",if(index%3==0) unmatched else "model-http",Some(IndexingStage.Annotation),Some(index),0).jobId)
    s.db.transaction { c => selected.zipWithIndex.foreach((job,index) => Sql.exec(c,"UPDATE ch_jobs SET fence=? WHERE id=?",100L+index,job)); () }
    val plan=s.mutations.massRetryPlan("a")(_ => ())
    assertEquals(plan.selectionHash,hash("a",target(s,"a"),indexingEpoch,selected.zipWithIndex.map((job,index) => (job,100L+index,index%3==0))))
    assertEquals(s.mutations.massRetryPlan("c")(_ => ()).selectionHash,hash("c",target(s,"c"),0L,Nil))
  }}

  test("MR.R1 (ruling 4, entry 2): a failed job under a source that is marked a tombstone is no job of a mass retry: of an owner with a failed job of each treatment under a live source and one of each under a tombstoned source, the plan counts the two of the live sources and its hash is of them alone; an apply under the hash of those two, which the case computes, captures them alone and is applied; no column of a job under a tombstone is written, the cohort is of the one renewed job of a live source, and the plan afterwards is of an empty selection") { database { s =>
    val (renewing,plain)=(failed(s,"a",unmatched,Some(IndexingStage.Annotation),Some(3),0),failed(s,"a","model-http",Some(IndexingStage.Embedding),Some(2),2))
    val buried=List(failed(s,"a",unmatched,Some(IndexingStage.Annotation),Some(5),0),failed(s,"a","model-http",Some(IndexingStage.Annotation),Some(4),1))
    // The source's row as the owner's purge writes it (PostgresOwnerMutations.purge: a tombstone that publishes
    // nothing), and nothing else of a purge. The product leaves no such state: a purge deletes its session's jobs
    // in the same unit, so no job stands under a tombstoned source. The case writes the rows itself, below the API.
    s.db.transaction { c => buried.foreach(receipt => assertEquals(Sql.exec(c,"UPDATE ch_sources SET tombstone=true,published=NULL WHERE id=? AND owner='a'",receipt.sessionId),1)); () }
    val (before,aimed,indexingEpoch)=(jobs(s),target(s,"a"),s.queue.owners("a").indexingEpoch)
    // The two jobs are of the selected kind in everything but their source's tombstone.
    val kind=s.db.transaction(c => Sql.rows(c,"SELECT j.id FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id WHERE s.owner='a' AND s.tombstone AND j.revision=s.revision AND j.profile=? AND j.state='Failed'",aimed.profile)(_.getObject(1,classOf[UUID])).toSet)
    assertEquals(kind,buried.map(_.jobId).toSet,"failed jobs of the owner, of their sources' head revision, at the owner's target profile")
    val counts=MassRetryCounts(1L,1L,3L,0L,RetryFailedCounts(2L,0L,0L,0L,0L,0L,0L))
    val selection=hash("a",aimed,indexingEpoch,List((renewing.jobId,7L,true),(plain.jobId,7L,false)))
    val plan=s.mutations.massRetryPlan("a")(_ => ())
    // The apply is given the hash that the case computed of the two jobs, not the plan's: it is applied only where
    // what it captured is exactly those two.
    val request=UUID.randomUUID()
    val applied: Either[DomainError,MassRetryResult] = try Right(s.mutations.mutate("a")(_.massRetry(request,aimed.profile,selection,true))) catch { case refusal: DomainError => Left(refusal) }
    assertEquals((plan.counts,plan.selectionHash,applied),(counts,selection,Right(MassRetryResult(request,aimed.profile,counts))),"the plan's counts and hash, and the apply of the hash of the two jobs of live sources")
    val after=jobs(s)
    buried.foreach(receipt => assertEquals(after(receipt.jobId),before(receipt.jobId),"a job under a tombstoned source"))
    val (since,run)=(after(plain.jobId)("waiting_since"),after(renewing.jobId)("run_id"))
    assert(run!=before(renewing.jobId)("run_id") && run.isString && !since.isNull,s"the renewed job has another run, and both wait since the apply: $run $since")
    assertEquals((after(renewing.jobId),after(plain.jobId),after.keySet),(renewed(before(renewing.jobId),since,run),requeued(before(plain.jobId),since),before.keySet))
    assertEquals(requests(s),Map("a" -> List(Request(request,aimed.profile,selection,Wire.encode(OwnerReindexResult.codecJson,OwnerReindexResult(request,aimed.profile,1L,1L,0L,0L))))),"the request's row holds the hash of what the apply captured")
    assertEquals(members(s),Set(Member("a",request,renewing.sessionId,1,renewing.jobId,UUID.fromString(run.asString.get),aimed.epoch,None,None,None)))
    // The jobs under the tombstones are the owner's only failed jobs now, and still none of its selection.
    val later=s.mutations.massRetryPlan("a")(_ => ())
    assertEquals((later.counts,later.selectionHash),(MassRetryCounts(0L,0L,0L,0L,RetryFailedCounts(0L,0L,0L,0L,2L,0L,0L)),hash("a",aimed,indexingEpoch,Nil)))
  }}

  for((drift,statement) <- List("whose fence is no longer the captured one" -> "UPDATE ch_jobs SET fence=fence+1 WHERE id=?","whose state is no longer Failed" -> "UPDATE ch_jobs SET state='Queued' WHERE id=?"); treated <- List("renewed","re-queued"))
  test(s"MR.R1 (A3.8, A4.7; fault 4): the apply's writes, called with a captured selection of a renewed and a re-queued job in which the $treated one is a job $drift, report the mismatch, the fault internal, and nothing of them stays: no job's row is written, and there is no request row and no member's row. Through the API the case cannot arise: the selection locks the jobs that it captures, and the plan's hash binds each fence") { database { s =>
    val (renewing,plain)=(failed(s,"a",unmatched,Some(IndexingStage.Annotation),Some(3),0),failed(s,"a","model-http",Some(IndexingStage.Annotation),Some(2),1))
    val drifted=if(treated=="renewed") renewing else plain
    val (before,aimed)=(jobs(s),target(s,"a"))
    val refused=intercept[DomainError](s.db.transaction { c =>
      Sql.exec(c,MassRetry.capture)
      List(renewing -> true,plain -> false).foreach((receipt,renew) => Sql.exec(c,s"INSERT INTO pg_temp.${MassRetry.selection} SELECT id,fence,? FROM ch_jobs WHERE id=?",renew,receipt.jobId))
      // The job changes after its capture, which the selection's lock on its row does not allow outside this case.
      Sql.exec(c,statement,drifted.jobId)
      MassRetry.queue(c,"a",UUID.randomUUID(),aimed,"0"*64)
    })
    assertEquals(refused,DomainError("internal","locked mass retry selection changed"))
    assertEquals((jobs(s),requests(s),members(s)),(before,Map.empty[String,List[Request]],Set.empty[Member]))
  }}

  test("MR.R12 (A4.7): an admitted apply whose update writes fewer jobs than its selection holds, of a selection of both treatments in which the job left out is a re-queued one, is the fault internal, and nothing of the apply survives: no job's row is written, there is no request row, no member's row and no receipt, and the request's id is free: the same request is then applied") { database { s =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a")
    val renewing=failed(s,"a",unmatched,Some(IndexingStage.Annotation),Some(3),0)
    val plain=List(failed(s,"a","model-http",Some(IndexingStage.Annotation),Some(2),1),failed(s,"a","model-timeout",Some(IndexingStage.Embedding),Some(2),2))
    val plan=auth.previewMassRetry(a)
    assertEquals((plan.counts.renewed,plan.counts.requeued),(1L,2L))
    val request=ClientEnvelope(UUID.randomUUID(),Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,true))
    val before=jobs(s)
    // The case's own trigger leaves one captured job's row as it is, whatever statement updates it: the apply's
    // update then returns one row fewer than it captured.
    val name="mass_retry_short_"+UUID.randomUUID().toString.replace("-","")
    s.db.transaction { c =>
      Sql.exec(c,s"CREATE FUNCTION $name() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RETURN NULL; END'")
      Sql.exec(c,s"CREATE TRIGGER $name BEFORE UPDATE ON ch_jobs FOR EACH ROW WHEN (OLD.id='${plain.head.jobId}'::uuid) EXECUTE FUNCTION $name()")
      ()
    }
    try {
      assertEquals(intercept[DomainError](auth.mutate(a,request)),DomainError("internal","locked mass retry selection changed"))
      assertEquals((jobs(s),requests(s),members(s),s.receipts("a")),(before,Map.empty[String,List[Request]],Set.empty[Member],0))
      assertEquals(intercept[DomainError](auth.receipt(a,request.requestId)).code,"not-found")
    } finally s.db.transaction { c => Sql.exec(c,s"DROP TRIGGER $name ON ch_jobs"); Sql.exec(c,s"DROP FUNCTION $name()"); () }
    assertEquals(auth.mutate(a,request),Result.MassRetried(MassRetryResult(request.requestId,plan.targetProfile,plan.counts)))
    assertEquals((jobs(s)(renewing.jobId)("state"),plain.map(receipt => jobs(s)(receipt.jobId)("state")),s.receipts("a")),(Json.fromString("Queued"),List.fill(2)(Json.fromString("Queued")),1))
  }}

  /** The relations that the statements write, in the order in which they first name one so: the target of an
    * INSERT, an UPDATE or a DELETE, wherever it stands in a statement and in whatever case it is written, and a
    * table made, emptied or dropped; a temporary table by its bare name. A row lock (`FOR UPDATE`, `FOR NO KEY
    * UPDATE`) and an upsert's `DO UPDATE SET` write no relation of their own. */
  private val writing="""(?i)(?<!\bfor\s)(?<!\bkey\s)(?<!\bdo\s)\b(?:insert\s+into|update|delete\s+from|create\s+temp\s+table|drop\s+table|truncate)\s+(?:only\s+)?(?:pg_temp\.)?([a-z][a-z0-9_]*)""".r
  private def written(statements: List[String]): List[String] = statements.flatMap(statement => writing.findAllMatchIn(statement).map(_.group(1).toLowerCase)).distinct
  /** The transactions that `work` commits, each as its statements. */
  private def sent(transactions: RecordedTransactions)(work: => Any): List[List[String]] = { transactions.taken(); work; transactions.taken() }

  test("MR.R9, MR.R11: by their recorded statements, the admitted apply of a mass retry writes the jobs, the request's row, the members' rows, its receipt and its temporary table, and no other relation: none of the sources, the groups with their members and invitations, the users, the owners' targets, the account tables or the security epoch; one that renews no job writes neither the request's row nor a member's; and the plan writes no relation at all") { recorded { (s,transactions) =>
    val auth=s.auth(s.config)
    val (_,a)=session(auth,"a"); val (_,b)=session(auth,"b")
    failed(s,"a",unmatched,Some(IndexingStage.Annotation),Some(3),0); failed(s,"a","model-http",Some(IndexingStage.Annotation),Some(2),1)
    failed(s,"b","model-http",Some(IndexingStage.Annotation),Some(2),1)
    def unit(of: Identity): (List[String],List[String]) = {
      var plan=Option.empty[MassRetryPlan]
      val planning=sent(transactions) { plan=Some(auth.previewMassRetry(of)) }
      val applying=sent(transactions)(auth.mutate(of,ClientEnvelope(UUID.randomUUID(),Operation.ApplyMassRetry(plan.get.targetProfile,plan.get.selectionHash,true))))
      assertEquals((planning.size,applying.size),(1,1),s"a plan and an apply are one transaction each: $planning; $applying")
      (planning.head,applying.head)
    }
    val (planA,applyA)=unit(a); val (planB,applyB)=unit(b)
    assertEquals(written(applyA).toSet,Set("ch_jobs","ch_reindex_requests","ch_reindex_members","ch_mutations",MassRetry.selection),applyA.mkString("\n"))
    assertEquals(written(applyB).toSet,Set("ch_jobs","ch_mutations",MassRetry.selection),applyB.mkString("\n"))
    assertEquals((written(planA),written(planB)),(Nil,Nil),(planA++planB).mkString("\n"))
    assert(List(planA,applyA).forall(_.exists(_.contains("ch_jobs"))),"each unit read the jobs")
  }}

  /** Connections that tell, of each statement that names the jobs, the transaction in which it is prepared: its
    * isolation, and whether it is declared read only. */
  private final class Observed extends ponygirls.runtime.JdbcConnectionFactory {
    val seen=new java.util.concurrent.ConcurrentLinkedQueue[(Int,Boolean)]()
    def open(url: String,properties: java.util.Properties): Connection = {
      val c=java.sql.DriverManager.getConnection(url,properties)
      java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[Connection]),new java.lang.reflect.InvocationHandler {
        def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
          val args=Option(raw).getOrElse(Array.empty[AnyRef])
          if(method.getName=="prepareStatement") args.headOption.foreach { case sql: String if sql.contains("ch_jobs") => seen.add((c.getTransactionIsolation,c.isReadOnly)); case _ => () }
          try method.invoke(c,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        }
      }).asInstanceOf[Connection]
    }
    def taken(): List[(Int,Boolean)] = Iterator.continually(seen.poll()).takeWhile(_!=null).toList
  }

  test("MR.R11 (A3.7): the plan of a mass retry is read in a transaction of REPEATABLE READ that is declared read only, and from one state: a plan whose transaction stands before its first read of the jobs while another failed job of the owner is committed answers the counts and the hash of the state it began with, the plan made before; the plan made afterwards counts the job and has another hash") { database { base =>
    val (observed,transactions)=(new Observed,new RecordedTransactions)
    Using.resource(Database.withFactory(base.config,base.catalog,observed)) { db =>
      val store=new PostgresStore(base.config,base.catalog,db)
      try {
        failed(store,"a",unmatched,Some(IndexingStage.Annotation),Some(3),0)
        val mutations=store.mutations
        observed.taken()
        mutations.massRetryPlan("a")(_ => ())
        val states=observed.taken()
        assert(states.nonEmpty,"the plan read the jobs")
        assertEquals(states.distinct,List((Connection.TRANSACTION_REPEATABLE_READ,true)))
      } finally store.close()
    }
    Using.resource(Database.withFactory(base.config,base.catalog,transactions)) { db =>
      val store=new PostgresStore(base.config,base.catalog,db)
      try {
        val before=base.mutations.massRetryPlan("a")(_ => ())
        val mutations=store.mutations
        val hold=transactions.hold("ch_jobs")
        try {
          val reading=UploadHooks.started("mass-retry-plan")(mutations.massRetryPlan("a")(_ => ()))._2
          assert(UploadHooks.await(hold.standing || reading.isDone) && !reading.isDone,"the plan did not come to its read of the jobs")
          failed(base,"a","model-http",Some(IndexingStage.Annotation),Some(2),1)
          hold.release()
          assertEquals(UploadHooks.outcome(reading),before)
        } finally hold.release()
        val after=base.mutations.massRetryPlan("a")(_ => ())
        assertEquals((after.counts.retry.eligibleCurrentFailed,after.counts.requeued,after.selectionHash==before.selectionHash),(2L,1L,false))
      } finally store.close()
    }
  }}

  test("MR.R12 (A4.4): a role without the TEMP privilege on the database is refused the apply of a mass retry, unavailable, after the request's validation and before the owner's indexing is asked: with a request that is not confirmed the refusal is invalid, and with the owner's indexing off it is unavailable still; no job is written") { database { s =>
    failed(s,"a",unmatched,Some(IndexingStage.Annotation),Some(3),0)
    val plan=s.mutations.massRetryPlan("a")(_ => ())
    val before=jobs(s)
    val role="mass_retry_"+UUID.randomUUID().toString.replace("-","")
    val name=s.db.transaction(c => Sql.one(c,"SELECT current_database()")(_.getString(1)).get)
    def quote(value: String): String = "\""+value.replace("\"","\"\"")+"\""
    s.chooseIndexing("a",false)
    s.db.transaction { c =>
      Sql.exec(c,s"CREATE ROLE $role LOGIN PASSWORD '${Fixtures.databasePassword}' NOSUPERUSER NOCREATEDB NOCREATEROLE")
      Sql.exec(c,s"GRANT USAGE ON SCHEMA public TO $role")
      Sql.exec(c,s"GRANT SELECT,INSERT,UPDATE ON ch_users,ch_sources,ch_jobs,ch_mutations,ch_owner_targets TO $role")
      Sql.exec(c,s"GRANT SELECT ON ch_index_profiles,ch_embedding_spaces TO $role")
      Sql.exec(c,s"REVOKE TEMP ON DATABASE ${quote(name)} FROM PUBLIC")
      ()
    }
    try {
      val config=s.config.copy(databaseUser=role)
      Using.resource(Fixtures.database(config,IndexProfileCatalog.current(config))) { db =>
        assert(!db.transaction(c => Sql.one(c,"SELECT has_database_privilege(current_user,current_database(),'TEMP')")(_.getBoolean(1)).get))
        val mutations=new PostgresOwnerMutations(new PostgresAccountUnits(db))
        def apply(confirm: Boolean): DomainError = intercept[DomainError](mutations.mutate("a")(_.massRetry(UUID.randomUUID(),plan.targetProfile,plan.selectionHash,confirm)))
        assertEquals((apply(false).code,apply(true)),("invalid",DomainError("unavailable","bulk retry requires database TEMP privilege")))
      }
      assertEquals(jobs(s),before)
    } finally s.db.transaction { c =>
      Sql.exec(c,s"GRANT TEMP ON DATABASE ${quote(name)} TO PUBLIC")
      Sql.exec(c,s"DROP OWNED BY $role"); Sql.exec(c,s"DROP ROLE $role"); ()
    }
  }}
}
