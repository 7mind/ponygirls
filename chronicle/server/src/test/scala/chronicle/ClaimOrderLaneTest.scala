package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.JobState
import java.time.Instant
import java.util.UUID

/** The waiting claim order's lanes (claim-order DESIGN §2): one claim of each lane kind, a lane borrowing the other class,
  * a lane's iteration of the worker, and each owner's epochs with its claims. Orders come from the stored
  * `waiting_since`/`bulk` the fixture writes.
  *
  * On both stores (slice F7): a case gives its jobs their age, class and size through the store's hooks (QueueHooks) and
  * claims lane by lane through the archive's port (JobClaims.claimInLane), the waiting order's claim whatever order is
  * configured (here the default one, but in the worker's case). A candidate that is not free, or that changes under the
  * claim (B1), needs another transaction beside the claim or a point inside it: those cases are the PostgreSQL leg's
  * (ClaimOrderLaneTest). */
abstract class ClaimOrderLaneContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  protected val lane0=ClaimLane.of(0,1,1); protected val bulkLane=ClaimLane.of(1,1,1); protected val freshLane=ClaimLane.of(2,1,1)
  private def store(f: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(f)
  private def store(c: Config)(f: ContractStore => Unit): Unit = adapter.store(c)(f)
  /** A queued job of a new source of `owner`, waiting since minute `minute` of a fixed hour, of class `bulk`, sized when
    * `total` is given (a deferral's record). */
  protected def job(s: ContractStore,owner: String,minute: Int,bulk: Boolean,total: Option[Int] = None): UUID = {
    val id=s.archive.ingest(owner,Fixtures.snapshot()).jobId
    s.plant(id)(row => row.copy(waitingSince=Some(Instant.parse(f"2026-11-25T10:$minute%02d:00Z")),bulk=Some(bulk),total=total.orElse(row.total)))
    id
  }
  protected def claim(s: ContractStore,lane: ClaimLane): ClaimOutcome = s.archive.claimInLane(Set(s.config.profile),ClaimScope.AllOwners,300,lane)
  protected def claimed(outcome: ClaimOutcome): Claim = outcome match {
    case ClaimOutcome.Claimed(value) => value
    case other => fail(s"no claim: $other")
  }
  on(StorePart.Content,StorePart.Jobs)("claim order: lane 0 takes the oldest sized job first, a bulk lane the oldest bulk job, a fresh lane the oldest unsized fresh job; a lane whose class is empty borrows the other one, and nothing is left for an empty queue") { store { s =>
    val freshOld=job(s,"b",1,false); val bulkOld=job(s,"c",2,true); val sized=job(s,"a",3,false,Some(150))
    val freshYoung=job(s,"a",4,false); val bulkYoung=job(s,"b",5,true)
    val large=claimed(claim(s,lane0))
    assertEquals((large.jobId,large.facts.map(f => (f.lane,f.step,f.preState))),(sized,Some((0,ClaimStep.Preferred,"Queued"))))
    assertEquals(claimed(claim(s,bulkLane)).jobId,bulkOld)
    val fresh=claimed(claim(s,freshLane))
    assertEquals((fresh.jobId,fresh.facts.map(_.step),fresh.facts.flatMap(_.waitingSince).map(_.toString)),(freshOld,Some(ClaimStep.Preferred),Some("2026-11-25T10:01:00Z")))
    assertEquals(claimed(claim(s,bulkLane)).jobId,bulkYoung)
    val borrowed=claimed(claim(s,bulkLane))
    assertEquals((borrowed.jobId,borrowed.facts.map(_.step)),(freshYoung,Some(ClaimStep.Borrowed)))
    assertEquals(claim(s,freshLane),ClaimOutcome.Idle)
    assertEquals(claim(s,lane0),ClaimOutcome.Idle)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("claim order worker: with claimOrder waiting a lane's iteration claims through ClaimOrder, logs `job claimed` with its lane and step and processes the job; lane 0 holds the large-job permit while it runs, a class lane does not take it") {
    val config=Fixtures.config().copy(indexing=IndexingCapacity.defaults.copy(annotationSessions=3,claimOrder=ClaimOrderSetting.Waiting))
    store(config) { s =>
      val bulk=job(s,"a",1,true); val fresh=job(s,"b",2,false)
      val admission=ModelAdmission.make(config.indexing).unsafeRunSync(); val log=new WorkerLog
      val permitFree=scala.collection.mutable.ListBuffer.empty[(UUID,Boolean)]
      val observed=new ForwardingArchive(s.archive) {
        override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = {
          permitFree+=claim.jobId -> admission.largeJob.use(IO.pure).unsafeRunSync()
          super.publishProblems(claim,rows)
        }
      }
      val embedder=new Embedder {
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker queried embedding"))
      }
      val worker=WorkerFixture(observed,new ProblemPassageFixtures.Dummy,embedder,config,IndexProfileCatalog.current(config),admission,log.logger,ModelFixtures.failureBackoff,ModelFixtures.snapshots)
      assert(worker.onceInLane(lane0).unsafeRunSync())
      assert(worker.onceInLane(ClaimLane.of(2,1,1)).unsafeRunSync())
      assert(!worker.onceInLane(bulkLane).unsafeRunSync())
      assertEquals(permitFree.toList,List(bulk -> false,fresh -> true))
      assertEquals(log.lines.filter(_.startsWith("job claimed")).map(_.split(' ').filter(f => f.startsWith("jobId=") || f.startsWith("lane=") || f.startsWith("step=")).mkString(" ")),
        List(s"jobId=$bulk lane=0 step=Borrowed",s"jobId=$fresh lane=2 step=Preferred"))
      assertEquals(List(bulk,fresh).map(s.job(_).state),List(JobState.Complete,JobState.Complete))
    }
  }
  on(StorePart.Content,StorePart.Jobs)("claim order: lane 0 without a sized job takes the oldest job of either class; a fresh lane passes a sized job however old") { store { s =>
    val sized=job(s,"a",1,false,Some(150)); val bulk=job(s,"b",2,true); val fresh=job(s,"c",3,false)
    assertEquals(claimed(claim(s,freshLane)).jobId,fresh)
    assertEquals(claimed(claim(s,lane0)).jobId,sized)
    val any=claimed(claim(s,lane0))
    assertEquals((any.jobId,any.facts.map(_.step)),(bulk,Some(ClaimStep.Borrowed)))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("claim order: each owner's pair keeps its own target epoch and indexing epoch: a Running job leased under its owner's current indexing epoch is not taken, the claim carries the claimed owner's epochs") { store { s =>
    // Owner b's indexing epoch is 2 (its indexing choice, on), owner c's target epoch 5; owner a has 0 and 0.
    s.indexing("b",true,2); s.targetEpoch("c",5)
    val leased=job(s,"b",1,false); val fresh=job(s,"c",2,false); val later=job(s,"a",3,false)
    s.plant(leased)(row => row.copy(state=JobState.Running,attempts=1,indexingEpoch=2,until=Some(s.now.plusSeconds(3600))))
    val taken=claimed(claim(s,freshLane))
    assertEquals((taken.jobId,taken.owner,taken.targetEpoch,taken.indexingEpoch),(fresh,"c",5L,0L))
    val next=claimed(claim(s,freshLane))
    assertEquals((next.jobId,next.owner,next.targetEpoch,next.indexingEpoch),(later,"a",0L,0L))
    assertEquals(claim(s,freshLane),ClaimOutcome.Idle,"b's job leased under b's current epoch stays with its claim")
  }}
  // ---- Several large lanes (`indexing.largeLanes`): lanes 0 and 1 large, lane 2 bulk, lane 3 fresh ----
  private val secondLargeLane=ClaimLane.of(1,2,1); private val bulkOfTwoLarge=ClaimLane.of(2,2,1); private val freshOfTwoLarge=ClaimLane.of(3,2,1)
  on(StorePart.Content,StorePart.Jobs)("claim order with two large lanes and one bulk lane: the fresh lane takes the oldest fresh job before an older bulk one and passes an older sized one; the bulk lane takes the oldest bulk job before an older fresh one; the second large lane takes the sized job by its first step, then the oldest job of either class") { store { s =>
    val sized=job(s,"b",0,false,Some(150)); val bulkOld=job(s,"a",1,true); val freshOld=job(s,"b",2,false); val freshYoung=job(s,"c",3,false); val bulkYoung=job(s,"a",4,true)
    val fresh=claimed(claim(s,freshOfTwoLarge))
    assertEquals((fresh.jobId,fresh.facts.map(f => (f.lane,f.step))),(freshOld,Some((3,ClaimStep.Preferred))),"the fresh lane passes the older sized job and the older bulk job")
    assertEquals(claimed(claim(s,bulkOfTwoLarge)).jobId,bulkOld)
    val bulk=claimed(claim(s,bulkOfTwoLarge))
    assertEquals((bulk.jobId,bulk.facts.map(f => (f.lane,f.step))),(bulkYoung,Some((2,ClaimStep.Preferred))),"the bulk lane passes the older fresh job")
    val large=claimed(claim(s,secondLargeLane))
    assertEquals((large.jobId,large.facts.map(f => (f.lane,f.step))),(sized,Some((1,ClaimStep.Preferred))))
    val any=claimed(claim(s,secondLargeLane))
    assertEquals((any.jobId,any.facts.map(f => (f.lane,f.step))),(freshYoung,Some((1,ClaimStep.Borrowed))))
    assertEquals(claim(s,lane0),ClaimOutcome.Idle)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("claim order worker with two large lanes: the bulk lane's iteration counts a bulk job of 101 windows and defers it, sized, its attempt refunded, its age and class kept; the second large lane then takes it by its first step") {
    val config=Fixtures.config().copy(indexing=IndexingCapacity.defaults.copy(annotationSessions=4,claimOrder=ClaimOrderSetting.Waiting,largeLanes=2))
    store(config) { s =>
      val windows=LargeJobs.windows+1; val since=Instant.parse("2026-11-25T10:01:00Z")
      val id=s.archive.ingest("a",ClaimOrderFixtures.windows(windows,"deferred")).jobId
      s.plant(id)(row => row.copy(waitingSince=Some(since),bulk=Some(true)))
      val log=new WorkerLog
      val worker=ClaimOrderFixtures.worker(s.archive,config,ModelAdmission.make(config.indexing).unsafeRunSync(),log)
      assert(worker.onceInLane(bulkOfTwoLarge).unsafeRunSync())
      assertEquals(log.lines.filter(_.startsWith("large job deferred")).map(_.split(' ').take(6).mkString(" ")),List(s"large job deferred jobId=$id totalWindows=$windows indexedWindows=$windows"))
      val deferred=s.queueRow(id)
      assertEquals((deferred.state,deferred.attempts,deferred.waitingSince,deferred.bulk,deferred.total),(JobState.Queued,0,Some(since),Some(true),Some(windows)))
      val next=claimed(claim(s,secondLargeLane))
      assertEquals((next.jobId,next.facts.map(f => (f.lane,f.step))),(id,Some((1,ClaimStep.Preferred))))
    }
  }
}
final class ClaimOrderLaneDummyTest extends ClaimOrderLaneContract(MemoryAdapter)
/** The PostgreSQL leg, and what only PostgreSQL has: a held job lock passed within the step, and a candidate whose claim
  * changes no row or that another lane changed between the candidate statement and the job lock (B1). Without the owned
  * database of scripts/test-postgres.sh every case fails, as before the contract. */
class ClaimOrderLaneTest extends ClaimOrderLaneContract(PostgresAdapter) with ClaimOrderRequiresPostgres {
  /** The store of a PostgreSQL-only case with its database and its archive, on the contract's configuration. */
  private def database(f: (PostgresStore,Database,PostgresArchive) => Unit): Unit = ClaimOrderFixtures.postgres(Fixtures.config())(f)

  // PostgreSQL-only: a job's row lock that another transaction holds while the claim runs; nothing holds a job beside a claim of the in-memory archive.
  test("claim order: a candidate whose job lock another transaction holds is passed for the next candidate of the same step, not the other class") { database { (s,_,_) =>
    val oldest=job(s,"a",1,true); val next=job(s,"b",2,true); job(s,"c",0,false)
    val holder=new Database(s.config,IndexProfileCatalog.current(s.config))
    try holder.transaction { h =>
      Sql.one(h,"SELECT id FROM ch_jobs WHERE id=? FOR UPDATE",oldest)(_ => ()).get
      val taken=claimed(claim(s,bulkLane))
      assertEquals((taken.jobId,taken.facts.map(_.step)),(next,Some(ClaimStep.Preferred)))
    } finally holder.close()
    assertEquals(claimed(claim(s,bulkLane)).jobId,oldest)
  }}
  // PostgreSQL-only: a claim UPDATE that changes no row (a trigger suppresses it, counted by a sequence) inside the probe's savepoint.
  test("claim order (B1): a candidate that passes its locked recheck but whose fenced claim UPDATE changes no row is not claimed: the same step starts again and takes it, not the other class") { database { (s,db,_) =>
    val wanted=job(s,"a",1,false); job(s,"b",2,true); job(s,"c",3,true)
    // Fixture-only: the first claim UPDATE of `wanted` is suppressed (a sequence is not rolled back with the probe's savepoint).
    db.transaction { x =>
      Sql.exec(x,"CREATE SEQUENCE claim_order_suppressed")
      Sql.exec(x,s"""CREATE FUNCTION claim_order_suppress() RETURNS trigger LANGUAGE plpgsql AS $$$$
        BEGIN IF NEW.id='$wanted' AND OLD.state='Queued' AND NEW.state='Running' AND nextval('claim_order_suppressed')=1 THEN RETURN NULL; END IF; RETURN NEW; END $$$$""")
      Sql.exec(x,"CREATE TRIGGER claim_order_suppress BEFORE UPDATE ON ch_jobs FOR EACH ROW EXECUTE FUNCTION claim_order_suppress()")
    }
    try {
      val taken=claimed(claim(s,freshLane))
      assertEquals((taken.jobId,taken.facts.map(_.step)),(wanted,Some(ClaimStep.Preferred)))
      assertEquals(db.transaction(x => Sql.one(x,"SELECT last_value FROM claim_order_suppressed")(_.getLong(1)).get),2L,"the first claim UPDATE was suppressed, the second took the job")
    } finally db.transaction { x =>
      Sql.exec(x,"DROP TRIGGER claim_order_suppress ON ch_jobs"); Sql.exec(x,"DROP FUNCTION claim_order_suppress()"); Sql.exec(x,"DROP SEQUENCE claim_order_suppressed")
    }
  }}
  // PostgreSQL-only: a point inside the claim's transaction, between its candidate statement and its job lock (ClaimOrder.Race), where another pool commits.
  test("claim order (B1): a candidate claimed and returned to a hold by another lane between the candidate statement and its job lock, its key unchanged, is not claimed: the same step starts again and takes the next candidate") { database { (s,_,a) =>
    val raced=job(s,"a",1,false); val next=job(s,"b",2,false)
    val other=new Database(s.config,IndexProfileCatalog.current(s.config))
    try {
      var interfered=false
      val race=new ClaimOrder.Race {
        def afterCandidate(job: UUID): Unit = if(job==raced && !interfered) {
          interfered=true
          // Another lane's claim, then its transient failure's hold: committed while this claim's candidate statement is done.
          other.transaction(o => Sql.exec(o,"UPDATE ch_jobs SET state='Running',attempts=attempts+1,fence=fence+1,lease_until=clock_timestamp()+interval '5 minutes' WHERE id=?",raced))
          other.transaction(o => Sql.exec(o,"UPDATE ch_jobs SET state='Queued',attempts=attempts-1,lease_until=clock_timestamp()+interval '1 hour' WHERE id=?",raced))
        }
      }
      val taken=claimed(ClaimOrder.claim(a,Set(s.config.profile),ClaimScope.AllOwners,300,freshLane,race))
      assert(interfered)
      assertEquals(taken.jobId,next)
      assertEquals(s.queueRow(raced).state,JobState.Queued)
    } finally other.close()
  }}
}
/** The owned PostgreSQL of scripts/test-postgres.sh (CHRONICLE_TEST_JDBC), required: these suites never skip. */
private[chronicle] object ClaimOrderPostgres extends munit.Assertions {
  def config(): Config = {
    assert(sys.env.contains("CHRONICLE_TEST_JDBC"),"PostgreSQL required: run through chronicle/scripts/test-postgres.sh (CHRONICLE_TEST_JDBC)")
    Fixtures.config()
  }
  /** `c` (from `config()`) on an initialized database with no sources, jobs or indexing preferences. */
  def withDatabase(c: Config)(f: (Config,Database,PostgresArchive) => Unit): Unit = {
    assert(sys.env.contains("CHRONICLE_TEST_JDBC"),"PostgreSQL required: run through chronicle/scripts/test-postgres.sh (CHRONICLE_TEST_JDBC)")
    val db=new Database(c,IndexProfileCatalog.current(c)); db.initialize()
    def reset(): Unit = db.transaction { x =>
      Sql.exec(x,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members,ponygirls_account_tokens,ponygirls_account_sessions,ch_mutations CASCADE")
      Sql.exec(x,"UPDATE ch_owner_targets SET profile=?,epoch=0",c.profile)
      PostgresAdapter.unregistered(x,c)
      Sql.exec(x,"DELETE FROM ponygirls_indexing_preferences WHERE service='chronicle'")
    }
    reset()
    // The next suite of the group's database finds no preference or target epoch of these cases.
    try f(c,db,new PostgresArchive(db,c)) finally try reset() finally db.close()
  }
}
final class ClaimOrderLaneClickHouseTest extends ClaimOrderLaneContract(chronicle.storage.clickhouse.ClickHouseAdapter)
