package chronicle

import chronicle.api.*
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}
import java.sql.Connection
import java.time.{Instant,OffsetDateTime}
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.{Callable,Executors,TimeUnit}
import scala.concurrent.duration.*
import scala.util.Using

/** T3 (claim-order design §3; spec §5.2) on both stores: every event that queues a job gives it the time since which it
  * waits and its class (`ch_jobs.waiting_since`, `bulk`) as its row of the table says, and every other event keeps both
  * (JobClaims, "The store's clock"), under the default configuration. A fresh value is the store's time of the unit of work
  * that wrote it, on PostgreSQL its transaction's `now()`: a case bounds it by two readings of the store's clock, before
  * the event and after it (no sleeps; an in-memory store's clock stands still, so there both readings are that time), and
  * compares the jobs of one event with each other. Inherited and kept values are compared exactly with planted ones. A
  * case arranges and reads its jobs through the store's hooks (QueueHooks) and the archive's ports. The claims of the
  * cases are those of `claimOrder` (the legs of the waiting order: the same cases, the claims of lane 0). What only
  * PostgreSQL can arrange or assert of T3 is in its leg (ClaimOrderColumnsTest). */
abstract class ClaimOrderColumnsContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  import ClaimOrderFixtures.Planted
  import UploadFixtures.{Content,header,pi}
  protected def claimOrder: ClaimOrderSetting = ClaimOrderSetting.SourceId
  /** One empty store for one case, on the configuration of the suite's claim order. */
  protected def store(f: ContractStore => Unit): Unit = ClaimOrderFixtures.store(adapter,ClaimOrderFixtures.ordered(Fixtures.config(),claimOrder))(f)
  protected def claimOwner(s: ContractStore,owner: String): Option[Claim] =
    ClaimOrderFixtures.claimIn(claimOrder,s.archive,s.catalog.knownProfiles,ClaimScope.Owner(owner),300)
  protected type Order = (Option[Instant],Option[Boolean])
  protected def order(s: ContractStore,job: UUID): Order = { val row=s.queueRow(job); (row.waitingSince,row.bulk) }
  protected def state(s: ContractStore,job: UUID): (JobState,Option[String]) = { val row=s.queueRow(job); (row.state,row.error) }
  private var planted=0
  /** Distinct planted values per call (a day per call, all long before either store's clock; PostgreSQL keeps
    * microseconds): an inherited value is recognized exactly. */
  protected def plant(s: ContractStore,job: UUID,bulk: Boolean): Order = {
    planted+=1
    s.plant(job)(_.copy(waitingSince=Some(Instant.parse("1991-02-03T04:05:06.123456Z").plus(planted.toLong,ChronoUnit.DAYS)),bulk=Some(bulk)))
    val value=order(s,job); assertEquals(value._2,Some(bulk)); value
  }
  /** `since` is a time of the store's clock between its readings `before` and `after`, which a case takes before and
    * after an event: the store's time of the event's unit of work. */
  private def within(since: Option[Instant],before: Instant,after: Instant): Boolean = since.exists(value => !value.isBefore(before) && !value.isAfter(after))
  /** The job is fresh work, waiting since the time of an event between the two readings. */
  protected def fresh(s: ContractStore,job: UUID,before: Instant,after: Instant,what: String="job"): Unit = {
    val (since,bulk)=order(s,job)
    assertEquals(bulk,Some(false),s"$what $job is fresh work")
    assert(within(since,before,after),s"$what $job waits from its transaction's now(): $since not in [$before,$after]")
  }
  /** The jobs are bulk work, all waiting since one time, that of an event between the two readings. */
  private def bulkTogether(s: ContractStore,jobs: List[UUID],before: Instant,after: Instant): Unit = {
    val orders=jobs.map(order(s,_))
    assertEquals(orders.map(_._2),jobs.map(_ => Option(true)),"bulk work")
    assertEquals(orders.map(_._1).distinct.size,1,s"one value for all the jobs: $orders")
    assert(within(orders.head._1,before,after),s"the jobs wait from their transaction's now(): ${orders.head._1} not in [$before,$after]")
  }
  protected def epoch(s: ContractStore,owner: String): Long = s.queue.owners(owner).indexingEpoch
  /** The owner's indexing epoch moves while indexing stays allowed (a quick off-on). */
  private def offOn(s: ContractStore,owner: String): Unit = {
    val before=epoch(s,owner)
    s.chooseIndexing(owner,false); s.chooseIndexing(owner,true)
    assertNotEquals(epoch(s,owner),before)
  }
  /** A source of `owner` and its revisions through the archive's ingest. */
  protected final class Source(val archive: SessionArchive,val owner: String) {
    val identity: SourceIdentity = UploadFixtures.source()
    var content: Content = header(3)++pi("u1","s","user","synthetic claim-order question",1)
    var revision = 0
    private def switched(): IngestReceipt = { val receipt=archive.ingest(owner,UploadFixtures.request(identity,revision,content)); revision=receipt.revision; receipt }
    /** The first revision; then each an append to the head's content. */
    def ingest(): IngestReceipt = {
      if(revision>0) content=content++pi(s"a$revision",if(revision==1) "u1" else s"a${revision-1}","assistant",s"synthetic answer $revision",revision+1)
      switched()
    }
    /** The next revision as a full replacement: content that does not extend the head's. */
    def replace(): IngestReceipt = { content=header(3)++pi("u1","s","user",s"synthetic rewrite of revision $revision",1); switched() }
  }
  /** States a case gives a job without the operations that lead to them (ContractStore.plant), beside Planted's: Queued
    * as it is, deferred with its window count, Failed at its last attempt. */
  private val queued: QueueRow => QueueRow = _.copy(state=JobState.Queued)
  private val deferred: QueueRow => QueueRow = _.copy(state=JobState.Queued,total=Some(150))
  protected val exhausted: QueueRow => QueueRow = _.copy(state=JobState.Failed,attempts=5,error=Some("model-http"))
  /** The unfinished predecessors that a revision switch ends superseded, by name. */
  protected def supersedable(s: ContractStore): List[(String,QueueRow => QueueRow)] =
    List("Queued" -> queued,"held" -> Planted.held(s),"deferred" -> deferred,"lease-ended Running" -> Planted.leaseEnded(s))
  /** Every state a job is retried from, by name. */
  protected def retriable(s: ContractStore): List[(String,QueueRow => QueueRow)] =
    List("Queued" -> queued,"held" -> Planted.held(s),"deferred" -> deferred,"leased Running" -> Planted.leased(s),"lease-ended Running" -> Planted.leaseEnded(s),"Failed" -> exhausted,"Complete" -> Planted.complete)

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("T3 r1: a source's first job, by direct ingest, and an opted-out owner's, waits from its transaction's now() as fresh work") { store { s =>
    val before=s.now
    val request=Fixtures.snapshot(); val ingested=s.archive.ingest("a",request)
    s.chooseIndexing("b",false)
    val optedOut=s.archive.ingest("b",Fixtures.snapshot())
    val after=s.now
    List(ingested,optedOut).foreach(receipt => fresh(s,receipt.jobId,before,after))
    assertEquals(state(s,optedOut.jobId),(JobState.Queued,None))
    // The switch over a finished job is the switch over none: its job waits from the switch as fresh work, and the
    // finished job is not written.
    s.plant(ingested.jobId)(Planted.complete); val finished=plant(s,ingested.jobId,bulk=true)
    val switching=s.now
    val switched=s.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    fresh(s,switched.jobId,switching,s.now)
    assertEquals((state(s,ingested.jobId)._1,order(s,ingested.jobId)),(JobState.Complete,finished))
  }}

  on(StorePart.Content,StorePart.Jobs)("T3 r2/QA-i: append and full replacement over a Queued, held, deferred or lease-ended Running predecessor inherit its waiting_since and bulk") { store { s =>
    // Through the archive's ingest, which switches by the one rule: an append extends the head's content, a replacement does not.
    for((name,predecessor) <- supersedable(s); append <- List(true,false)) {
      val source=new Source(s.archive,"a"); val one=source.ingest()
      s.plant(one.jobId)(predecessor)
      val inherited=plant(s,one.jobId,bulk=append)
      val two=if(append) source.ingest() else source.replace()
      assertEquals(order(s,two.jobId),inherited,s"$name append=$append")
      assertEquals(state(s,one.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("T3 QA-ii vs D3a: a validly leased predecessor whose indexing epoch moved is inherited; one of the current epoch is not") { store { s =>
    def leasedSource(owner: String): (Source,UUID,Order) = {
      val source=new Source(s.archive,owner); val first=source.ingest()
      val claim=claimOwner(s,owner).get
      assertEquals(claim.jobId,first.jobId)
      (source,first.jobId,plant(s,first.jobId,bulk=true))
    }
    val (current,currentJob,_)=leasedSource("a")
    val before=s.now; val successor=current.ingest(); val after=s.now
    assertEquals(state(s,currentJob),(JobState.Running,None),"a valid lease keeps its claim")
    fresh(s,successor.jobId,before,after)
    val (moved,movedJob,inherited)=leasedSource("b")
    offOn(s,"b")
    val replaced=moved.ingest()
    assertEquals(state(s,movedJob),(JobState.Running,None),"a valid lease keeps its claim whatever its epoch")
    assertEquals(order(s,replaced.jobId),inherited)
  }}

  on(StorePart.Content,StorePart.Jobs)("T3 QA-iii: with a lease-ended older Running job and a queued head, the switch inherits the queued head's values") { store { s =>
    val source=new Source(s.archive,"a"); val first=source.ingest()
    assertEquals(claimOwner(s,"a").map(_.jobId),Some(first.jobId))
    val second=source.ingest()
    plant(s,first.jobId,bulk=false)
    val head=plant(s,second.jobId,bulk=true)
    s.plant(first.jobId)(Planted.ended(s))
    val third=source.ingest()
    assertEquals(List(first,second).map(r => state(s,r.jobId)),List.fill(2)((JobState.Failed,Some(Jobs.supersededRevision))))
    assertEquals(order(s,third.jobId),head)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("T3 r4: RetryJob from every state queues the job from its transaction's now() as fresh work") { store { s =>
    for((name,prior) <- retriable(s)) {
      val receipt=new Source(s.archive,"a").ingest()
      s.plant(receipt.jobId)(prior); plant(s,receipt.jobId,bulk=true)
      val before=s.now; s.retry(receipt.jobId); val after=s.now
      fresh(s,receipt.jobId,before,after,s"the $name job")
      assertEquals(state(s,receipt.jobId)._1,JobState.Queued,name)
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("T3 r5: one bulk retry-failed apply queues all its jobs at its transaction's now() as bulk work; others keep theirs") { store { s =>
    val failed=List.fill(3)(new Source(s.archive,"a").ingest().jobId)
    failed.zipWithIndex.foreach { (id,n) => s.plant(id)(exhausted); plant(s,id,bulk=n==0) }
    val other=new Source(s.archive,"a").ingest().jobId; val kept=plant(s,other,bulk=false)
    val before=s.now; assertEquals(s.retryFailed("a"),3L); val after=s.now
    bulkTogether(s,failed,before,after)
    assertEquals(order(s,other),kept)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("T3 r5: one owner rebuild queues its jobs at its transaction's now() as bulk work") { store { s =>
    // Both heads have a job of the rebuild's profile, one of them ended: the rebuild queues these jobs again.
    val x=new Source(s.archive,"a").ingest().jobId; s.plant(x)(exhausted); plant(s,x,bulk=false)
    val y=new Source(s.archive,"a").ingest().jobId; plant(s,y,bulk=true)
    val before=s.now; s.rebuild("a"); val after=s.now
    val heads=s.queue.rows.filter(row => row.owner=="a" && row.job.revision==row.head && row.job.profile==s.catalog.preferred.profile).map(_.job)
    assertEquals(heads.map(_.id).toSet,Set(x,y),"the heads' own jobs are queued again")
    assertEquals(heads.map(_.state),List.fill(2)(JobState.Queued))
    bulkTogether(s,heads.map(_.id),before,after)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("T3 r6/B9: preference changes, claim, deferral, hold, failure-to-Queued, lease-ended and invalidated reclaim and parking keep the values") { store { s =>
    val archive=s.archive
    val receipt=new Source(archive,"a").ingest(); val id=receipt.jobId
    val values=plant(s,id,bulk=true)
    def unchanged(step: String): Unit = assertEquals(order(s,id),values,step)
    def claim(): Claim = claimOwner(s,"a").filter(_.jobId==id).getOrElse(fail("job not claimed"))
    s.chooseIndexing("a",false); s.chooseIndexing("a",true); unchanged("preference off/on")
    val first=claim(); unchanged("claim")
    assert(archive.defer(first,150)); assertEquals(state(s,id),(JobState.Queued,None)); unchanged("deferral")
    val sized=claim(); unchanged("claim of a sized job")
    assert(archive.holdTransient(sized,None,Deadline.now+30.seconds).isInstanceOf[TransientOutcome.Held]); unchanged("hold")
    s.plant(id)(Planted.ended(s))
    val returned=claim(); unchanged("claim after the hold")
    archive.fail(returned,"model-http"); assertEquals(state(s,id),(JobState.Queued,Some("model-http"))); unchanged("failure-to-Queued")
    claim(); s.plant(id)(Planted.ended(s))
    val reclaimed=claim(); unchanged("lease-ended reclaim")
    offOn(s,"a")
    archive.fail(reclaimed,"model-http"); assertEquals(state(s,id)._1,JobState.Queued); unchanged("parking")
    claim(); offOn(s,"a")
    claim(); unchanged("invalidated reclaim")
  }}
}
final class ClaimOrderColumnsDummyTest extends ClaimOrderColumnsContract(MemoryAdapter)
/** The in-memory leg under the waiting order: the same cases, the claims of lane 0. */
final class ClaimOrderColumnsWaitingDummyTest extends ClaimOrderColumnsContract(MemoryAdapter) {
  override protected def claimOrder: ClaimOrderSetting = ClaimOrderSetting.Waiting
}
/** The contract on PostgreSQL under today's order, and what only PostgreSQL can arrange or assert of T3, each case with
  * its reason: that a fresh value is exactly its transaction's `now()`, read in that transaction where the case runs the
  * production function in a transaction of its own (Jobs.switched, Jobs.retry, RetryFailedJobs, OwnerReindex); an upload;
  * the epochs of the revisions; RetryJob through Auth; the INSERT branch of a rebuild, which takes a second profile
  * catalog; the admin override; a lock that another transaction holds. These cases plant and read their jobs through the
  * store, as the contract's do; `db` is the store's database, for their own SQL. */
class ClaimOrderColumnsTest extends ClaimOrderColumnsContract(PostgresAdapter) {
  import UploadFixtures.{Content,declaration,header,part,pi,send}
  /** One emptied store for one case with its database and archive, on the configuration of the suite's claim order. The
    * owners' indexing choices a case set are removed afterwards: the next suite of the group's database finds none. */
  private def database(f: (PostgresStore,Database,PostgresArchive) => Unit): Unit =
    ClaimOrderFixtures.postgres(ClaimOrderFixtures.ordered(Fixtures.config(),claimOrder))((s,db,archive) => try f(s,db,archive) finally db.transaction { c => Sql.exec(c,"DELETE FROM ponygirls_indexing_preferences WHERE service='chronicle'"); () })
  /** The contract's cases too leave no indexing choice behind. */
  override protected def store(f: ContractStore => Unit): Unit = database((s,_,_) => f(s))
  private def now(c: Connection): Instant = Sql.one(c,"SELECT now()")(_.getObject(1,classOf[OffsetDateTime]).toInstant).get
  /** A committed upload of `owner`'s source: an append on `base` (its parts are the delta), or a full replacement. */
  private def upload(uploads: UploadStore,owner: String,identity: SourceIdentity,expected: Int,content: Content,base: Option[Content]): IngestReceipt = {
    val opened=uploads.open(owner,declaration(identity,expected,content,base))
    send(uploads,owner,opened.uploadId,part(0,base.fold(content)(b => Content(content.lines.drop(b.lines.size),content.messages.drop(b.messages.size)))))
    uploads.commit(owner,opened.uploadId)
  }
  private def sameEpoch(db: Database,source: UUID): Boolean = db.transaction(c => UploadFixtures.epochOf(c,source,2)==UploadFixtures.epochOf(c,source,1))

  // PostgreSQL-only: Jobs.switched in a transaction of the case's own, whose now() the case reads. (That an upload's commit
  // queues its job as an ingest's switch does is on both stores in UploadStoreContract.)
  test("T3 r1 on PostgreSQL: a source's first job by upload waits from its transaction's now() as fresh work; the switch itself queues its job at exactly its transaction's now()") { database { (s,db,archive) =>
    val uploads=new PostgresUploads(db,s.config,UploadPolicy.production)
    val before=s.now
    val uploaded=upload(uploads,"a",UploadFixtures.source(),0,header(3)++pi("u1","s","user","synthetic upload",1),None)
    val after=s.now
    fresh(s,uploaded.jobId,before,after)
    // The switch itself, run in this transaction: exactly its now().
    val ingested=archive.ingest("a",Fixtures.snapshot()); val source=ingested.sessionId
    val (switchedJob,switchedAt)=db.transaction { c =>
      Sql.exec(c,"UPDATE ch_jobs SET state='Complete' WHERE id=?",ingested.jobId)
      Sql.one(c,"SELECT 1 FROM ch_sources WHERE id=? FOR NO KEY UPDATE",source)(_ => ())
      Sql.exec(c,"UPDATE ch_sources SET revision=2 WHERE id=?",source)
      (Jobs.switched(c,source,2,s.config.profile),now(c))
    }
    assertEquals(order(s,switchedJob),(Some(switchedAt),Some(false)))
  }}

  // PostgreSQL-only: the epochs of the revisions (`ch_revisions.epoch`), which tell an append from a replacement. (An upload's
  // commit over a Queued, a leased and a lease-ended predecessor is on both stores in UploadStoreContract.)
  test("T3 r2/QA-i on PostgreSQL: an upload's append and full replacement over a Queued, held, deferred or lease-ended Running predecessor inherit its waiting_since and bulk; an append keeps the epoch and a replacement starts one, by upload and by direct ingest") { database { (s,db,archive) =>
    val uploads=new PostgresUploads(db,s.config,UploadPolicy.production)
    for((name,predecessor) <- supersedable(s); append <- List(true,false)) {
      val identity=UploadFixtures.source()
      val first=header(3)++pi("u1","s","user",s"synthetic $name $append",1)
      val one=upload(uploads,"a",identity,0,first,None)
      s.plant(one.jobId)(predecessor)
      val inherited=plant(s,one.jobId,bulk=append)
      val next=if(append) first++pi("a1","u1","assistant","synthetic answer",2) else header(3)++pi("u1","s","user","synthetic rewrite",1)
      val two=upload(uploads,"a",identity,1,next,Option.when(append)(first))
      assertEquals(sameEpoch(db,two.sessionId),append,"append keeps the epoch, a replacement starts one")
      assertEquals(order(s,two.jobId),inherited,s"$name append=$append")
      assertEquals(state(s,one.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    }
    // The direct ingests of the contract's case are what it calls them.
    for(append <- List(true,false)) {
      val source=new Source(archive,"a"); source.ingest()
      val two=if(append) source.ingest() else source.replace()
      assertEquals(sameEpoch(db,two.sessionId),append,"a direct ingest that extends the head appends to its epoch, one that does not starts an epoch")
    }
  }}

  // PostgreSQL-only: a lock that another transaction holds on the job's row (FOR SHARE), and the lock waits of pg_stat_activity.
  test("T3 B1: a switch over a validly leased predecessor that another transaction holds FOR SHARE (staging) completes without waiting for it") { database { (s,db,archive) =>
    val source=new Source(archive,"a"); val first=source.ingest()
    assertEquals(claimOwner(s,"a").map(_.jobId),Some(first.jobId))
    val pool=Executors.newSingleThreadExecutor()
    try {
      val (blocked,successor)=db.transaction { held =>
        Sql.one(held,"SELECT id FROM ch_jobs WHERE id=? FOR SHARE",first.jobId)(_ => ())
        val switching=pool.submit(new Callable[IngestReceipt] { def call(): IngestReceipt = source.ingest() })
        // Until the switch ends, any lock wait in this database is the switch's: the share lock is the only one held.
        def waiting: Boolean = db.transaction(c => Sql.one(c,"SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock')")(_.getBoolean(1)).get)
        val guard=Deadline.now+2.minutes
        var blocked=false
        while(!switching.isDone && !blocked && guard.hasTimeLeft()) blocked=waiting
        assert(switching.isDone || blocked,"the switch neither ended nor waited")
        (blocked,Option.when(switching.isDone)(switching.get()))
      }
      assert(!blocked,"the switch waited for a lock held by a FOR SHARE reader of its leased predecessor")
      assertEquals(state(s,first.jobId),(JobState.Running,None))
      assertEquals(successor.map(r => order(s,r.jobId)._2),Some(Some(false)))
    } finally { pool.shutdownNow(); assert(pool.awaitTermination(30,TimeUnit.SECONDS)) }
  }}

  // PostgreSQL-only: Jobs.retry in a transaction of the case's own, whose now() the case reads; RetryJob through Auth (on Database), as a browser session and as a bearer token.
  test("T3 r4 on PostgreSQL: RetryJob from every state queues the job at exactly its transaction's now() as fresh work, browser and bearer") { database { (s,db,archive) =>
    for((name,prior) <- retriable(s)) {
      val receipt=new Source(archive,"a").ingest()
      s.plant(receipt.jobId)(prior); plant(s,receipt.jobId,bulk=true)
      val retriedAt=db.transaction { c => Jobs.retry(c,"a",receipt.jobId); now(c) }
      assertEquals(order(s,receipt.jobId),(Some(retriedAt),Some(false)),name)
      assertEquals(state(s,receipt.jobId)._1,JobState.Queued)
    }
    val auth=new Auth(db,s.config)
    val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic")); val browser=auth.browser(cookie)
    val secret=Wire.secret()
    db.transaction(c => Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info,operate_jobs) VALUES(?,'a',?,?::jsonb,true)",UUID.randomUUID(),Wire.hash(secret),
      Wire.encode(TokenInfo.codecJson,TokenInfo(UUID.randomUUID(),"operator",List(Scope.Read),Instant.now().toString,false)).noSpaces))
    val bearer=auth.bearer(secret)
    for(identity <- List(browser,bearer)) {
      val receipt=new Source(archive,"a").ingest()
      s.plant(receipt.jobId)(exhausted); plant(s,receipt.jobId,bulk=true)
      val before=s.now
      assertEquals(auth.mutate(identity,ClientEnvelope(UUID.randomUUID(),Operation.RetryJob(receipt.jobId))).asInstanceOf[Result.Mutation].receipt.entityId,Some(receipt.jobId))
      fresh(s,receipt.jobId,before,s.now)
    }
  }}

  // PostgreSQL-only: the apply in a transaction of the case's own, whose now() the case reads.
  test("T3 r5 on PostgreSQL: one bulk retry-failed apply queues all its jobs at exactly its transaction's now() as bulk work; others keep theirs") { database { (s,db,archive) =>
    val failed=List.fill(3)(new Source(archive,"a").ingest().jobId)
    failed.zipWithIndex.foreach { (id,n) => s.plant(id)(exhausted); plant(s,id,bulk=n==0) }
    val other=new Source(archive,"a").ingest().jobId; val kept=plant(s,other,bulk=false)
    val plan=db.transaction { c => c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); RetryFailedJobs.preview(c,"a") }
    val appliedAt=db.transaction { c => assertEquals(RetryFailedJobs(c,"a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true).retried,3L); now(c) }
    assertEquals(failed.map(order(s,_)),List.fill(3)((Some(appliedAt),Some(true))))
    assertEquals(order(s,other),kept)
  }}

  // PostgreSQL-only: a head without a job of the rebuild's profile (the INSERT branch) takes a second profile catalog, on a second Database; the applies in transactions of the case's own, whose now() the case reads.
  test("T3 r5 on PostgreSQL: one owner rebuild queues its INSERT and ON CONFLICT jobs at exactly its transaction's now() as bulk work") { database { (s,db,archive) =>
    val config=s.config; val catalog=s.catalog
    def rebuild(on: Database,profiles: IndexProfileCatalog): Instant = {
      val plan=on.transaction { c => c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); OwnerReindex.preview(c,"a",profiles,true) }
      on.transaction { c => OwnerReindex(c,"a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true,profiles,true); now(c) }
    }
    val x=new Source(archive,"a"); val xFirst=x.ingest()
    val rotated=config.copy(annotation=config.annotation.copy(revision="synthetic-claim-order-next"))
    val next=IndexProfileCatalog.current(rotated)
    Using.resource(new Database(rotated,next)) { other =>
      other.initialize()
      val insertedAt=rebuild(other,next)
      val xNext=db.transaction(c => Sql.one(c,"SELECT id FROM ch_jobs WHERE session_id=? AND revision=1 AND profile=?",xFirst.sessionId,next.preferred.profile)(_.getObject(1,classOf[UUID]))).get
      assertEquals(order(s,xNext),(Some(insertedAt),Some(true)))
      val y=new Source(new PostgresArchive(other,rotated),"a"); val yFirst=y.ingest()
      assertEquals(order(s,yFirst.jobId)._2,Some(false))
    }
    // Back to the first profile: x's head already has that profile's (superseded) job, the ON CONFLICT branch; the other
    // source's head has none, the INSERT branch. One value for both.
    val rebuiltAt=rebuild(db,catalog)
    val heads=db.transaction(c => Sql.rows(c,"SELECT j.id,j.state FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id AND j.revision=s.revision WHERE s.owner='a' AND j.profile=? ORDER BY j.id",catalog.preferred.profile)(r => (r.getObject(1,classOf[UUID]),r.getString(2))))
    assertEquals(heads.map(_._2),List("Queued","Queued"))
    assert(heads.exists(_._1==xFirst.jobId),"x's original job is re-queued by the ON CONFLICT branch")
    assertEquals(heads.map(h => order(s,h._1)),List.fill(2)((Some(rebuiltAt),Some(true))))
  }}

  // PostgreSQL-only: the admin override (IndexingPreferences.setOverride), PostgreSQL's second switch of an owner's indexing; the stores' hook is the account's own choice.
  test("T3 r6/B9 on PostgreSQL: an admin override, set and lifted after the owner's own changes, and the claim after it keep the values") { database { (s,db,archive) =>
    val id=new Source(archive,"a").ingest().jobId
    val values=plant(s,id,bulk=true)
    def unchanged(step: String): Unit = assertEquals(order(s,id),values,step)
    def overridden(choice: IndexingChoice): Unit = db.transaction { c => IndexingPreferenceSql.store(c,IndexingService.Chronicle,s.config.indexingPolicy).setOverride("a",choice); () }
    s.chooseIndexing("a",false); s.chooseIndexing("a",true); unchanged("preference off/on")
    val before=epoch(s,"a")
    overridden(IndexingChoice.Disable); overridden(IndexingChoice.Inherit); unchanged("admin override")
    assertEquals(epoch(s,"a"),before+2,"the override turned the owner's indexing off, and lifted, on again")
    assertEquals(claimOwner(s,"a").map(_.jobId),Some(id)); unchanged("claim")
  }}
}
/** T3 rerun under the waiting order (claim-order DESIGN §12 NEW-4): the same cases with `indexing.claimOrder` "waiting", the
  * claims of lane 0: identical column values. */
final class ClaimOrderColumnsWaitingTest extends ClaimOrderColumnsTest with ClaimOrderRequiresPostgres {
  override protected def claimOrder: ClaimOrderSetting = ClaimOrderSetting.Waiting
}
/** The ClickHouse leg under today's order, and under the waiting order (the claims of lane 0). */
final class ClaimOrderColumnsClickHouseTest extends ClaimOrderColumnsContract(chronicle.storage.clickhouse.ClickHouseAdapter)
final class ClaimOrderColumnsWaitingClickHouseTest extends ClaimOrderColumnsContract(chronicle.storage.clickhouse.ClickHouseAdapter) {
  override protected def claimOrder: ClaimOrderSetting = ClaimOrderSetting.Waiting
}
