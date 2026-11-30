package chronicle

import chronicle.api.IngestReceipt
import java.util.UUID
import java.util.concurrent.{CountDownLatch,ExecutorService,Future}
import scala.util.Using

/** Today's claim order (`indexing.claimOrder` "source-id", PostgresArchive.claim) when a claim loses the candidate it found
  * for an owner (owner decisions Q257 and Q258; the diagnosis of AnnotationContinuationPoolTest P4,
  * docs/drafts/20261130-1630-annotation-pool-p4-intermittent.md): it asks for the owner's next source, at most
  * ClaimOrder.maxProbes sources of one owner in a claim. Every interleaving is forced at a lock point, never by timing: a
  * claim stopped inside a statement by [[withGate]], and job rows locked by another connection. PostgreSQL only: its row
  * locks, SKIP LOCKED and statement snapshots are the subject. */
final class ClaimHeadConcurrencyTest extends munit.FunSuite {
  import ClaimOrderFixtures.{async,awaited,endsWithoutLockWait,other,reachesLockWait,row,withPool}
  /** A claim of today's order for every owner: the owner and the job it took. */
  private def claim(a: PostgresArchive): Option[(String,UUID)] = a.claim(a.knownProfiles,ClaimScope.AllOwners,300,LargeJobs.Admitted).map(taken => (taken.owner,taken.jobId))
  /** `count` new sources of `owner` with their queued jobs, in the order today's claim takes them: by source id, as
    * PostgreSQL orders uuids (by their bytes, the order of their canonical text). */
  private def queued(a: PostgresArchive,owner: String,count: Int): List[IngestReceipt] =
    List.fill(count)(a.ingest(owner,Fixtures.snapshot())).sortBy(_.sessionId.toString)
  private def states(db: Database,jobs: List[UUID]): List[(String,Int,Long)] = jobs.map { id => val job=row(db,id); (job.state,job.attempts,job.fence) }
  private val untouched=("Queued",0,0L); private val claimedOnce=("Running",1,1L)
  /** Runs `body` while another connection's transaction holds the row locks of `jobs`: nothing written, nothing committed. */
  private def holding[A](c: Config,jobs: List[UUID])(body: => A): A = Using.resource(other(c)) { holder =>
    holder.transaction { h => jobs.foreach(id => Sql.one(h,"SELECT id FROM ch_jobs WHERE id=? FOR UPDATE",id)(_ => ()).get); body }
  }

  /** The end of claimHead's candidate statement, and the start of its fenced UPDATE (as PostgresFaults names the claim's). */
  private val candidateStatement="ORDER BY s.id FOR UPDATE OF s SKIP LOCKED LIMIT 1"
  private val fencedUpdate="UPDATE ch_jobs SET state='Running'"
  /** A gate inside the statements whose text contains `statement`: the claims of `archive` run on connections whose
    * search_path puts claim_head_gate before pg_catalog, so such a statement's clock_timestamp() is the gate's, which waits
    * while the test holds the gate's advisory lock. The candidate statement reads the clock in the claimability of a job with
    * a lease, after its snapshot and before any row lock of it; the fenced UPDATE reads it for the new lease, once the job's
    * row is locked and only when it changes a row. Test-only database objects; production code and SQL are unchanged. Built
    * and torn down by [[withGate]], as ClaimOrderConcurrencyTest's gate of the waiting order's candidate statement. */
  private final class StatementGate(gated: Database,holder: Database,c: Config) {
    val archive: PostgresArchive = new PostgresArchive(gated,c)
    private val held=new CountDownLatch(1); private val release=new CountDownLatch(1)
    /** Closes the gate, then runs `work` on another thread. */
    def closed[A](pool: ExecutorService)(work: => A): Future[A] = {
      async(pool)(holder.transaction { h => Sql.exec(h,s"SELECT pg_advisory_xact_lock(${StatementGate.key})"); held.countDown(); awaited(release,"gate never opened") })
      awaited(held,"gate never closed")
      async(pool)(work)
    }
    def open(): Unit = release.countDown()
  }
  private object StatementGate { val key=718294L }
  /** Runs `body` with a gate in `statement`: the gated pool and the holder's pool are each closed whatever happens; the gate
    * is opened before they close; the schema is dropped after both. */
  private def withGate[A](c: Config,db: Database,statement: String)(body: StatementGate => A): A = {
    db.transaction { x =>
      Sql.exec(x,"DROP SCHEMA IF EXISTS claim_head_gate CASCADE")
      Sql.exec(x,"CREATE SCHEMA claim_head_gate")
      Sql.exec(x,s"""CREATE FUNCTION claim_head_gate.clock_timestamp() RETURNS timestamptz LANGUAGE plpgsql VOLATILE AS $$$$
        BEGIN
          IF strpos(current_query(),'${statement.replace("'","''")}')>0 THEN PERFORM pg_advisory_xact_lock_shared(${StatementGate.key}); END IF;
          RETURN pg_catalog.clock_timestamp();
        END $$$$""")
    }
    try Using.resource(Database.withFactory(c,IndexProfileCatalog.current(c),new ponygirls.runtime.JdbcConnectionFactory {
      def open(url: String,properties: java.util.Properties): java.sql.Connection = {
        val options=new java.util.Properties(); options.putAll(properties); options.setProperty("options","-c search_path=claim_head_gate,pg_catalog,public")
        java.sql.DriverManager.getConnection(url,options)
      }
    })) { gated =>
      Using.resource(other(c)) { holder =>
        val gate=new StatementGate(gated,holder,c)
        try body(gate) finally gate.open()
      }
    } finally db.transaction(x => Sql.exec(x,"DROP SCHEMA IF EXISTS claim_head_gate CASCADE"))
  }

