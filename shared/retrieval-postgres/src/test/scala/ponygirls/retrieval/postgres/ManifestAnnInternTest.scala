package ponygirls.retrieval.postgres

import java.sql.{Connection,SQLException}
import java.util.UUID
import java.util.concurrent.{ExecutionException,FutureTask,TimeUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.provenance
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*

final class ManifestAnnInternTest extends munit.FunSuite {
  import Jdbc.*
  import PostgresBackend.tx
  import ManifestAnn.{Entries,EntryId}

  private val profile=RetrievalProfile(EmbeddingSpace("ann-write","offline",3,false,"","","cosine"),"test")
  private val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private val auth=Some(ManifestAuthority("ann-write",None))
  private val proof: HeldProof = _ => true
  private val x=Some(List(1.0,0.0,0.0))
  private val signed=Some(List(1.0,-0.0,0.0))
  private val y=Some(List(0.0,1.0,0.0))
  private val z=Some(List(0.0,0.0,1.0))
  private val waitBound=10.seconds

  private def leaf(first: Int,vectors: Option[List[Double]]*): StagePart.Chunks =
    StagePart.Chunks(first,Vector.tabulate(vectors.size)(i => InputChunk(s"chunk-${first+i}","equal text",provenance)),vectors.toVector)
  private def progress(parts: StagePart.Chunks*): StageProgress = parts.foldLeft(StageProgress.Empty) { (p,part) =>
    part.chunks.zip(part.vectors).foldLeft(p) { case (next,(chunk,v)) => StageProgress.append(next,chunk,v) }
  }
  private def prepare(u: RetrievalUnit,source: String,version: String,p: StageProgress,target: ManifestMode,owner: String,
    parent: Option[ManifestPin]): StageSpec = {
    val before=u.incarnation(source)
    val live=if(before.live) before else u.createIncarnation(source,before)(true)
    val expected=u.manifestHead(source)
    val owners=Set(owner)
    val header=ManifestDescription(Vector.empty,owners,true,false,None)
    val draft=u.beginDescription(DescriptionSpec(source,live,DescriptionTarget.Install(version,expected,owners),version,header,0))
    StageSpec(source,live,version,expected,auth.get,LexicalRule.id,target,p.next,draft,owners,Some(owner),parent,p.digest,None)
  }

  private final class Fixture {
    val index=PostgresRetrieval.manifest(s"ann-write-${UUID.randomUUID()}",Some(profile),CandidatePolicy.candidatesPerLeg,None)
    val ns=key(index.namespace)
    tx(index.initialize)
    def in[A](c: Connection)(run: RetrievalUnit => A): A = PostgresRetrieval.joint(c,List(index))(j => run(j.view(index)))
    def work[A](run: RetrievalUnit => A): A = tx(c => in(c)(run))
    def stage(source: String,parts: StagePart.Chunks*): StageToken = work { u =>
      u.beginStage(prepare(u,source,"original",progress(parts*),mode,source,None))(auth)
    }
    def append(u: RetrievalUnit,t: StageToken,part: StagePart.Chunks): StageProgress = u.stagePart(t,part)(auth)
    def write(t: StageToken,part: StagePart.Chunks): StageProgress = work(append(_,t,part))
    def entryIds(c: Connection): List[Long] = rows(c,s"SELECT id FROM $Entries WHERE namespace=? ORDER BY id",ns)(_.getLong(1))
    def entries: List[Long] = tx(entryIds)
    def refs(c: Connection,t: StageToken): List[Option[Long]] = rows(c,s"""SELECT p.$EntryId FROM pony_retrieval_mf_ranges r
      JOIN pony_retrieval_mf_pieces p ON p.namespace=r.namespace AND p.part=r.part AND p.slot>=r.part_first AND p.slot<r.part_first+r.count
      WHERE r.namespace=? AND r.token=? ORDER BY r.first,p.slot""",ns,t.id)(r => Option(r.getObject(1,classOf[java.lang.Long])).map(_.longValue()))
    def refs(t: StageToken): List[Option[Long]] = tx(c => refs(c,t))
    def linkFaults: (Long,Long) = tx(c => one(c,s"""SELECT
      count(*) FILTER (WHERE p.embedding IS NOT NULL AND e.id IS NULL),
      count(*) FILTER (WHERE e.id IS NOT NULL AND vector_send(p.embedding) IS DISTINCT FROM vector_send(e.embedding))
      FROM pony_retrieval_mf_pieces p LEFT JOIN $Entries e ON e.namespace=p.namespace AND e.id=p.$EntryId
      WHERE p.namespace=?""",ns)(r => (r.getLong(1),r.getLong(2))).get)

    def plant(c: Connection,digestOf: String,actual: String): Long = one(c,s"""INSERT INTO $Entries(namespace,profile,space,digest,embedding)
      VALUES(?,?,?,sha256(vector_send(?::vector)),?::vector) RETURNING id""",ns,profile.id,profile.space.id,digestOf,actual)(_.getLong(1)).get

    def publish(source: String,version: String,part: StagePart.Chunks,target: ManifestMode): StageToken = work { u =>
      val t=u.beginStage(prepare(u,source,version,progress(part),target,source,None))(auth)
      val p=append(u,t,part)
      assert(u.sealStage(t,p,0)(auth).sealedVersion)
      u.installStage(t)(auth)
      t
    }
  }
  private def fixture(run: Fixture => Unit): Unit = {
    val f=new Fixture
    run(f)
    assertEquals(f.linkFaults,(0L,0L))
  }

  private def pid(c: Connection): Int = one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
  private def task[A](run: => A): FutureTask[A] = {
    val future=new FutureTask[A](() => run)
    val thread=new Thread(future,"manifest-ann-contender")
    thread.setDaemon(true)
    thread.start()
    future
  }
  private def result[A](a: FutureTask[A]): A = try a.get(waitBound.length,waitBound.unit)
    catch { case e: ExecutionException => throw e.getCause }
  private def observeWait(c: Connection,blocker: Int,waiter: Int,lockType: String,active: FutureTask[?]): Unit = {
    def blocked: Boolean = one(c,"""SELECT ?=ANY(pg_blocking_pids(?)) AND EXISTS (
      SELECT 1 FROM pg_locks WHERE pid=? AND locktype=? AND NOT granted)""",blocker,waiter,waiter,lockType)(_.getBoolean(1)).get
    val deadline=waitBound.fromNow
    var waiting=blocked
    while(!waiting && !active.isDone && deadline.hasTimeLeft()) waiting=blocked
    if(!waiting && active.isDone) result(active)
    assert(waiting,s"session $waiter did not wait for $blocker on $lockType")
  }
  private def conflict(e: StorageFailure): Unit = assertEquals(e.failureClass,StorageFailureClass.ConflictWithWriter)
  private def lockState(e: StorageFailure): Option[String] = e.origin.collect { case sql: SQLException => sql.getSQLState }

  test("byte identity across pieces, leaves, sources and owners; absent vectors and signed zero") {
    fixture { f =>
      val first=leaf(0,x,x,None,signed); val second=leaf(4,x); val other=leaf(0,x)
      val a=f.stage("author-a",first,second); val b=f.stage("author-b",other)
      f.work { u => f.append(u,a,first); f.append(u,a,second) }
      f.write(b,other)
      val refs=f.refs(a)
      assertEquals(refs.size,5)
      assert(refs(0).nonEmpty && refs(3).nonEmpty && refs(0)!=refs(3))
      assertEquals(refs,List(refs(0),refs(0),None,refs(3),refs(0)))
      assertEquals(f.refs(b),List(refs(0)))
      assertEquals(f.entries.toSet,refs.flatten.toSet)
    }
  }

  for(commit <- List(true,false)) test(s"a competing creator waits on uniqueness when its predecessor will ${if(commit) "commit" else "roll back"}") {
    fixture { f =>
      val part=leaf(0,x)
      val a=f.stage("first",part); val b=f.stage("second",part)
      tx { c => tx { d =>
        val predecessor=pid(c); val contender=pid(d)
        f.in(c)(f.append(_,a,part))
        val offered=f.refs(c,a).headOption.flatten
        val next=task(f.in(d)(f.append(_,b,part)))
        try {
          observeWait(c,predecessor,contender,"transactionid",next)
          assert(offered.nonEmpty)
          if(commit) c.commit() else c.rollback()
          assertEquals(result(next),progress(part))
          val won=f.refs(d,b).head
          assert(won.nonEmpty)
          assertEquals(won==offered,commit)
          d.commit()
          if(!commit) {
            assertEquals(f.refs(a),Nil)
            f.write(a,part)
          }
          assertEquals(f.refs(a),List(won))
          assertEquals(f.entries,won.toList)
        } finally next.cancel(true)
      }}
    }
  }

  test("an ordinary writer waits on a collector's namespace gate and sees its committed deletion") {
    fixture { f =>
      val part=leaf(0,x)
      val t=f.stage("after-collector",part)
      val retired=tx(c => f.plant(c,"[1,0,0]","[1,0,0]"))
      tx { c => tx { d =>
        val collector=pid(c); val writer=pid(d)
        assert(ManifestAnn.trySweepGate(c,f.ns))
        val waiting=task(f.in(d)(f.append(_,t,part)))
        try {
          observeWait(c,collector,writer,"advisory",waiting)
          assertEquals(exec(c,s"DELETE FROM $Entries WHERE namespace=? AND id=?",f.ns,retired),1)
          c.commit()
          assertEquals(result(waiting),progress(part))
        } finally waiting.cancel(true)
      }}
      assertEquals(f.entries.size,1)
      assert(!f.entries.contains(retired))
      assertEquals(f.refs(t),f.entries.map(Some(_)))
    }
  }

  for(collector <- List(true,false)) test(s"a configured lock timeout refuses a waiting writer (collector: $collector)") {
    fixture { f =>
      val part=leaf(0,x)
      val a=f.stage("holder",part); val b=f.stage("waiting",part)
      tx { c =>
        if(collector) assert(ManifestAnn.trySweepGate(c,f.ns)) else f.in(c)(f.append(_,a,part))
        val failure=intercept[StorageFailure](tx { d =>
          exec(d,"SET LOCAL lock_timeout='250ms'")
          f.in(d)(f.append(_,b,part))
        })
        conflict(failure)
        assertEquals(lockState(failure),Some("55P03"))
        assertEquals(f.refs(b),Nil)
      }
      assertEquals(f.write(b,part),progress(part))
      assertEquals(f.refs(b),f.entries.map(Some(_)))
    }
  }

  test("a planted digest collision aborts the unit, including its earlier append") {
    fixture { f =>
      val first=leaf(0,y); val second=leaf(1,z,x)
      val t=f.stage("collision",first,second)
      val impostor=tx(c => f.plant(c,"[1,0,0]","[-1,0,0]"))
      val failure=intercept[IllegalStateException] { f.work { u => f.append(u,t,first); f.append(u,t,second) } }
      assert(failure.getMessage.contains("ANN entry"))
      assertEquals(f.entries,List(impostor))
      assertEquals(f.refs(t),Nil)
      assertEquals(f.write(t,first),progress(first))
    }
  }

  test("opposite second appends abort one caller unit, which can repeat from its first page") {
    fixture { f =>
      val ax=leaf(0,x); val ay=leaf(1,y); val by=leaf(0,y); val bx=leaf(1,x)
      val a=f.stage("xy",ax,ay); val b=f.stage("yx",by,bx)
      var left: FutureTask[Either[StorageFailure,StageProgress]] = null
      def outcome(run: => StageProgress): Either[StorageFailure,StageProgress] =
        try Right(run) catch { case e: StorageFailure => Left(e) }
      try {
        val right=outcome(tx { c =>
          exec(c,"SET LOCAL lock_timeout='10s'")
          val rightPid=pid(c)
          val ready=new java.util.concurrent.CompletableFuture[Int]()
          f.in(c) { u =>
            f.append(u,b,by)
            left=task(outcome(tx { d =>
              exec(d,"SET LOCAL lock_timeout='10s'")
              val leftPid=pid(d)
              f.in(d) { v => f.append(v,a,ax); ready.complete(leftPid); f.append(v,a,ay) }
            }))
            observeWait(c,rightPid,ready.get(waitBound.length,waitBound.unit),"transactionid",left)
            f.append(u,b,bx)
          }
        })
        val attempts=Vector((a,ax,ay,result(left)),(b,by,bx,right))
        val losers=attempts.collect { case (t,first,second,Left(e)) =>
          conflict(e)
          assert(lockState(e).exists(Set("40P01","55P03")))
          assertEquals(f.refs(t),Nil)
          (t,first,second)
        }
        assertEquals(losers.size,1)
        val (t,first,second)=losers.head
        assertEquals(f.work { u => f.append(u,t,first); f.append(u,t,second) },progress(first,second))
        val refs=f.refs(a)
        assertEquals(refs.size,2)
        assertEquals(f.refs(b),refs.reverse)
        assertEquals(f.entries.size,2)
      } finally if(left!=null) left.cancel(true)
    }
  }

  for(branch <- List("live entry","busy namespace","idle namespace")) test(s"append after a source unlink: $branch") {
    fixture { f =>
      val existing=leaf(0,x); val missing=leaf(0,y); val words=leaf(0,None)
      val old=f.publish("retired","old",words,ManifestMode.WordsOnly)
      f.publish("retired","latest",words,ManifestMode.WordsOnly)
      f.work(u => assert(u.collectManifest(u.collectionCheckpoint).progressed)) // Retired description goes first.
      val holding=f.stage("holding",existing)
      f.write(holding,existing)
      val existingId=f.refs(holding).head
      val pending=f.stage("pending",if(branch=="live entry") existing else missing)
      def afterUnlink(u: RetrievalUnit,c: Connection): StageProgress = {
        assertEquals(u.collectManifest(u.collectionCheckpoint).reclaimedParts,1)
        assertEquals(f.refs(c,old),Nil)
        f.append(u,pending,if(branch=="live entry") existing else missing)
      }
      if(branch=="idle namespace") {
        tx(c => f.in(c)(afterUnlink(_,c)))
        assertEquals(f.entries.size,2)
      } else tx { held =>
        val creating=if(branch=="busy namespace") missing else leaf(0,z)
        val writer=f.stage("writer",creating); f.in(held)(f.append(_,writer,creating))
        if(branch=="live entry") {
          tx(c => f.in(c)(afterUnlink(_,c)))
          assertEquals(f.refs(pending),List(existingId))
        } else {
          val before=f.work(_.collectionCheckpoint)
          val failure=intercept[StorageFailure](tx { c =>
            exec(c,"SET LOCAL lock_timeout='250ms'")
            f.in(c)(afterUnlink(_,c))
          })
          conflict(failure)
          assertEquals(failure.origin,None) // A PostgreSQL lock timeout is not the immediate refusal.
          assertEquals(f.refs(pending),Nil)
          assertEquals(f.work(_.collectionCheckpoint),before)
        }
      }
    }
  }

  for(words <- List(true,false)) test(s"fresh restore uses the held vector binding (words-only target: $words)") {
    fixture { f =>
      val heldProfile=profile.copy(policy="held-policy")
      val heldMode: ManifestMode.Vectors = ManifestMode.Vectors(heldProfile,ManifestVectorForm.Float32)
      val data=Vector(RestorePiece(leaf(0,signed).chunks.head,HeldOrdinal.Legacy(Some(3)),signed))
      val p=data.foldLeft(StageProgress.Empty)(HeldProgress.append)
      val t=f.work { u =>
        val spec=prepare(u,"restore","restored",p,if(words) ManifestMode.WordsOnly else heldMode,"owner",None)
        u.beginRestore(RestoreSpec(spec,HeldPublication("legacy","original",Incarnation(1,true),ManifestPin("old","export"),
          spec.owners,spec.admissionOwner,LexicalRule.id,heldMode,p.next,p.digest),"checkpoint"))(auth,proof)
      }
      assertEquals(f.work(_.restorePart(t,RestorePart.Chunks(0,data))(auth,proof)),p)
      val bindings=tx(c => rows(c,s"SELECT profile,space FROM $Entries WHERE namespace=?",f.ns)(r => (r.getString(1),r.getString(2))))
      assertEquals(bindings,List((heldProfile.id,heldProfile.space.id)))
      assertEquals(f.refs(t.stage),f.entries.map(Some(_)))
    }
  }

  test("carry keeps the origin's ANN reference, without inserting a new entry or piece") {
    fixture { f =>
      val part=leaf(0,x)
      val p=progress(part)
      val origin=f.publish("carry","original",part,mode)
      val before=f.refs(origin)
      val entries=f.entries
      assertEquals(entries.size,1)
      val child=f.work { u =>
        val parent=u.manifestHead(origin.source).map(_.pin)
        val t=u.beginStage(prepare(u,origin.source,"child",p,mode,origin.source,parent))(auth)
        assertEquals(u.stagePart(t,StagePart.Carried(0,p.next,0))(auth),p)
        t
      }
      assertEquals(f.entries,entries)
      assertEquals(f.refs(child),before)
      assertEquals(tx(c => one(c,"SELECT count(*) FROM pony_retrieval_mf_pieces WHERE namespace=?",f.ns)(_.getLong(1)).get),1L)
    }
  }
}
