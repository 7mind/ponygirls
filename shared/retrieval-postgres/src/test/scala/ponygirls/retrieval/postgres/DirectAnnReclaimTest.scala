package ponygirls.retrieval.postgres

import java.sql.{Connection,DriverManager,SQLException}
import java.util.concurrent.{ExecutionException,FutureTask,TimeUnit}
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.util.Using

final class DirectAnnReclaimTest extends munit.FunSuite {
  import DirectAnnFixture.*
  import DirectAnnWritePlant.*
  import Jdbc.*
  import ManifestAnn.{Entries,EntryId}

  private def erase(c: Connection,index: PostgresRetrieval,source: String,purge: Boolean): Unit =
    if(purge) index.purge(c,source) else index.remove(c,source)
  private def change(c: Connection,j: Job,publish: Boolean): Unit =
    if(publish) { j.uncontrolled.publish(c,j.claim); () } else j.uncontrolled.purge(c,j.claim.sourceId)
  private def entries(c: Connection)=rows(c,s"SELECT namespace,id FROM $Entries")(r => r.getString(1)->r.getLong(2)).toSet
  private def chunks(c: Connection)=rows(c,s"SELECT namespace,id,source_id,generation,$EntryId FROM pony_retrieval_chunks") { r =>
    (r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5))
  }.toSet
  test("remove and source-or-generation purge reclaim only the named, physically unreferenced parents") {
    withLinked { s =>
      val index=s.reader(Mixed.namespace,Mixed.profile,SemanticScan.Exact)
      val ns=key(Mixed.namespace); val src=key("serving"); val gen=Mixed.publications.head.pin
      // Simulate cross-kind physical retention, not a second legal writer of this namespace.
      val held=s.tx { c =>
        val id=one(c,s"SELECT $EntryId FROM pony_retrieval_chunks WHERE namespace=? AND source_id=? AND ordinal=2",ns,src)(_.getLong(1)).get
        exec(c,"INSERT INTO pony_retrieval_mf_parts VALUES(?,'held',1,'digest')",ns)
        exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(namespace,part,slot,chunk_id,body,provenance,embedding,offered,${LexicalColumns.names.tail.mkString(",")},$EntryId)
          SELECT namespace,'held',0,chunk_id,body,provenance,embedding,body,${LexicalColumns.names.tail.mkString(",")},$EntryId FROM pony_retrieval_chunks
          WHERE namespace=? AND source_id=? AND ordinal=2""",ns,src)
        exec(c,"UPDATE pony_retrieval_chunks SET source_id=? WHERE namespace=? AND source_id=? AND ordinal=2",key("foreign"),ns,src)
        exec(c,s"INSERT INTO $Entries(namespace,profile,space,digest,embedding) VALUES(?,'spare','spare','x','[1]')",ns)
        ns->id
      }
      // Exercise the reverse direction while the Direct chunk still physically holds the parent.
      s.tx { c =>
        exec(c,"DELETE FROM pony_retrieval_mf_parts WHERE namespace=? AND part='held'",ns)
        val before=entries(c)
        assert(ManifestAnnCollection.sweepIfAvailable(c,ns,s"{${held._2}}"))
        assertEquals(entries(c),before)
        c.rollback()
      }
      var physical=s.tx(chunks); var parents=s.tx(entries)
      def change(id: String,purge: Boolean,generation: String): Unit = {
        val deleted=physical.filter(r => r._1==ns && (r._3==key(id) || (purge && r._4==generation)))
        physical--=deleted
        def refs(xs: Set[(String,String,String,String,Long)])=xs.map(r => r._1->r._5)
        parents--=(refs(deleted)--refs(physical)-held)
        s.tx(c => erase(c,index,id,purge))
        assertEquals(s.tx(chunks),physical); assertEquals(s.tx(entries),parents)
      }
      s.tx { c => erase(c,index,"serving",true); c.rollback() }
      assertEquals(s.tx(chunks),physical); assertEquals(s.tx(entries),parents)
      change("serving",false,gen); change("serving",true,gen); change("serving",true,gen)
      change("unknown",true,"absent"); change("detached",true,Mixed.publications.find(_.projection.id=="detached").get.pin)
      change("hidden",false,"")
      // A caller can issue several erases before commit. No stale named keys cross operations.
      val batch=List("retired","absent","retired","incompatible")
      val gone=physical.filter(r => r._1==ns && batch.map(key).contains(r._3))
      s.tx(c => index.purgeAll(c,batch))
      assertEquals(s.tx(chunks),physical--gone)
      assertEquals(s.tx(entries),parents--gone.map(r => ns->r._5))
    }
  }
  test("a purge batch preserves input error order, while misses do not create or rewrite a fence") {
    empty { s =>
      val p=Mixed.publications.head
      val index=s.reader(p.namespace,p.binding,SemanticScan.Exact)
      val ns=key(p.namespace); val invalid="\ud800"
      def fence=s.tx(c => one(c,s"SELECT xmin::text,ctid::text FROM ${DirectAnnMutation.FenceTable} WHERE namespace=?",ns)(r => r.getString(1)->r.getString(2)))
      s.tx { c => index.purgeAll(c,Nil); index.remove(c,"absent"); index.purgeAll(c,List("absent","absent")) }
      assertEquals(fence,None)
      val job=s.tx(c => stage(c,p)); s.tx(c => job.uncontrolled.publish(c,job.claim))
      s.tx { c =>
        assertEquals(intercept[RetrievalError](index.purgeAll(c,List("absent",p.projection.id,invalid))).code,"invalid")
      }
      assertRefs(s,ns,Set.empty)
      val last=fence
      assert(last.nonEmpty)
      s.tx(c => index.purgeAll(c,List(p.projection.id,"absent")))
      assertEquals(fence,last)
      s.tx(c => index.put(c,p.projection))
      assertEquals(intercept[RetrievalError](s.tx(c => index.publish(c,job.claim))).code,"stale-claim")
      assertRefs(s,ns,Set.empty)
      val restored=s.tx(c => index.claim(c,30,java.time.Instant.now())).get
      assertNotEquals(restored.jobId,job.claim.jobId)
      s.tx(c => exec(c,"UPDATE pony_retrieval_lex_rules SET ready=false WHERE namespace=?",ns))
      assertEquals(intercept[RetrievalError](s.tx(c => index.purgeAll(c,List("absent",invalid)))).code,"config")
      assertEquals(fence,last)
    }
  }
  test("two legal layouts in distinct namespaces intern identical bytes independently") {
    empty { s =>
      val p=Mixed.publications.head
      val j=s.tx(c => stage(c,p)); s.tx(c => j.replace(c))
      val other="manifest-other"; val index=PostgresRetrieval.manifest(other,Some(p.binding),CandidatePolicy.candidatesPerLeg,None)
      val owner=Set("witness"); val auth=Some(ManifestAuthority("held",None)); val chunk=p.projection.chunks.head; val vector=Some(p.vectors.head)
      s.tx { c => PostgresRetrieval.joint(c,List(index)) { group =>
        val u=group.view(index); val id=p.projection.id; val life=u.createIncarnation(id,u.incarnation(id))(true)
        val header=ManifestDescription(Vector.empty,Set.empty,true,false,None); val version=p.projection.version
        val desc=u.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(version,None,owner),version,header,0))
        val end=StageProgress.append(StageProgress.Empty,chunk,vector)
        val token=u.beginStage(StageSpec(id,life,version,None,auth.get,ponygirls.retrieval.lexical.LexicalRule.id,
          ManifestMode.Vectors(p.binding,ManifestVectorForm.Float32),1,desc,owner,None,None,end.digest,None))(auth)
        u.stagePart(token,StagePart.Chunks(0,Vector(chunk),Vector(vector)))(auth)
      } }
      val parents=s.tx(c => rows(c,s"SELECT namespace,id,vector_send(embedding) FROM $Entries WHERE digest=sha256(vector_send(?::vector))",
        VectorText(p.vectors.head.mkString("[",",","]")))(r => (r.getString(1),r.getLong(2),r.getBytes(3).toVector)))
      assertEquals(parents.map(r => r._1 -> r._3).sortBy(_._1),List(j.ns -> p.wire(0),key(other)->p.wire(0)).sortBy(_._1))
      assertEquals(parents.map(_._2).distinct.size,2)
      s.tx(c => erase(c,j.uncontrolled,j.claim.sourceId,true)); assertEquals(s.tx(entries),parents.filter(_._1==key(other)).map(r => r._1->r._2).toSet)
    }
  }
  test("the restrictive link refuses null, a foreign namespace and parent deletion without disturbing either side") {
    withLinked { s =>
      val ns=key(Mixed.namespace); val other=key(Mixed.other); val old=s.tx(chunks); val parents=s.tx(entries)
      val row=old.find(_._1==ns).get; val foreign=old.find(_._1==other).get
      def state(f: Connection => Int)=intercept[SQLException](s.tx(f)).getSQLState
      assertEquals(state(c => exec(c,s"UPDATE pony_retrieval_chunks SET $EntryId=NULL WHERE namespace=? AND id=?",ns,row._2)),"23502")
      assertEquals(state(c => exec(c,s"UPDATE pony_retrieval_chunks SET $EntryId=? WHERE namespace=? AND id=?",foreign._5,ns,row._2)),"23503")
      assertEquals(state(c => exec(c,s"DELETE FROM $Entries WHERE namespace=? AND id=?",ns,row._5)),"23001")
      assertEquals(s.tx(chunks),old); assertEquals(s.tx(entries),parents)
    }
  }

  private val bound=10.seconds
  private def open[A](s: Store,isolation: Int)(body: Connection => A): A=Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { c =>
    c.setTransactionIsolation(isolation); c.setAutoCommit(false); s.prepare(c); exec(c,s"SET LOCAL statement_timeout='${bound.toMillis}ms'")
    try body(c) finally c.rollback()
  }
  private val rc=Connection.TRANSACTION_READ_COMMITTED
  private val rr=Connection.TRANSACTION_REPEATABLE_READ
  private val ss=Connection.TRANSACTION_SERIALIZABLE
  private def pid(c: Connection)=one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  private def start[A](body: => A): FutureTask[A] = {
    val work=new FutureTask[A](() => body); val thread=new Thread(work,"direct-entry-waiter"); thread.setDaemon(true); thread.start(); work
  }
  private def result[A](work: FutureTask[A]): A=try work.get(bound.toMillis,TimeUnit.MILLISECONDS) catch { case e: ExecutionException => throw e.getCause }
  private def edge(s: Store,holder: Int,waiter: Int,work: FutureTask[?]): Unit=s.tx { observer =>
    val deadline=bound.fromNow
    def blocked=one(observer,"SELECT ?=ANY(pg_blocking_pids(?)) AND EXISTS(SELECT FROM pg_locks WHERE pid=? AND NOT granted)",holder,waiter,waiter)(_.getBoolean(1)).get
    var seen=blocked; while(!seen && !work.isDone && deadline.hasTimeLeft()) seen=blocked
    if(!seen && work.isDone) result(work)
    assert(seen,s"backend $waiter did not block on $holder")
  }
  private def lock(c: Connection,j: Job): Unit={
    j.uncontrolled.requireCurrent(c,j.claim)
  }
  private def stagePair(s: Store,namespace: String): List[Job]=List("A","B").map { id =>
    val p=Mixed.publications.head
    s.tx(c => stage(c,p.copy(namespace=namespace,vectors=p.vectors.take(1),projection=p.projection.copy(id=id,chunks=p.projection.chunks.take(1)))))
  }
  private def refs(s: Store,ns: String)=s.tx(c => (chunks(c).filter(_._1==ns).map(r => r._3->r._5),entries(c).filter(_._1==ns).map(_._2)))
  private def assertRefs(s: Store,ns: String,sources: Set[String]): Unit = {
    val (links,ids)=refs(s,ns); assertEquals(links.map(_._1),sources); assertEquals(ids,links.map(_._2)); assertEquals(ids.size,if(sources.isEmpty) 0 else 1)
  }
  for((isolation,name)<-List(rc->"read committed",rr->"repeatable read",ss->"serializable"); (publishA,publishB)<-List(true->true,false->true,true->false,false->false);
      commit<-List(false,true)) test(s"$name: ${if(publishA) "publish" else "purge"} then ${if(publishB) "publish" else "purge"}, holder commit=$commit") {
    empty { s =>
      val jobs=stagePair(s,"contended"); val a=jobs.head; val b=jobs.last
      val initial=jobs.zip(List(publishA,publishB)).collect { case (j,false) => s.tx(c => j.replace(c)); j.source }.toSet
      val bCommitted=open(s,isolation) { h => open(s,isolation) { w =>
        val hp=pid(h); val wp=pid(w); exec(w,"SELECT pg_current_snapshot()") // Fix the snapshot before either mutation.
        change(h,a,publishA)
        val work=start { try { change(w,b,publishB); w.commit(); true } catch {
          case e: SQLException if isolation!=rc && e.getSQLState=="40001" => w.rollback(); false
        } }
        try edge(s,hp,wp,work) finally { if(commit) h.commit() else h.rollback() }
        result(work)
      } }
      def after(before: Set[String],j: Job,pub: Boolean)=if(pub) before+j.source else before-j.source
      val first=if(commit) after(initial,a,publishA) else initial
      assertRefs(s,a.ns,if(bCommitted) after(first,b,publishB) else first)
    }
  }
  test("repeatable-read publisher after committed last-reference purge: scan parents against the accepted ordinal") {
    empty { s =>
      val seed=Mixed.publications.head
      def job(id: String,n: Int): Job = {
        val vectors=List.tabulate(n)(i => List(1d,i.toDouble,0d))
        val heads=List.tabulate(n)(i => seed.projection.chunks.head.copy(id=s"piece-$i"))
        s.tx(c => stage(c,seed.copy(namespace="stale-reresolution",vectors=vectors,projection=seed.projection.copy(id=id,chunks=heads))))
      }
      val a=job("purged",256); val b=job("incoming",1)
      s.tx { c =>
        a.replace(c)
        List(Entries,"pony_retrieval_accepted","pony_retrieval_head_chunks").foreach(t => exec(c,s"ANALYZE $t"))
      }
      val committed=open(s,rr) { w =>
        exec(w,"SELECT pg_current_snapshot()") // A still holds the only reference to B's vector.
        s.tx(h => change(h,a,false))
        exec(w,"SET LOCAL enable_nestloop=off"); exec(w,"SET LOCAL enable_mergejoin=off"); exec(w,"SET LOCAL jit=off")
        try { change(w,b,true); w.commit(); true } catch {
          case e: SQLException if e.getSQLState=="40001" => w.rollback(); false
        }
      }
      assert(!committed)
      assertRefs(s,b.ns,Set.empty[String])
    }
  }
  test("competing deletions through different arms of the purge predicate cannot recreate a detached parent") {
    empty { s =>
      val jobs=stagePair(s,"two-arms"); val a=jobs.head; val b=jobs.last
      s.tx { c => a.replace(c); exec(c,"UPDATE pony_retrieval_chunks SET source_id=? WHERE namespace=? AND generation=?",b.source,a.ns,a.fresh.generation) }
      open(s,rc) { h => open(s,rc) { w =>
        val hp=pid(h); val wp=pid(w); b.uncontrolled.remove(h,b.claim.sourceId)
        val work=start { change(w,a,false); w.commit() }
        try edge(s,hp,wp,work) finally h.commit()
        result(work)
      } }
      assertRefs(s,a.ns,Set.empty)
    }
  }
  test("lock deadline at the namespace fence leaves only the holder's publication") {
    empty { s =>
      val jobs=stagePair(s,"role-timeout"); val a=jobs.head; val b=jobs.last
      open(s,rc) { h => open(s,rc) { w =>
        val hp=pid(h); val wp=pid(w); change(h,a,true)
        exec(w,"SET LOCAL lock_timeout='2s'")
        val work=start { val e=intercept[SQLException](change(w,b,true)); w.rollback(); e.getSQLState }
        edge(s,hp,wp,work); assertEquals(result(work),"55P03"); h.commit()
      } }
      assertRefs(s,a.ns,Set(a.source))
    }
  }
  test("opposite source and serializer acquisition reports a deadlock, with exactly the survivor's links") {
    empty { s =>
      val jobs=stagePair(s,"cycle"); val a=jobs.head; val b=jobs.last
      open(s,rc) { h => open(s,rc) { w =>
        val hp=pid(h); val wp=pid(w); lock(w,b); change(h,a,true)
        def finish(c: Connection)(op: => Unit): Boolean=try { op; c.commit(); true } catch {
          case e: SQLException if e.getSQLState=="40P01" => c.rollback(); false
        }
        val waiter=start(finish(w)(change(w,b,true)))
        edge(s,hp,wp,waiter); val holder=finish(h)(lock(h,b)); val other=result(waiter)
        assert(holder!=other); assertRefs(s,a.ns,Set(if(holder) a.source else b.source))
      } }
    }
  }
  for(directFirst<-List(true,false);commit<-List(true,false)) test(s"first layout binding: direct first=$directFirst, commit=$commit") {
    empty { s =>
      val ns="unbound"; val p=Mixed.publications.head
      val direct=s.reader(ns,p.binding,SemanticScan.Exact); val manifest=PostgresRetrieval.manifest(ns,None,CandidatePolicy.candidatesPerLeg,None)
      def bind(c: Connection,d: Boolean): Unit = if(d) direct.put(c,p.projection) else { manifest.on(c).createIncarnation("other",Incarnation.Initial)(true); () }
      open(s,rc) { h => open(s,rc) { w =>
        val hp=pid(h); val wp=pid(w); bind(h,directFirst)
        val waiter=start { try { bind(w,!directFirst); w.commit(); None } catch { case e: RetrievalError => w.rollback(); Some(e.code) } }
        try edge(s,hp,wp,waiter) finally { if(commit) h.commit() else h.rollback() }
        assertEquals(result(waiter),Option.when(commit)("config"))
      } }
      val directWon=directFirst==commit
      assertEquals(s.tx(c => rows(c,"SELECT id FROM pony_retrieval_sources WHERE namespace=?",key(ns))(_.getString(1))),if(directWon) List(key(p.projection.id)) else Nil)
      assertEquals(s.tx(c => one(c,"SELECT count(*) FROM pony_retrieval_mf_lives WHERE namespace=?",key(ns))(_.getInt(1)).get),if(directWon) 0 else 1)
    }
  }
}