  test("a candidate that another claim takes and commits between the candidate statement's snapshot and its row lock is passed: the claim takes the job of the owner's next source instead of returning nothing while the owner has a free claimable job") { CurrentIndexDatabase.withDatabase { (c,db,a) =>
    val jobs=queued(a,"a",3).map(_.jobId); val (leased,taken,free)=(jobs(0),jobs(1),jobs(2))
    // Running with a lease: its claimability reads the clock, where the gated candidate statement stops before the other two.
    assertEquals(claim(a),Some(("a",leased)))
    withGate(c,db,candidateStatement) { gate => withPool(2) { pool => try {
      val claiming=gate.closed(pool)(claim(gate.archive))
      assert(reachesLockWait(db,claiming),"the candidate statement waits at its gate, after its snapshot")
      assertEquals(claim(a),Some(("a",taken)),"another claim, whole and committed while the first one waits")
      gate.open()
      assertEquals(claiming.get,Some(("a",free)),"the candidate statement returned the source whose job the other claim took; the claim asks for the owner's next source")
    } finally gate.open() }}
    assertEquals(states(db,jobs),List.fill(3)(claimedOnce),"every job claimed once")
    assertEquals(claim(a),None)
  }}

  test("a candidate whose job row another transaction holds, not committed, is passed without waiting: the claim takes the job of the owner's next source, not a later owner's") { CurrentIndexDatabase.withDatabase { (c,db,a) =>
    val jobs=queued(a,"a",2).map(_.jobId); val (held,free)=(jobs(0),jobs(1)); val later=queued(a,"b",1).head.jobId
    withPool(1) { pool => holding(c,List(held)) {
      val claiming=async(pool)(claim(a))
      assert(endsWithoutLockWait(db,claiming),"the claim waited for the held job row")
      assertEquals(claiming.get,Some(("a",free)))
    }}
    assertEquals(states(db,List(held,free,later)),List(untouched,claimedOnce,untouched))
  }}

  test("the bound: a claim that passed ClaimOrder.maxProbes-1 sources of an owner takes the job of the owner's next one; a claim that passed ClaimOrder.maxProbes goes on to the next owner and leaves the owner's further free job") { CurrentIndexDatabase.withDatabase { (c,db,a) =>
    val probes=ClaimOrder.maxProbes
    val jobs=queued(a,"a",probes+2).map(_.jobId); val later=queued(a,"b",1).head.jobId
    holding(c,jobs.take(probes-1)) {
      assertEquals(claim(a),Some(("a",jobs(probes-1))),s"${probes-1} sources passed: the job of the next one")
      // The owner's candidates now: the held ones, one more held, and a free one after them.
      holding(c,List(jobs(probes))) {
        assertEquals(claim(a),Some(("b",later)),s"$probes sources passed: the next owner")
      }
    }
    assertEquals(states(db,jobs),List.fill(probes-1)(untouched)++List(claimedOnce,untouched,untouched))
    assertEquals(states(db,List(later)),List(claimedOnce))
  }}

  test("source locks while a claim asks on: the first passed source of an owner stays locked until the claim's transaction ends, as it did before a claim asked on; each later passed source is free at once, its probe's savepoint rolled back") { CurrentIndexDatabase.withDatabase { (c,db,a) =>
    val sources=queued(a,"a",3); val (first,second,third)=(sources(0),sources(1),sources(2))
    // An owner's first probe has no savepoint (with one, every claim would issue two more statements per eligible owner), so
    // nothing frees its source before the transaction ends; the second probe's savepoint is rolled back when its job is passed.
    withGate(c,db,fencedUpdate) { gate => withPool(2) { pool => holding(c,List(first.jobId,second.jobId)) { try {
      val claiming=gate.closed(pool)(claim(gate.archive))
      assert(reachesLockWait(db,claiming),"the claim reaches the fenced UPDATE of its third candidate and waits at the gate, its transaction open")
      val lockable=db.transaction(x => Sql.rows(x,"SELECT id FROM ch_sources WHERE owner='a' ORDER BY id FOR UPDATE SKIP LOCKED")(_.getObject(1,classOf[UUID])))
      assertEquals(lockable,List(second.sessionId),"of the owner's sources another connection can lock the second passed one only: the first passed one and the claimed one are the claim's")
      gate.open()
      assertEquals(claiming.get,Some(("a",third.jobId)))
    } finally gate.open() }}}
    assertEquals(states(db,sources.map(_.jobId)),List(untouched,untouched,claimedOnce))
  }}
}
