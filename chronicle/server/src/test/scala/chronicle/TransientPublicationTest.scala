package chronicle

import chronicle.api.*
import cats.effect.{Deferred,IO,Outcome}
import cats.effect.unsafe.implicits.global
import ponygirls.runtime.JdbcFailure
import java.util.UUID
import java.util.concurrent.{ConcurrentLinkedQueue,CountDownLatch}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Publication after a database restart (restart-robustness spec §4, SMALL): the publication timeout, the transient hold
  * and its count, the record's tries until the lease end, the control connection, an earlier attempt's leftover staging
  * transaction, and down-029. PostgreSQL only: the cases state how PostgreSQL makes each failure (a statement or lock
  * timeout, a login that does not come, a reply cut at a try's deadline) and what the hold stores in ch_jobs; the in-memory
  * archive records no hold before slice F3b. */
final class TransientPublicationTest extends munit.FunSuite {
  private final class Annotator extends ScriptedAnnotator {
    val calls=new AtomicInteger(0)
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
      IO(calls.incrementAndGet()).as(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),window.terminal,previous.nonEmpty,"synthetic goal",Nil))))
  }
  private val embedder=new Embedder {
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
  }
  private val backoff=Worker.FailureBackoff(50.millis)
  private def lane(archive: SessionArchive,config: Config,logger: logstage.IzLogger,leases: Worker.Leases,annotator: ProblemPassageAnnotator=new Annotator,pause: Worker.FailureBackoff=backoff): Worker =
    new Worker(archive,annotator,embedder,config,IndexProfileCatalog.current(config),ModelAdmission.make(config.indexing).unsafeRunSync(),logger,pause,ModelFixtures.snapshots,leases)
  /** Request statements bounded at one second, publication statements at `publication`. */
  private def bounded(config: Config,publication: FiniteDuration): Config =
    config.copy(databaseLimits=config.databaseLimits.copy(statementTimeout=1.second),indexing=config.indexing.copy(publicationStatementTimeout=Some(publication)))
  private def database(config: Config)(run: (Database,PostgresArchive) => Unit): Unit = {
    val db=new Database(config,IndexProfileCatalog.current(config))
    try run(db,new PostgresArchive(db,config)) finally db.close()
  }
  /** A trigger on the search rows (`level` STATEMENT or ROW) and its control table, dropped afterwards. */
  private def withTrigger(db: Database,level: String,body: String)(run: => Unit): Unit = {
    def drop(): Unit = db.transaction { c => Sql.exec(c,"DROP FUNCTION IF EXISTS ch_test_publication() CASCADE"); Sql.exec(c,"DROP TABLE IF EXISTS ch_test_control"); () }
    drop()
    db.transaction { c =>
      Sql.exec(c,"CREATE TABLE ch_test_control(kind text NOT NULL,value text NOT NULL)")
      Sql.exec(c,s"CREATE FUNCTION ch_test_publication() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN $body END $$$$")
      Sql.exec(c,s"CREATE TRIGGER ch_test_publication ${if(level=="ROW") "BEFORE" else "AFTER"} INSERT ON ch_search_chunks FOR EACH $level EXECUTE FUNCTION ch_test_publication()")
    }
    try run finally drop()
  }
  private def control(db: Database,kind: String,values: Int*): Unit = db.transaction { c =>
    Sql.exec(c,"DELETE FROM ch_test_control WHERE kind=?",kind); values.foreach(value => Sql.exec(c,"INSERT INTO ch_test_control VALUES(?,?)",kind,value.toString))
  }
  private final case class JobRow(state: String,attempts: Int,error: Option[String],stage: Option[String],transient: Int,range: Option[Int],heldSeconds: Option[Double])
  private def job(db: Database,id: UUID): JobRow = db.transaction(c => Sql.one(c,"SELECT state,attempts,error,failure_stage,transient_failures,transient_range,EXTRACT(epoch FROM lease_until-clock_timestamp()) FROM ch_jobs WHERE id=?",id) { r =>
    JobRow(r.getString(1),r.getInt(2),Option(r.getString(3)),Option(r.getString(4)),r.getInt(5),Option(r.getObject(6,classOf[java.lang.Integer])).map(_.intValue),Option(r.getBigDecimal(7)).map(_.doubleValue))
  }.get)
  private def nextAttempt(db: Database,id: UUID): java.time.Instant = db.transaction(c => Sql.one(c,"SELECT lease_until FROM ch_jobs WHERE id=?",id)(_.getTimestamp(1).toInstant).get)
  /** The hold's time has come: a claim may take the job again. */
  private def due(db: Database,id: UUID): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_jobs SET lease_until=clock_timestamp() WHERE id=? AND state='Queued'",id); () }
  private def messages(count: Int): IngestRequest = {
    val values=(0 until count).map(i => Message(s"m$i",None,"user",s"synthetic message $i",None,i)).toList
    val raw=values.map(m => io.circe.Json.obj("id"->io.circe.Json.fromString(m.id),"text"->io.circe.Json.fromString(m.text)).noSpaces+"\n").mkString
    Fixtures.snapshot().copy(messages=values,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** Polls the server until `condition` holds (a state inside PostgreSQL the test cannot latch on). */
  private def awaitServer(db: Database,condition: String,what: String): Unit = {
    val deadline=Deadline.now+10.seconds
    def holds: Boolean = db.transaction(c => Sql.one(c,s"SELECT $condition")(_.getBoolean(1)).get)
    while(!holds && deadline.hasTimeLeft()) Thread.sleep(10)
    assert(holds,what)
  }
  /** What a port raises while PostgreSQL cannot connect now: the runtime's failure, classified at the boundary. */
  private val unavailable=PostgresFailures.failure(JdbcFailure("database-unavailable",Some("57P03")))
  private val connectionLost=PostgresFailures.failure(JdbcFailure("database-unavailable",Some("08006")))
  /** A record try's bound in tests that do not exercise it. */
  private val recordTry=10.seconds

  test("A1: a publication statement runs under the publication timeout while request transactions keep the statement timeout") {
    CurrentIndexDatabase.withDatabase { (fixture,_,archive) => database(bounded(fixture,4.seconds)) { (db,publisher) =>
      archive.ingest("a",Fixtures.snapshot())
      val claim=publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300).get
      val publication=CurrentIndexDatabase.publication(claim,false)
      withTrigger(db,"STATEMENT","PERFORM pg_sleep(2); INSERT INTO ch_test_control VALUES('seen',current_setting('statement_timeout')); RETURN NULL;") {
        assert(publisher.publishProblems(claim,publication))
        assertEquals(db.transaction(c => Sql.rows(c,"SELECT value FROM ch_test_control WHERE kind='seen'")(_.getString(1))),List("4s"))
        assertEquals(db.transaction(c => Sql.one(c,"SHOW statement_timeout")(_.getString(1))),Some("1s"))
      }
      assertEquals(publisher.session("a",claim.sessionId).indexedRevision,Some(1))
      // The client waits for such a statement as long as the server lets it run, plus the socket timeout.
      val limits=bounded(fixture,4.seconds).databaseLimits
      assertEquals(db.extendedTransaction(4.seconds)(_.getNetworkTimeout),(4.seconds+limits.socketTimeout).toMillis.toInt)
      assertEquals(db.transaction(_.getNetworkTimeout),limits.socketTimeout.toMillis.toInt)
    }}
    val limits=Fixtures.databaseLimits
    assertEquals((IndexingCapacity.defaults.publicationTimeout(limits),IndexingCapacity.defaults.publicationTimeout(limits.copy(statementTimeout=10.minutes))),(5.minutes,10.minutes))
  }

  test("A2: a publication statement cut by its timeout holds the job with back-off, visibly, until the consecutive limit fails it; a retry starts again") {
    CurrentIndexDatabase.withDatabase { (fixture,_,archive) => database(bounded(fixture,1.second)) { (db,publisher) =>
      val config=bounded(fixture,1.second); val log=new WorkerLog
      val worker=lane(publisher,config,log.logger,Worker.Leases.production)
      val receipt=archive.ingest("a",Fixtures.snapshot())
      withTrigger(db,"STATEMENT","PERFORM pg_sleep(2); RETURN NULL;") {
        assert(worker.once.unsafeRunSync())
        val held=job(db,receipt.jobId)
        assertEquals(held.copy(heldSeconds=None),JobRow("Queued",0,Some(Jobs.transientCode),Some("Publication"),1,Some(0),None))
        assert(held.heldSeconds.exists(seconds => seconds>55 && seconds<=60),held.toString)
        assertEquals(publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300),None,"a claim refuses a held job")
        val listed=new PostgresActivity(db,java.time.Clock.systemUTC()).jobs("a",ActivityJobsQuery(None,ActivityJobScope.Current,"lease:\"inactive\"",ActivityJobSort.JobId,SortDirection.Asc,None,50)).jobs
        val next=nextAttempt(db,receipt.jobId)
        assertEquals(listed.map(item => (item.job.id,item.job.state,item.leaseExpiresAt,item.leaseActive)),List((receipt.jobId,JobState.Queued,Some(next.toString),false)))
        assertEquals(log.lines.filter(_.startsWith("job held")),List(s"job held jobId=${receipt.jobId} code=database-transient sqlState=57014 class=JdbcFailure stage=Publication consecutive=1 nextAttemptAt=$next"))
        // Its time come, a claim takes it again; at the consecutive limit it fails.
        db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET transient_failures=? WHERE id=?",Jobs.transientBackoff.limit-1,receipt.jobId)); due(db,receipt.jobId)
        assert(worker.once.unsafeRunSync())
        assertEquals(job(db,receipt.jobId),JobRow("Failed",0,Some(Jobs.transientCode),Some("Publication"),Jobs.transientBackoff.limit,Some(0),None))
        assertEquals(log.lines.filter(_.startsWith("job failed")),List(s"job failed jobId=${receipt.jobId} code=database-transient sqlState=57014 class=JdbcFailure stage=Publication consecutive=10 nextAttemptAt=none"))
        publisher.retry("a",receipt.jobId)
        assertEquals(job(db,receipt.jobId),JobRow("Queued",0,Some(Jobs.transientCode),Some("Publication"),0,None,None))
      }
      assert(worker.once.unsafeRunSync())
      assertEquals(job(db,receipt.jobId).state,"Complete")
    }}
    assertEquals((1 until 10).map(Jobs.transientBackoff.delay).toList,List(1,2,4,8,15,15,15,15,15).map(_.minutes))
    assertEquals(Jobs.transientBackoff.limit,10)
  }

  test("A3: an attempt that commits the range its job last stopped in, or a staged step, restarts the count; one that stops there again adds to it") {
    CurrentIndexDatabase.withDatabase { (fixture,_,archive) => database(bounded(fixture,1.second)) { (db,publisher) =>
      val size=PostgresArchive.searchRowsPerStatement; val (a,b,c)=(0,size,2*size)
      val receipt=archive.ingest("a",messages(3*size))
      val rows=ProblemsPublication.rows(CurrentIndexDatabase.publication(publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300).get,false))
      db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET state='Queued',attempts=0,lease_until=NULL WHERE id=?",receipt.jobId))
      def attempt(): (Option[TransientOutcome],JobRow) = {
        val claim=publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300).get
        val outcome=try { assert(publisher.publishProblems(claim,rows)); None } catch {
          case failure: StorageFailure => assertEquals(failure.state,Some("57014")); Some(publisher.holdTransient(claim,Some(IndexingStage.Publication),Deadline.now+recordTry))
        }
        val row=job(db,receipt.jobId); due(db,receipt.jobId); (outcome,row)
      }
      def counted: (Int,Option[Int]) = { val row=attempt()._2; (row.transient,row.range) }
      withTrigger(db,"ROW","IF EXISTS(SELECT 1 FROM ch_test_control WHERE kind='slow' AND value=NEW.ordinal::text) THEN PERFORM pg_sleep(2); END IF; RETURN NEW;") {
        control(db,"slow",a)
        assertEquals(counted,(1,Some(a)))
        // A is written alone first and commits, then B stops: the count starts again.
        control(db,"slow",b)
        assertEquals(counted,(1,Some(b)))
        assertEquals(counted,(2,Some(b)))
        assertEquals(counted,(3,Some(b)))
        db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET transient_failures=8 WHERE id=?",receipt.jobId))
        val (ninth,_)=attempt()
        assert(ninth.exists { case TransientOutcome.Held(9,_) => true; case _ => false },ninth.toString)
        val (tenth,failed)=attempt()
        assertEquals((tenth,failed.state,failed.attempts,failed.error),(Some(TransientOutcome.Exhausted(10)),"Failed",0,Some(Jobs.transientCode)))
        // A staged step written again (P2 from its first step) restarts the count.
        publisher.retry("a",receipt.jobId)
        db.transaction { x =>
          Sql.exec(x,"UPDATE ch_jobs SET transient_failures=3,transient_range=? WHERE id=?",b,receipt.jobId)
          Sql.exec(x,"UPDATE ch_staged_generations SET resume=jsonb_set(resume,'{step}','0') WHERE job_id=?",receipt.jobId)
        }
        assertEquals(counted,(1,Some(b)))
        // A marker off the range grid names no range of this publication: the ranges are written in order and none counts.
        db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET transient_failures=3,transient_range=? WHERE id=?",a+size/2,receipt.jobId))
        control(db,"slow",c)
        assertEquals(counted,(4,Some(c)))
        assertEquals(publisher.session("a",receipt.sessionId).indexedRevision,None)
        // The switch follows every range.
        control(db,"slow")
        val (published,complete)=attempt()
        assertEquals((published,complete.state),(None,"Complete"))
      }
      assertEquals(db.transaction(x => Sql.one(x,"SELECT count(*) FROM ch_search_chunks WHERE session_id=?",receipt.sessionId)(_.getInt(1))),Some(3*size))
    }}
  }

  test("A3 parallel: under production's publication gate the recorded range commits alone first (B and C start only after its commit), then two writers write the other ranges at once; the switch follows every range") {
    CurrentIndexDatabase.withDatabase { (fixture,_,archive) =>
      // Production sizing (maxConnections 12): the gate's 3 permits, so 3 writers for the ranges after the recorded one.
      val config=fixture.copy(databaseLimits=fixture.databaseLimits.copy(maxConnections=12))
      val db=Database.service(config,IndexProfileCatalog.current(config))
      try {
        val publisher=new PostgresArchive(db.background,config)
        assertEquals(db.publicationPermits,3)
        val size=PostgresArchive.searchRowsPerStatement; val (a,b,c)=(0,size,2*size)
        val receipt=archive.ingest("a",messages(3*size))
        val rows=ProblemsPublication.rows(CurrentIndexDatabase.publication(publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300).get,false))
        def again(range: Option[Int]): Claim = {
          db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET state='Queued',attempts=0,lease_until=NULL,transient_failures=?,transient_range=? WHERE id=?",range.size,range.fold(-1)(identity),receipt.jobId))
          if(range.isEmpty) db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET transient_range=NULL WHERE id=?",receipt.jobId))
          publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300).get
        }
        // Range A's statement waits in its first row (before its commit) until `first`. Ranges B and C's first rows check on
        // entry that A's row is committed (a new snapshot sees no uncommitted row of another transaction; else SQLSTATE
        // P0042), then wait until `release`.
        withTrigger(db,"ROW",s"IF NEW.ordinal=$a THEN WHILE NOT EXISTS(SELECT 1 FROM ch_test_control WHERE kind='first') LOOP PERFORM pg_sleep(0.01); END LOOP; END IF; "+
          s"IF NEW.ordinal IN ($b,$c) THEN IF NOT EXISTS(SELECT 1 FROM ch_search_chunks WHERE generation=NEW.generation AND ordinal=$a) THEN "+
          "RAISE EXCEPTION 'range entered before range A committed' USING ERRCODE='P0042'; END IF; "+
          "WHILE NOT EXISTS(SELECT 1 FROM ch_test_control WHERE kind='release') LOOP PERFORM pg_sleep(0.01); END LOOP; END IF; RETURN NEW;") {
          // The first attempt stages the generation and stops in its pieces (a sequential phase: no writer outlives it);
          // its record names range A, as a transient hold of a search-row failure does.
          db.transaction { x =>
            Sql.exec(x,"CREATE FUNCTION ch_test_pieces() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic step failure'; END $$")
            Sql.exec(x,"CREATE TRIGGER ch_test_pieces BEFORE INSERT ON ch_chunks FOR EACH STATEMENT EXECUTE FUNCTION ch_test_pieces()")
          }
          try intercept[StorageFailure](publisher.publishProblems(again(None),rows))
          finally db.transaction(x => Sql.exec(x,"DROP FUNCTION ch_test_pieces() CASCADE"))
          def writing(condition: String): String = s"(SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND $condition AND query LIKE 'INSERT INTO ch_search_chunks%')"
          def written: Option[Int] = db.transaction(x => Sql.one(x,"SELECT count(*) FROM ch_search_chunks WHERE session_id=?",receipt.sessionId)(_.getInt(1)))
          val outcome=new java.util.concurrent.atomic.AtomicReference[Either[Throwable,Boolean]](null)
          val publishing=IO.blocking(publisher.publishProblems(again(Some(a)),rows)).attempt.flatTap(value => IO(outcome.set(value))).start.unsafeRunSync()
          def ended(what: String): Unit = Option(outcome.get).foreach(value => fail(s"the publication ended $what: "+value.left.map {
            case failure: StorageFailure => s"${failure.origin.getMessage} SQLSTATE ${failure.state.getOrElse("none")}"
            case other => other.toString
          }))
          try {
            // A holds before its commit, nothing committed; a writer of B or C entering now fails P0042.
            awaitServer(db,writing("wait_event='PgSleep'")+">=1","range A waits before its commit")
            assertEquals(written,Some(0))
            control(db,"first",1)
            // A committed, then two writers wait in ranges B and C at once; the switch waits for both.
            val deadline=Deadline.now+10.seconds
            def waiting: Boolean = db.transaction(c => Sql.one(c,"SELECT "+writing("wait_event='PgSleep'")+"=2")(_.getBoolean(1)).get)
            while(!waiting && outcome.get==null && deadline.hasTimeLeft()) Thread.sleep(10)
            ended("before two writers waited in ranges B and C")
            assert(waiting,"two writers wait in ranges B and C at once")
            assertEquals(written,Some(size))
            assertEquals(publisher.session("a",receipt.sessionId).indexedRevision,None)
          } finally { control(db,"first",1); control(db,"release",1) }
          publishing.joinWithNever.unsafeRunSync()
          assertEquals(outcome.get,Right(true))
        }
        assertEquals((job(db,receipt.jobId).state,db.transaction(x => Sql.one(x,"SELECT count(*) FROM ch_search_chunks WHERE session_id=?",receipt.sessionId)(_.getInt(1)))),("Complete",Some(3*size)))
      } finally db.close()
    }
  }

  test("55P03: a lock timeout on the job's staging lock while an earlier attempt's staging transaction still runs holds the job, not charged") {
    CurrentIndexDatabase.withDatabase { (fixture,_,archive) =>
      // Publication statements may run a minute; any lock wait ends after 500 ms (requests keep 30 s statements).
      val config=fixture.copy(databaseLimits=fixture.databaseLimits.copy(lockTimeout=500.millis),indexing=fixture.indexing.copy(publicationStatementTimeout=Some(1.minute)))
      database(config) { (db,publisher) =>
        val log=new WorkerLog
        val receipt=archive.ingest("a",Fixtures.snapshot())
        val earlier=publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300).get
        // The earlier attempt's search-row statement stays in PostgreSQL until the test releases it.
        withTrigger(db,"ROW","WHILE NOT EXISTS(SELECT 1 FROM ch_test_control WHERE kind='release') LOOP PERFORM pg_sleep(0.01); END LOOP; RETURN NEW;") {
          val leftover=IO.blocking(publisher.publishProblems(earlier,CurrentIndexDatabase.publication(earlier,false))).start.unsafeRunSync()
          try {
            awaitServer(db,"EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND wait_event='PgSleep' AND query LIKE 'INSERT INTO ch_search_chunks%')","the earlier attempt's statement runs")
            // Its failure was recorded while the statement ran (as the first failing writer's report does).
            assert(publisher.holdTransient(earlier,Some(IndexingStage.Publication),Deadline.now+recordTry).isInstanceOf[TransientOutcome.Held])
            due(db,receipt.jobId)
            assert(lane(publisher,config,log.logger,Worker.Leases.production).once.unsafeRunSync())
            // Held, its attempt refunded; the count starts at 1: this attempt committed its model answers' checkpoints.
            val next=nextAttempt(db,receipt.jobId)
            assertEquals(job(db,receipt.jobId).copy(heldSeconds=None),JobRow("Queued",0,Some(Jobs.transientCode),Some("Publication"),1,None,None))
            assertEquals(log.lines.filter(_.startsWith("job ")),List(s"job held jobId=${receipt.jobId} code=database-transient sqlState=55P03 class=JdbcFailure stage=Publication consecutive=1 nextAttemptAt=$next"))
          } finally control(db,"release",1)
          // The earlier attempt's statement commits its rows; its claim no longer switches anything.
          assert(!leftover.joinWithNever.unsafeRunSync())
        }
        due(db,receipt.jobId)
        assert(lane(publisher,config,log.logger,Worker.Leases.production).once.unsafeRunSync())
        assertEquals(job(db,receipt.jobId).state,"Complete")
      }
    }
  }

  test("55P03: a live writer's lock on the job's staged rows and a deterministic failure are charged as today and end a run of transient failures") {
    CurrentIndexDatabase.withDatabase { (fixture,_,archive) =>
      val config=fixture.copy(databaseLimits=fixture.databaseLimits.copy(lockTimeout=500.millis))
      database(config) { (db,publisher) =>
        val worker=lane(publisher,config,logstage.IzLogger(),Worker.Leases.production)
        val receipt=archive.ingest("a",Fixtures.snapshot())
        db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET transient_failures=4,transient_range=0 WHERE id=?",receipt.jobId))
        withTrigger(db,"STATEMENT","RAISE EXCEPTION 'synthetic deterministic failure';") {
          assert(worker.once.unsafeRunSync())
          assertEquals(job(db,receipt.jobId),JobRow("Queued",1,Some("worker-fault"),Some("Publication"),0,None,None))
        }
        // A transaction that is no staging transaction of the job holds one of its staged chunks: the next attempt's
        // search-row statement (its foreign key check) waits for it until the lock timeout.
        val held=new java.util.concurrent.CountDownLatch(1); val release=new java.util.concurrent.CountDownLatch(1)
        val holder=IO.blocking(db.transaction { c =>
          Sql.one(c,"SELECT ch.id FROM ch_chunks ch JOIN ch_staged_generations st ON st.generation=ch.generation WHERE st.job_id=? ORDER BY ch.ordinal LIMIT 1 FOR UPDATE OF ch",receipt.jobId)(_ => ()).get
          held.countDown(); release.await()
        }).start.unsafeRunSync()
        try {
          held.await()
          assert(worker.once.unsafeRunSync())
          assertEquals(job(db,receipt.jobId),JobRow("Queued",2,Some("worker-fault"),Some("Publication"),0,None,None))
        } finally { release.countDown(); holder.joinWithNever.unsafeRunSync() }
        assert(worker.once.unsafeRunSync())
        assertEquals(job(db,receipt.jobId).state,"Complete")
      }
    }
  }

  // The answer's write: the checkpoint with annotation continuations off, acceptAnnotation with them on (ANNOT2).
  List(false,true).foreach { on => test(s"record: refused while the database is unavailable, tried again until it is taken before the lease end: held once, attempts unchanged, no model call repeated (annotationContinuations=$on)") {
    CurrentIndexDatabase.withDatabase { (fixture,db,archive) =>
      val config=ModelFixtures.continuations(fixture,on)
      val log=new WorkerLog; val annotator=new Annotator
      val tries=new AtomicInteger(0); val answerLost=new AtomicBoolean(true)
      val wrapper=new ForwardingArchive(archive) {
        // The model's answer is written while the database goes away.
        override def checkpoint(c: Claim,key: CheckpointKey,value: io.circe.Json): Unit =
          if(!on && key.stage==IndexingStage.Annotation && answerLost.getAndSet(false)) throw connectionLost else super.checkpoint(c,key,value)
        override def acceptAnnotation(c: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: io.circe.Json): Unit =
          if(on && answerLost.getAndSet(false)) throw connectionLost else super.acceptAnnotation(c,key,attempt,continuations,value)
        // Refused twice; the third try commits but its acknowledgement is lost; the fourth finds it recorded.
        override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = tries.incrementAndGet() match {
          case 1 | 2 => throw unavailable
          case 3 => super.holdTransient(c,stage,deadline); throw connectionLost
          case _ => super.holdTransient(c,stage,deadline)
        }
      }
      val receipt=archive.ingest("a",Fixtures.snapshot())
      assert(lane(wrapper,config,log.logger,Worker.Leases.production,annotator).once.unsafeRunSync())
      assertEquals(job(db,receipt.jobId).copy(heldSeconds=None),JobRow("Queued",0,Some(Jobs.transientCode),None,1,None,None))
      assertEquals((tries.get,annotator.calls.get),(4,1))
      assertEquals(log.lines.filter(_.startsWith("job ")),List(s"job held jobId=${receipt.jobId} code=database-transient sqlState=08006 class=JdbcFailure stage=none consecutive=1 nextAttemptAt=${nextAttempt(db,receipt.jobId)}"))
    }
  }}

  test("connection-unavailable without a SQLSTATE (a pool that gets no connection by its deadline) is transient: the failure and a refused record try, then a fenced hold and one refund") {
    CurrentIndexDatabase.withDatabase { (config,db,archive) =>
      // The work and its record run on a runtime with no connection yet whose logins take longer than its 1 s budget, so
      // each borrow ends at the deadline with no login failure recorded; the second record try lets the logins through.
      val logins=new java.util.concurrent.CountDownLatch(1)
      val slow=config.copy(databaseLimits=config.databaseLimits.copy(connectTimeout=1.second))
      val factory=new ponygirls.runtime.JdbcConnectionFactory {
        def open(url: String,properties: java.util.Properties): java.sql.Connection = { logins.await(30,java.util.concurrent.TimeUnit.SECONDS); java.sql.DriverManager.getConnection(url,properties) }
      }
      val stalled=Database.withFactory(slow,db.profiles,factory)
      try {
        val stalledArchive=new PostgresArchive(stalled,slow)
        val failures=new ConcurrentLinkedQueue[Throwable]; val tries=new AtomicInteger(0); val log=new WorkerLog
        val wrapper=new ForwardingArchive(archive) {
          override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] =
            try stalledArchive.windowWork(c,key) catch { case error: Throwable => failures.add(error); throw error }
          override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = {
            if(tries.incrementAndGet()==2) logins.countDown()
            try stalledArchive.holdTransient(c,stage,deadline) catch { case error: Throwable => failures.add(error); throw error }
          }
        }
        val receipt=archive.ingest("a",Fixtures.snapshot())
        assert(lane(wrapper,config,log.logger,Worker.Leases.production).once.unsafeRunSync())
        assertEquals(failures.asScala.toList,List.fill(2)(PostgresFailures.failure(JdbcFailure("connection-unavailable",None))))
        val held=job(db,receipt.jobId)
        assertEquals((held.state,held.attempts,held.error,held.transient,tries.get),("Queued",0,Some(Jobs.transientCode),1,2))
        assert(held.heldSeconds.exists(_>0),held.toString)
        assert(log.lines.exists(_.startsWith(s"job held jobId=${receipt.jobId} code=database-transient sqlState=none class=JdbcFailure ")),log.lines.mkString("\n"))
      } finally { logins.countDown(); stalled.close() }
    }
  }

  test("record: a claim taken over between tries writes nothing") {
    CurrentIndexDatabase.withDatabase { (config,db,archive) =>
      val log=new WorkerLog; val tries=new AtomicInteger(0)
      val wrapper=new ForwardingArchive(archive) {
        override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
        override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = {
          if(tries.incrementAndGet()==1) {
            // Meanwhile the lease ended and another lane claimed the job.
            db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",c.jobId))
            // Not munit's assert: the test thread holds its lock while the lane runs.
            require(archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).nonEmpty,"the other lane's claim")
            throw unavailable
          }
          super.holdTransient(c,stage,deadline)
        }
      }
      val receipt=archive.ingest("a",Fixtures.snapshot())
      assert(lane(wrapper,config,log.logger,Worker.Leases.production).once.unsafeRunSync())
      val taken=job(db,receipt.jobId)
      assertEquals(taken.copy(heldSeconds=None),JobRow("Running",2,None,None,0,None,None))
      assert(taken.heldSeconds.exists(_>290),taken.toString)
      assertEquals(tries.get,2)
      assertEquals(log.lines.filter(_.startsWith("job ")),List(s"job not held jobId=${receipt.jobId} code=database-transient sqlState=57P03 class=JdbcFailure stage=none: the claim ended"))
    }
  }

  test("record: a database back at least the skew margin plus a try's bound before the lease end is held; one back inside the last margin is charged as today, through reclaim") {
    CurrentIndexDatabase.withDatabase { (config,db,archive) =>
      // A lease of 3 s tracked less 1 s, tries bounded at 1 s: the database must be back 2 s before the lease end.
      val leases=Worker.Leases(3.seconds,30.seconds,1.second,1.second,Worker.Leases.production.minimumTry)
      def attempt(owner: String,backAfter: FiniteDuration): (UUID,List[Deadline],Deadline,Deadline,WorkerLog) = {
        val log=new WorkerLog
        val tries=new ConcurrentLinkedQueue[Deadline]; val claimed=new java.util.concurrent.atomic.AtomicReference[Deadline]
        val wrapper=new ForwardingArchive(archive) {
          override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = { claimed.compareAndSet(null,Deadline.now); super.claim(profiles,scope,lease,large) }
          override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
          override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = {
            tries.add(Deadline.now)
            if(Deadline.now<claimed.get+backAfter) throw unavailable else super.holdTransient(c,stage,deadline)
          }
        }
        val receipt=archive.ingest(owner,Fixtures.snapshot())
        val started=Deadline.now
        assert(lane(wrapper,config,log.logger,leases).once.unsafeRunSync())
        (receipt.jobId,tries.asScala.toList,claimed.get,started,log)
      }
      // Back 0.7 s after the claim, 2.3 s before the lease end: held, not charged.
      val (held,_,_,_,heldLog)=attempt("a",700.millis)
      assertEquals(job(db,held).copy(heldSeconds=None),JobRow("Queued",0,Some(Jobs.transientCode),None,1,None,None))
      assert(heldLog.lines.exists(_.startsWith(s"job held jobId=$held ")),heldLog.lines.mkString("\n"))
      // Back 2.5 s after the claim, inside the last 0.5 s: no try after the tracked end (2 s) nor with less than minimumTry left
      // to it (R-a2 M1), the job keeps its lease.
      val (charged,tries,claimed,started,log)=attempt("b",2500.millis)
      val ended=Deadline.now; val trackedEnd=claimed+leases.lease-leases.skewMargin
      assert(tries.size>=2 && tries.forall(_<trackedEnd),tries.map(trackedEnd-_).toString)
      assert(ended-started>=leases.lease-leases.skewMargin-leases.minimumTry,s"gave up ${leases.lease-leases.skewMargin-(ended-started)} before the tracked lease end")
      assert(log.lines.exists(_.startsWith(s"job failure not recorded jobId=$charged failureCode=database-transient")),log.lines.mkString("\n"))
      assertEquals(job(db,charged).copy(heldSeconds=None),JobRow("Running",1,None,None,0,None,None))
      db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",charged))
      assert(archive.claim(archive.knownProfiles,ClaimScope.Owner("b"),300).nonEmpty)
      assertEquals(job(db,charged).attempts,2)
    }
    assertEquals((Worker.Leases.production,Worker.FailureBackoff.production.delay),(Worker.Leases(300.seconds,30.seconds,5.seconds,4500.millis,100.millis),2.seconds))
  }

  /** R-a2 M1: a try's end may follow its deadline by the abort of its connection; with `recordTry` a try ends within
    * `shutdownBound` of its start (spec section-r5 §1, T2). */
  private val abortAllowance=500.millis
  private val shutdownBound=5.seconds
  /** A pool's logins, each connection decorated: `commit` and `rollback` may be intercepted; `aborted` opens once the
    * connection was aborted (by the try's watch). */
  private final class Decorated(intercept: (String,java.sql.Connection,CountDownLatch) => Option[AnyRef]) extends ponygirls.runtime.JdbcConnectionFactory {
    def open(url: String,properties: java.util.Properties): java.sql.Connection = {
      val c=java.sql.DriverManager.getConnection(url,properties); val aborted=new CountDownLatch(1)
      java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[java.sql.Connection]),new java.lang.reflect.InvocationHandler {
        def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
          val args=Option(raw).getOrElse(Array.empty[AnyRef])
          try {
            if(method.getName=="abort") { method.invoke(c,args*); aborted.countDown(); null }
            else (if(args.isEmpty) intercept(method.getName,c,aborted) else None).getOrElse(method.invoke(c,args*))
          } catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        }
      }).asInstanceOf[java.sql.Connection]
    }
  }
  private final case class Fenced(state: String,attempts: Int,transient: Int,lease: Option[String],xmin: String,fence: Long,run: String)
  private def fenced(db: Database,id: UUID): Fenced = db.transaction(c => Sql.one(c,"SELECT state,attempts,transient_failures,lease_until::text,xmin::text,fence,run_id::text FROM ch_jobs WHERE id=?",id) { r =>
    Fenced(r.getString(1),r.getInt(2),r.getInt(3),Option(r.getString(4)),r.getString(5),r.getLong(6),r.getString(7))
  }.get)

  test("T2 shutdown: a record try in flight on the production budget, past a wait for the shared permit and one in SQL, ends by its deadline + 0.5 s, within 5 s of its start; no second try, no refund") {
    CurrentIndexDatabase.withDatabase { (fixture,db,archive) =>
      // Two connections: the shared permit (publication gate 1) and the renewal permit. Publication statements end after
      // 1 s; requests' (and the record's) statement and lock timeouts stay 30 s and 35 s, so only D bounds the record's wait.
      val config=fixture.copy(databaseLimits=fixture.databaseLimits.copy(maxConnections=Database.controlConnections+1,queueTimeout=10.seconds),
        indexing=fixture.indexing.copy(publicationStatementTimeout=Some(1.second)))
      database(config) { (lanes,publisher) =>
        assertEquals(lanes.publicationPermits,1)
        val entered=new CountDownLatch(1); val proceed=new CountDownLatch(1); val tries=new AtomicInteger(0)
        val recorder=new java.util.concurrent.atomic.AtomicReference[(Deadline,Deadline,Thread)]
        val wrapper=new ForwardingArchive(publisher) {
          // Blocking here proves the publication failed and released its permit before the record.
          override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = {
            tries.incrementAndGet(); recorder.set((Deadline.now,deadline,Thread.currentThread())); entered.countDown(); proceed.await()
            super.holdTransient(c,stage,deadline)
          }
        }
        val receipt=archive.ingest("a",Fixtures.snapshot())
        val permit=new CountDownLatch(1); val release=new CountDownLatch(1); val locked=new CountDownLatch(1); val unlock=new CountDownLatch(1)
        withTrigger(db,"STATEMENT","PERFORM pg_sleep(2); RETURN NULL;") {
          val running=lane(wrapper,config,logstage.IzLogger(),Worker.Leases.production).once.start.unsafeRunSync()
          val holder=IO.blocking { entered.await(); lanes.transaction { _ => permit.countDown(); release.await() } }.start.unsafeRunSync()
          val rowLock=IO.blocking { permit.await(); db.transaction { c => Sql.one(c,"SELECT id FROM ch_sources WHERE id=? FOR UPDATE",receipt.sessionId)(_ => ()); locked.countDown(); unlock.await() } }.start.unsafeRunSync()
          try {
            assert(locked.await(30,java.util.concurrent.TimeUnit.SECONDS))
            proceed.countDown()
            val (entry,deadline,thread)=recorder.get
            val parked=Deadline.now+10.seconds
            def inAdmission: Boolean = thread.getState==Thread.State.TIMED_WAITING && thread.getStackTrace.exists(_.getClassName=="ponygirls.runtime.BlockingAdmission")
            while(!inAdmission && parked.hasTimeLeft()) Thread.onSpinWait()
            assert(inAdmission,"the record waits for the shared permit")
            assertEquals(lanes.control(c => Sql.one(c,"SELECT 1")(_.getInt(1))),Some(1))
            val cancelled=running.cancel.unsafeToFuture()
            // The permit is released after H = 1 s (spec section-r5 §3: the admission spends budget; the order is latched).
            Thread.sleep(1000)
            release.countDown()
            awaitServer(db,"EXISTS(SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE 'SELECT revision FROM ch_sources%')","the record waits for the source row")
            scala.concurrent.Await.result(cancelled,30.seconds)
            val stopped=Deadline.now
            assert(stopped>=deadline && stopped<=entry+shutdownBound && stopped<=deadline+abortAllowance,s"stopped ${stopped-entry} after the try's start, ${stopped-deadline} after its deadline")
            assert(running.join.unsafeRunSync().isCanceled)
            assertEquals(tries.get,1)
            assertEquals(job(db,receipt.jobId).copy(heldSeconds=None),JobRow("Running",1,None,None,0,None,None))
          } finally {
            proceed.countDown(); release.countDown(); unlock.countDown()
            running.cancel.unsafeRunSync(); holder.joinWithNever.unsafeRunSync(); rowLock.joinWithNever.unsafeRunSync()
          }
        }
      }
    }
    assertEquals(Worker.Leases.production.recordTry+abortAllowance,shutdownBound)
  }

  test("T3 a record whose COMMIT took effect but whose reply was cut by the try's abort (deadline-expired) is read again under the fence: held once, exhausted once, a later claim untouched") {
    CurrentIndexDatabase.withDatabase { (config,db,archive) =>
      // Try 1's COMMIT reaches the server; once the test has seen the committed hold, the reply is withheld until the try's
      // watch aborts the connection, then the driver fails without a SQLSTATE.
      val cut=new AtomicBoolean(false); val seen=new java.util.concurrent.atomic.AtomicReference[() => Unit](() => ())
      val proxied=Database.withFactory(config,db.profiles,new Decorated((method,c,aborted) =>
        if(method=="commit" && cut.getAndSet(false)) {
          c.commit(); seen.get()(); aborted.await(10,java.util.concurrent.TimeUnit.SECONDS)
          throw new java.sql.SQLException("the reply was lost")
        } else None))
      try {
        val recording=new PostgresArchive(proxied,config)
        val leases=Worker.Leases.production.copy(recordTry=1.second)
        /** One attempt failing transiently; its record's try 1 cut after COMMIT; `second` runs before try 2. */
        def attempt(owner: String,previous: Int,second: Claim => Unit): (UUID,Fenced,(Throwable,Deadline,Deadline),List[String]) = {
          val log=new WorkerLog; val tries=new AtomicInteger(0)
          val committed=new java.util.concurrent.atomic.AtomicReference[Fenced]; val failed=new java.util.concurrent.atomic.AtomicReference[(Throwable,Deadline,Deadline)]
          val receipt=archive.ingest(owner,Fixtures.snapshot())
          db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET transient_failures=? WHERE id=?",previous,receipt.jobId))
          val wrapper=new ForwardingArchive(archive) {
            override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
            override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = tries.incrementAndGet() match {
              case 1 =>
                seen.set(() => committed.set(fenced(db,c.jobId))); cut.set(true)
                try recording.holdTransient(c,stage,deadline) catch { case error: Throwable => failed.set((error,deadline,Deadline.now)); throw error }
              case _ => second(c); recording.holdTransient(c,stage,deadline)
            }
          }
          assert(lane(wrapper,config,log.logger,leases).once.unsafeRunSync())
          assertEquals(tries.get,2)
          (receipt.jobId,committed.get,failed.get,log.lines.filter(_.startsWith("job ")))
        }
        def cutAtDeadline(failure: (Throwable,Deadline,Deadline)): Unit = {
          val (error,deadline,ended)=failure
          assertEquals(error,PostgresFailures.failure(JdbcFailure("deadline-expired",None)))
          assert(ended<=deadline+abortAllowance,s"ended ${ended-deadline} after its deadline")
        }
        // (a) Held: try 2 reports the committed hold and writes nothing.
        val (held,heldRow,heldFailure,heldLog)=attempt("a",0,_ => ())
        cutAtDeadline(heldFailure)
        assertEquals(heldRow.copy(lease=None,xmin="",fence=0,run=""),Fenced("Queued",0,1,None,"",0,""))
        assertEquals(fenced(db,held),heldRow)
        assertEquals(heldLog,List(s"job held jobId=$held code=database-transient sqlState=57P03 class=JdbcFailure stage=none consecutive=1 nextAttemptAt=${nextAttempt(db,held)}"))
        // (b) Exhausted: try 1 committed the job Failed at the limit; try 2 reports it.
        val (failed,failedRow,failedFailure,failedLog)=attempt("b",Jobs.transientBackoff.limit-1,_ => ())
        cutAtDeadline(failedFailure)
        assertEquals((failedRow.state,failedRow.attempts,failedRow.transient,failedRow.lease),("Failed",0,Jobs.transientBackoff.limit,None))
        assertEquals(fenced(db,failed),failedRow)
        assertEquals(failedLog,List(s"job failed jobId=$failed code=database-transient sqlState=57P03 class=JdbcFailure stage=none consecutive=${Jobs.transientBackoff.limit} nextAttemptAt=none"))
        // (c) Before try 2 the hold becomes claimable and another claim takes the job: try 2 reports the claim ended and
        // leaves the new claim's row as it is.
        val taken=new java.util.concurrent.atomic.AtomicReference[Fenced]
        val (claimed,claimedRow,claimedFailure,claimedLog)=attempt("c",0,c => {
          db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=? AND state='Queued'",c.jobId))
          // Not munit's assert: the lane's thread.
          require(archive.claim(archive.knownProfiles,ClaimScope.Owner("c"),300).nonEmpty,"the other claim")
          taken.set(fenced(db,c.jobId))
        })
        cutAtDeadline(claimedFailure)
        // A claim moves the fence (the run changes only with a retry).
        assertEquals((taken.get.state,taken.get.fence),("Running",claimedRow.fence+1))
        assertEquals(fenced(db,claimed),taken.get)
        assertEquals(claimedLog,List(s"job not held jobId=$claimed code=database-transient sqlState=57P03 class=JdbcFailure stage=none: the claim ended"))
      } finally proxied.close()
    }
  }

  test("T4a each record try's deadline is min(its start + recordTry, the tracked lease end), no try starts with less than minimumTry left, then the failure is not recorded") {
    CurrentIndexDatabase.withDatabase { (config,db,archive) =>
      val leases=Worker.Leases(2.seconds,30.seconds,Duration.Zero,1.second,Worker.Leases.production.minimumTry)
      // Every login of the record's pool is refused at once.
      val unreachable=Database.withFactory(config,db.profiles,new ponygirls.runtime.JdbcConnectionFactory {
        def open(url: String,properties: java.util.Properties): java.sql.Connection = throw new java.sql.SQLException("refused","08001")
      })
      try {
        val recording=new PostgresArchive(unreachable,config)
        val log=new WorkerLog; val tries=new ConcurrentLinkedQueue[(Deadline,Deadline)]; val claimed=new java.util.concurrent.atomic.AtomicReference[Deadline]
        val wrapper=new ForwardingArchive(archive) {
          override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = { claimed.compareAndSet(null,Deadline.now); super.claim(profiles,scope,lease,large) }
          override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
          override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = { tries.add((Deadline.now,deadline)); recording.holdTransient(c,stage,deadline) }
        }
        val receipt=archive.ingest("a",Fixtures.snapshot())
        val started=Deadline.now
        assert(lane(wrapper,config,log.logger,leases,pause=Worker.FailureBackoff(200.millis)).once.unsafeRunSync())
        // The tracked end T lies between the lane's start and the claim's call (each + the lease, skew 0).
        val (lower,upper)=(started+leases.lease,claimed.get+leases.lease)
        val gaveUp=log.lines.indexWhere(_.startsWith(s"job failure not recorded jobId=${receipt.jobId} failureCode=database-transient code=worker-fault exceptionClass=ponygirls.runtime.JdbcFailure sqlState=08001 "))
        assert(gaveUp>=0,log.lines.mkString("\n"))
        val recorded=tries.asScala.toList
        assert(recorded.size>=2,recorded.toString)
        recorded.foreach { (entry,deadline) =>
          assert(deadline<=entry+leases.recordTry && deadline<=upper && deadline-entry>=leases.minimumTry && entry<upper,(entry,deadline,upper).toString)
        }
        assert(Deadline.now>=lower-leases.minimumTry,s"gave up ${lower-Deadline.now} before the tracked end")
        assertEquals(job(db,receipt.jobId).copy(heldSeconds=None),JobRow("Running",1,None,None,0,None,None))
      } finally unreachable.close()
    }
  }

  test("T4c a permanent error raised before the try's deadline but delivered after it (its ROLLBACK cut by the abort) is not retried: one try, reported at once") {
    CurrentIndexDatabase.withDatabase { (config,db,archive) =>
      val leases=Worker.Leases(5.seconds,30.seconds,Duration.Zero,1.second,Worker.Leases.production.minimumTry)
      // The record's ROLLBACK reaches the driver only once the try's watch aborted the connection (at most 10 s).
      val rollbacks=new AtomicInteger(0)
      val proxied=Database.withFactory(config,db.profiles,new Decorated((method,_,aborted) =>
        if(method=="rollback") { rollbacks.incrementAndGet(); aborted.await(10,java.util.concurrent.TimeUnit.SECONDS); None } else None))
      def drop(): Unit = db.transaction { c => Sql.exec(c,"DROP FUNCTION IF EXISTS ch_test_refuse() CASCADE"); () }
      try {
        val recording=new PostgresArchive(proxied,config)
        val log=new WorkerLog; val tries=new ConcurrentLinkedQueue[(Throwable,Deadline,Deadline)]
        val wrapper=new ForwardingArchive(archive) {
          // After the claim every UPDATE of the jobs fails P0001: the record's fails before its deadline.
          override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = {
            db.transaction { x =>
              Sql.exec(x,"CREATE FUNCTION ch_test_refuse() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic permanent failure'; END $$")
              Sql.exec(x,"CREATE TRIGGER ch_test_refuse BEFORE UPDATE ON ch_jobs FOR EACH STATEMENT EXECUTE FUNCTION ch_test_refuse()")
            }
            throw unavailable
          }
          override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome =
            try recording.holdTransient(c,stage,deadline) catch { case error: Throwable => tries.add((error,deadline,Deadline.now)); throw error }
        }
        val receipt=archive.ingest("a",Fixtures.snapshot())
        drop()
        assert(lane(wrapper,config,log.logger,leases,pause=Worker.FailureBackoff(200.millis)).once.unsafeRunSync())
        val recorded=tries.asScala.toList
        assertEquals(recorded.map(_._1),List(PostgresFailures.failure(JdbcFailure("database-unavailable",Some("P0001")))))
        val (_,deadline,delivered)=recorded.head
        assert(delivered>=deadline,s"delivered ${deadline-delivered} before its deadline")
        assertEquals(rollbacks.get,1)
        val reported=log.lines.filter(_.startsWith("job "))
        assert(reported.size==1 && reported.head.startsWith(s"job failure not recorded jobId=${receipt.jobId} failureCode=database-transient ") && reported.head.contains(" sqlState=P0001 "),reported.mkString("\n"))
        drop()
        assertEquals(job(db,receipt.jobId).copy(heldSeconds=None),JobRow("Running",1,None,None,0,None,None))
      } finally { drop(); proxied.close() }
    }
  }

  test("hold: a lease that ends between the record's read and its write leaves the job as it was, in both branches") {
    CurrentIndexDatabase.withDatabase { (config,db,archive) =>
      List("a"->0,"b"->(Jobs.transientBackoff.limit-1)).foreach { (owner,previous) =>
        val receipt=archive.ingest(owner,Fixtures.snapshot())
        val claim=archive.claim(archive.knownProfiles,ClaimScope.Owner(owner),300).get
        db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET transient_failures=?,lease_until=clock_timestamp()+interval '2 seconds' WHERE id=?",previous,receipt.jobId))
        // Before the record's UPDATE scans (a statement-level trigger), the lease the record's read saw valid ends.
        def drop(): Unit = db.transaction { c => Sql.exec(c,"DROP FUNCTION IF EXISTS ch_test_expiry() CASCADE"); Sql.exec(c,"DROP TABLE IF EXISTS ch_test_fired"); () }
        drop()
        db.transaction { c =>
          Sql.exec(c,"CREATE TABLE ch_test_fired(job uuid NOT NULL)")
          Sql.exec(c,s"CREATE FUNCTION ch_test_expiry() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN WHILE EXISTS(SELECT 1 FROM ch_jobs WHERE id='${receipt.jobId}' AND lease_until>clock_timestamp()) LOOP PERFORM pg_sleep(0.01); END LOOP; INSERT INTO ch_test_fired VALUES('${receipt.jobId}'); RETURN NULL; END $$$$")
          Sql.exec(c,"CREATE TRIGGER ch_test_expiry BEFORE UPDATE ON ch_jobs FOR EACH STATEMENT EXECUTE FUNCTION ch_test_expiry()")
        }
        try {
          assertEquals(archive.holdTransient(claim,Some(IndexingStage.Publication),Deadline.now+recordTry),TransientOutcome.Ended)
          assertEquals(db.transaction(c => Sql.one(c,"SELECT count(*)::int FROM ch_test_fired")(_.getInt(1))),Some(1),"the record read a valid lease and then wrote")
        } finally drop()
        assertEquals(job(db,receipt.jobId).copy(heldSeconds=None),JobRow("Running",1,None,None,previous,None,None))
      }
    }
  }

  test("55P03: a lock timeout at the leftover barrier keeps the range the job last stopped in") {
    CurrentIndexDatabase.withDatabase { (fixture,_,archive) =>
      val published=bounded(fixture,1.second)
      val config=published.copy(databaseLimits=published.databaseLimits.copy(lockTimeout=500.millis))
      database(config) { (db,publisher) =>
        val size=PostgresArchive.searchRowsPerStatement
        val receipt=archive.ingest("a",messages(2*size))
        val first=publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300).get
        val rows=ProblemsPublication.rows(CurrentIndexDatabase.publication(first,false))
        db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET state='Queued',attempts=0,lease_until=NULL WHERE id=?",receipt.jobId))
        def attempt(): (Boolean,Int,Option[Int]) = {
          val claim=publisher.claim(publisher.knownProfiles,ClaimScope.Owner("a"),300).get
          val switched=try publisher.publishProblems(claim,rows) catch {
            case failure: StorageFailure if failure.state.exists(Set("57014","55P03")) => assert(publisher.holdTransient(claim,Some(IndexingStage.Publication),Deadline.now+recordTry).isInstanceOf[TransientOutcome.Held]); false
          }
          val row=job(db,receipt.jobId); due(db,receipt.jobId); (switched,row.transient,row.range)
        }
        withTrigger(db,"ROW",s"IF NEW.ordinal=$size AND NOT EXISTS(SELECT 1 FROM ch_test_control WHERE kind='fast') THEN PERFORM pg_sleep(2); END IF; RETURN NEW;") {
          assertEquals(attempt(),(false,1,Some(size)))
          // An earlier attempt's staging transaction still holds the job's staging lock: P0 times out on it.
          val held=new java.util.concurrent.CountDownLatch(1); val release=new java.util.concurrent.CountDownLatch(1)
          val leftover=IO.blocking(db.transaction { c => Sql.exec(c,"SELECT pg_advisory_xact_lock_shared(hashtextextended(?,0))",PostgresArchive.stagingLock(first)); held.countDown(); release.await() }).start.unsafeRunSync()
          try { held.await(); assertEquals(attempt(),(false,2,Some(size))) } finally { release.countDown(); leftover.joinWithNever.unsafeRunSync() }
          control(db,"fast",1)
          assertEquals(attempt()._1,true)
        }
        assertEquals(job(db,receipt.jobId).state,"Complete")
      }
    }
  }

  test("A6: the lease stays valid while one publication statement runs up to the publication timeout") {
    CurrentIndexDatabase.withDatabase { (fixture,_,archive) => database(bounded(fixture,4.seconds)) { (db,publisher) =>
      val leases=Worker.Leases(2.seconds,200.millis,Duration.Zero,recordTry,Worker.Leases.production.minimumTry)
      val receipt=archive.ingest("a",Fixtures.snapshot())
      withTrigger(db,"STATEMENT","PERFORM pg_sleep(3.5); RETURN NULL;") {
        val sample=IO.blocking(db.transaction(c => Sql.one(c,"SELECT state,lease_until>clock_timestamp() FROM ch_jobs WHERE id=?",receipt.jobId)(r => (r.getString(1),r.getBoolean(2))).get))
        val samples=new ConcurrentLinkedQueue[(String,Boolean)]
        val sampled=(sample.flatMap(value => IO(samples.add(value))) *> IO.sleep(100.millis)).foreverM
        assert(IO.race(lane(publisher,bounded(fixture,4.seconds),logstage.IzLogger(),leases).once,sampled).unsafeRunSync().left.exists(identity))
        val running=samples.asScala.filter(_._1=="Running").toList
        assert(running.size>=30 && running.forall(_._2),running.toString)
      }
      assertEquals(job(db,receipt.jobId).state,"Complete")
    }}
    assertEquals(IndexingCapacity.publicationStatementTimeout,5.minutes)
  }

  test("control connection: renewals keep the lease while publication statements hold every other connection; one connection is one admission for everything") {
    CurrentIndexDatabase.withDatabase { (fixture,sampling,archive) =>
      // Two connections: the control one for renewals, and one other, which each of the two search-row statements
      // holds in turn for 3.5 s.
      val published=bounded(fixture,4.seconds)
      val config=published.copy(databaseLimits=published.databaseLimits.copy(maxConnections=Database.controlConnections+1,queueTimeout=10.seconds))
      val leases=Worker.Leases(2.seconds,200.millis,Duration.Zero,recordTry,Worker.Leases.production.minimumTry)
      val size=PostgresArchive.searchRowsPerStatement
      database(config) { (db,publisher) =>
        assertEquals(db.publicationPermits,1)
        val receipt=archive.ingest("a",messages(2*size))
        withTrigger(db,"ROW","IF EXISTS(SELECT 1 FROM ch_test_control WHERE kind='slow' AND value=NEW.ordinal::text) THEN PERFORM pg_sleep(3.5); END IF; RETURN NEW;") {
          control(db,"slow",0,size)
          val sample=IO.blocking(sampling.transaction(c => Sql.one(c,"SELECT state,lease_until>clock_timestamp() FROM ch_jobs WHERE id=?",receipt.jobId)(r => (r.getString(1),r.getBoolean(2))).get))
          val samples=new ConcurrentLinkedQueue[(String,Boolean)]
          val sampled=(sample.flatMap(value => IO(samples.add(value))) *> IO.sleep(100.millis)).foreverM
          assert(IO.race(lane(publisher,config,logstage.IzLogger(),leases).once,sampled).unsafeRunSync().left.exists(identity))
          val running=samples.asScala.filter(_._1=="Running").toList
          assert(running.size>=30 && running.forall(_._2),running.toString)
        }
        assertEquals(job(db,receipt.jobId).state,"Complete")
      }
      val one=fixture.copy(databaseLimits=fixture.databaseLimits.copy(maxConnections=1))
      one.validate()
      database(one) { (db,publisher) =>
        assertEquals(db.publicationPermits,1)
        archive.ingest("b",Fixtures.snapshot())
        val claim=publisher.claim(publisher.knownProfiles,ClaimScope.Owner("b"),300).get
        assert(publisher.renew(claim,300))
        assert(publisher.publishProblems(claim,CurrentIndexDatabase.publication(claim,false)))
      }
    }
    assertEquals(Database.controlConnections,1)
  }

  test("down-029 clears the holds and drops the counters; a start migrates again") {
    CurrentIndexDatabase.withDatabase { (config,db,archive) =>
      val receipt=archive.ingest("a",Fixtures.snapshot())
      db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET lease_until=clock_timestamp()+interval '10 minutes',transient_failures=2,transient_range=0,error='database-transient' WHERE id=?",receipt.jobId))
      val name=config.jdbcUrl.drop(config.jdbcUrl.lastIndexOf('/')+1)
      def run(variables: (String,String)*): (Int,List[String]) = {
        val psql=java.nio.file.Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
        val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
        val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGDATABASE"->name)
        val ran=CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1")++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",java.nio.file.Path.of("scripts","down-029-transient-failures.sql").toString),sys.env,connection,CheckChild.limit)
        (ran.exit,ran.out.linesIterator.toList)
      }
      try {
        val (preflightExit,preflight)=run()
        assertEquals((preflightExit,preflight.last),(0,"DOWN029.result|preflight-complete"),preflight.mkString("\n"))
        val printed=preflight.map(_.split('|')).collect { case Array(key,value) => key->value }.toMap
        assertEquals(List("jobs.held","jobs.counted").map(key => printed(s"DOWN029.$key")),List("1","1"))
        val (appliedExit,applied)=run("mode"->"apply","apply_irreversible"->"yes","confirm_database"->name,"expect_plan"->printed("DOWN029.plan"))
        assertEquals((appliedExit,applied.last),(0,"DOWN029.result|applied"),applied.mkString("\n"))
        db.transaction { c =>
          assertEquals(Sql.one(c,"SELECT count(*) FROM information_schema.columns WHERE table_name='ch_jobs' AND column_name IN('transient_failures','transient_range')")(_.getInt(1)),Some(0))
          assertEquals(Sql.one(c,"SELECT lease_until IS NULL FROM ch_jobs WHERE id=?",receipt.jobId)(_.getBoolean(1)),Some(true))
          assertEquals(Sql.one(c,"SELECT count(*) FROM ch_schema_migrations WHERE version=29")(_.getInt(1)),Some(0))
        }
      } finally db.initialize()
      assertEquals(job(db,receipt.jobId).copy(error=None),JobRow("Queued",0,None,None,0,None,None))
    }
  }
}
