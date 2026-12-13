package ponygirls.retrieval.postgres

import java.sql.{Connection,DriverManager}
import java.time.Instant
import java.util.concurrent.{ExecutionException,FutureTask,TimeUnit}
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.query
import scala.concurrent.duration.*
import scala.util.Using

final class DirectAnnPublicationTest extends munit.FunSuite {
  import DirectAnnFixture.{Mixed,Publication,Store,withPredecessor}
  import DirectAnnWritePlant.snapshot
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}

  private val seed=Mixed.publications.head
  private val owner="reader"
  private val service=IndexingService.Manure
  private val policy=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
  private val ns=key(seed.namespace)
  private val id=key(seed.projection.id)
  private val old=seed.copy(projection=seed.projection.copy(owners=Set(owner)))
  private val next=old.copy(projection=old.projection.copy(version="replacement"),vectors=List(List(0d,1d,0d),seed.vectors.head,List(0d,0d,1d)))
  private val tables=List("sources","head_chunks","parked_chunks","accepted","generations","jobs","chunks","mf_ann_entries")

  private def fixture(run: (Store,PostgresRetrieval) => Unit): Unit=withPredecessor { s =>
    val index=new PostgresRetrieval(seed.namespace,Some(seed.binding),service,policy,SemanticScan.Exact)
    s.tx(index.initialize)
    run(s,index)
  }
  private def choice(s: Store,value: IndexingChoice): Unit=s.tx { c =>
    IndexingPreferenceSql.store(c,service,policy).setChoice(owner,value); ()
  }
  private def claim(s: Store,index: PostgresRetrieval,lease: Int): WorkClaim=
    s.tx(c => index.claim(c,lease,Instant.now()).get)
  private def accept(s: Store,index: PostgresRetrieval,work: WorkClaim,p: Publication): Unit=s.tx { c =>
    p.vectors.zipWithIndex.reverseIterator.foreach((v,i) => index.accept(c,work,i,List(v)))
  }
  private def stage(s: Store,index: PostgresRetrieval,p: Publication): WorkClaim = {
    s.tx(c => index.put(c,p.projection))
    val work=claim(s,index,30); accept(s,index,work,p); work
  }
  private def publish(s: Store,index: PostgresRetrieval,p: Publication): (WorkClaim,String) = {
    val work=stage(s,index,p); work -> s.tx(c => index.publish(c,work))
  }
  private def pin(s: Store,index: PostgresRetrieval): String=s.tx { c =>
    index.search(c,query(RetrievalMode.Semantic),Some(seed.vectors.head)).hits.head.generation
  }
  private def state(s: Store)=s.tx(c => snapshot(c,tables*))
  private def physical(s: Store)=s.tx(c => snapshot(c,"chunks","mf_ann_entries"))
  private def parents(s: Store): List[Long]=s.tx(c => rows(c,s"SELECT $EntryId FROM pony_retrieval_chunks ORDER BY ordinal")(_.getLong(1)))
  private def fenceVersion(c: Connection)=one(c,s"SELECT xmin::text,ctid::text FROM ${DirectAnnMutation.FenceTable} WHERE namespace=?",ns)(r => r.getString(1)->r.getString(2))
  private def replayWithoutDml(s: Store,index: PostgresRetrieval,job: WorkClaim): String=s.tx { c =>
    exec(c,"CREATE FUNCTION pg_temp.reject_replay_dml() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION USING ERRCODE='P0001', MESSAGE='replay attempted DML'; END $$")
    RetrievalTables.tables.toList.sorted.foreach { table =>
      exec(c,s"CREATE TRIGGER reject_replay_dml BEFORE INSERT OR UPDATE OR DELETE OR TRUNCATE ON $table FOR EACH STATEMENT EXECUTE FUNCTION pg_temp.reject_replay_dml()")
    }
    val generation=index.publish(c,job)
    c.rollback()
    generation
  }
  private def stale(run: => Any): Unit=assertEquals(intercept[RetrievalError](run).code,"stale-claim")

  test("Exact publication owns ordinal links, replays without a fence write, and replaces held bytes after opt-in") {
    fixture { (s,index) =>
      val (first,generation)=publish(s,index,old)
      assertEquals(pin(s,index),generation)
      def verify(p: Publication,generation: String,job: WorkClaim): Unit=s.tx { c =>
        val actual=rows(c,s"""SELECT ch.ordinal,vector_send(ch.embedding),vector_send(e.embedding),vector_send(a.embedding),
          e.profile,e.space,g.owner_keys[1],j.state,ROW(${LexicalColumns.qualified("h")}) IS NOT DISTINCT FROM ROW(${LexicalColumns.qualified("ch")})
          FROM pony_retrieval_chunks ch JOIN $Entries e ON e.namespace=ch.namespace AND e.id=ch.$EntryId
          JOIN pony_retrieval_generations g ON g.namespace=ch.namespace AND g.id=ch.generation
          JOIN pony_retrieval_jobs j ON j.namespace=ch.namespace AND j.id=?
          JOIN pony_retrieval_accepted a ON a.namespace=j.namespace AND a.job_id=j.id AND a.ordinal=ch.ordinal
          JOIN pony_retrieval_head_chunks h ON h.namespace=ch.namespace AND h.source_id=ch.source_id AND h.ordinal=ch.ordinal
          WHERE ch.namespace=? AND ch.source_id=? AND ch.generation=? ORDER BY ch.ordinal""",job.jobId,ns,id,generation) { r =>
          (r.getInt(1),(2 to 4).map(i => r.getBytes(i).toVector).toList,r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getBoolean(9))
        }
        assertEquals(actual,p.vectors.indices.toList.map(i => (i,List.fill(3)(p.wire(i)),p.binding.id,p.binding.space.id,IndexingPreferenceSql.ownerKey(owner),"Complete",true)))
      }
      verify(old,generation,first)
      val before=state(s); val linked=physical(s); val prior=parents(s); val fence=s.tx(fenceVersion)
      assert(fence.nonEmpty)
      assertEquals(replayWithoutDml(s,index,first),generation)
      assertEquals((state(s),s.tx(fenceVersion)),(before,fence))
      choice(s,IndexingChoice.Disable)
      stale(s.tx(c => index.publish(c,first)))
      s.tx(c => index.put(c,next.projection))
      assertEquals(physical(s),linked)
      assertEquals(s.tx(c => one(c,"SELECT count(*) FROM pony_retrieval_parked_chunks")(_.getInt(1))),Some(next.vectors.size))
      choice(s,IndexingChoice.Enable)
      val job=claim(s,index,30); accept(s,index,job,next)
      val replacement=s.tx(c => index.publish(c,job))
      assertNotEquals(replacement,generation); assertEquals(pin(s,index),replacement)
      verify(next,replacement,job)
      assertEquals(parents(s)(1),prior.head)
      assertEquals(s.tx(c => snapshot(c,"parked_chunks")),List(Nil))
      stale(s.tx(c => index.publish(c,first)))
    }
  }

  private def caught(s: Store,index: PostgresRetrieval,generation: String)(run: Connection => Unit): Unit = {
    val before=state(s)
    s.tx { c => index.setAdmissionEnabled(c,"caller-prefix",true); run(c) }
    assertEquals(state(s),before)
    assertEquals(pin(s,index),generation)
    assertEquals(s.tx(c => one(c,"SELECT 1 FROM pony_retrieval_enabled_accounts WHERE namespace=? AND account=?",ns,bytes("caller-prefix"))(_.getInt(1))),Some(1))
  }

  for(fault<-List("incomplete acceptance","wrong bytes at the digest","missing parked ordinal")) test(s"caught $fault commits only the caller prefix") {
    fixture { (s,index) =>
      val (_,generation)=publish(s,index,old)
      choice(s,IndexingChoice.Disable)
      s.tx(c => index.put(c,next.projection))
      choice(s,IndexingChoice.Enable)
      val job=claim(s,index,30); accept(s,index,job,next)
      s.tx { c =>
        fault match {
          case "incomplete acceptance" => exec(c,"DELETE FROM pony_retrieval_accepted WHERE namespace=? AND job_id=? AND ordinal=0",ns,job.jobId)
          case "wrong bytes at the digest" => exec(c,s"""INSERT INTO $Entries(namespace,profile,space,digest,embedding)
            SELECT namespace,?,?,sha256(vector_send(embedding)),'[1,1,1]'::vector FROM pony_retrieval_accepted
            WHERE namespace=? AND job_id=? AND ordinal=0""",seed.binding.id,seed.binding.space.id,ns,job.jobId)
          case _ => exec(c,"DELETE FROM pony_retrieval_parked_chunks WHERE namespace=? AND source_id=? AND ordinal=0",ns,id)
        }
        ()
      }
      caught(s,index,generation) { c =>
        if(fault=="incomplete acceptance") assertEquals(intercept[RetrievalError](index.publish(c,job)).code,"incomplete-generation")
        else { intercept[IllegalStateException](index.publish(c,job)); () }
      }
    }
  }

  private val bound=10.seconds
  private def open[A](s: Store)(run: Connection => A): A=Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c =>
    c.setAutoCommit(false); s.prepare(c); exec(c,s"SET LOCAL statement_timeout='${bound.toMillis}ms'")
    try run(c) finally c.rollback()
  }
  private def pid(c: Connection): Int=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  private def start[A](run: => A): FutureTask[A] = {
    val task=new FutureTask[A](() => run)
    val thread=new Thread(task,"direct-publication-contender"); thread.setDaemon(true); thread.start(); task
  }
  private def result[A](task: FutureTask[A]): A=try task.get(bound.length,bound.unit) catch { case e: ExecutionException => throw e.getCause }
  private def observe(s: Store,task: FutureTask[?],sql: String,args: Value*): Unit=s.tx { c =>
    val stop=bound.fromNow
    def ready=one(c,sql,args*)(_.getBoolean(1)).get
    var seen=ready
    while(!seen && !task.isDone && stop.hasTimeLeft()) seen=ready
    if(!seen && task.isDone) result(task)
    assert(seen,s"did not observe $sql")
  }
  private def blocked(s: Store,task: FutureTask[?],holder: Int,waiter: Int): Unit=observe(s,task,
    "SELECT ?=ANY(pg_blocking_pids(?)) AND EXISTS (SELECT FROM pg_locks WHERE pid=? AND NOT granted)",holder,waiter,waiter)

  test("after-insert lease loss rolls back the replacement even when the caller commits") {
    fixture { (s,index) =>
      val (_,generation)=publish(s,index,old)
      s.tx(c => index.put(c,next.projection))
      val gate=143219L
      s.tx { c =>
        exec(c,s"CREATE FUNCTION wait_after_chunk() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN PERFORM pg_advisory_xact_lock($gate); RETURN NULL; END $$$$")
        exec(c,"CREATE TRIGGER wait_after_chunk AFTER INSERT ON pony_retrieval_chunks FOR EACH ROW EXECUTE FUNCTION wait_after_chunk()")
      }
      open(s) { holder => open(s) { waiter =>
        val hp=pid(holder); val wp=pid(waiter)
        exec(holder,"SELECT pg_advisory_xact_lock(?)",gate)
        val job=claim(s,index,3); accept(s,index,job,next)
        val before=state(s)
        val task=start {
          index.setAdmissionEnabled(waiter,"caller-prefix",true)
          stale(index.publish(waiter,job)); waiter.commit()
        }
        try {
          blocked(s,task,hp,wp)
          observe(s,task,"SELECT lease_until<clock_timestamp() FROM pony_retrieval_jobs WHERE namespace=? AND id=?",ns,job.jobId)
        } finally holder.commit()
        result(task)
        assertEquals(state(s),before); assertEquals(pin(s,index),generation)
        assertEquals(s.tx(c => one(c,"SELECT 1 FROM pony_retrieval_enabled_accounts WHERE namespace=? AND account=?",ns,bytes("caller-prefix"))(_.getInt(1))),Some(1))
      } }
    }
  }

  test("an identical claim completing while a duplicate waits returns the committed pin without a new row version") {
    fixture { (s,index) =>
      val job=stage(s,index,old)
      val (expected,heldFence,actual)=open(s) { holder => open(s) { waiter =>
        val hp=pid(holder); val wp=pid(waiter)
        val generation=index.publish(holder,job); val fence=fenceVersion(holder)
        val task=start {
          val result=try Right(index.publish(waiter,job)) catch { case e: RetrievalError => Left(e.code) }
          waiter.commit()
          result
        }
        try blocked(s,task,hp,wp) finally holder.commit()
        (generation,fence,result(task))
      } }
      assertEquals(actual,Right(expected))
      assertEquals(s.tx(fenceVersion),heldFence)
      assertEquals(pin(s,index),expected)
    }
  }

  test("completed replay waiting behind a replacement cannot acquire the fence after locking the source") {
    fixture { (s,index) =>
      val (job,_)=publish(s,index,old)
      val (replacement,heldFence)=open(s) { holder => open(s) { waiter =>
        val hp=pid(holder); val wp=pid(waiter)
        index.put(holder,next.projection)
        val fresh=index.claim(holder,30,Instant.now()).get
        next.vectors.zipWithIndex.reverseIterator.foreach((v,i) => index.accept(holder,fresh,i,List(v)))
        val pin=index.publish(holder,fresh); val fence=fenceVersion(holder)
        val task=start { stale(index.publish(waiter,job)); waiter.commit() }
        try blocked(s,task,hp,wp) finally holder.commit()
        result(task)
        pin -> fence
      } }
      assertEquals(s.tx(fenceVersion),heldFence)
      assertEquals(pin(s,index),replacement)
    }
  }
}
