package ponygirls.retrieval.postgres

import java.sql.{Connection,SQLException}
import java.util.UUID
import java.util.concurrent.{CompletableFuture,CountDownLatch,ExecutionException,FutureTask,TimeUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.provenance
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*

final class ManifestCollectorGateTest extends munit.FunSuite {
  import Jdbc.*
  import PostgresBackend.tx

  private val source="source"
  private val other="other"
  private val authority=ManifestAuthority("writer",None)
  private val header=ManifestDescription(Vector.empty,Set.empty,true,false,None)
  private val piece=InputChunk("one","alpha",provenance)
  private val content=StageProgress.append(StageProgress.Empty,piece,None)
  private val waitBound=10.seconds

  private def fresh(): PostgresRetrieval = {
    val index=PostgresRetrieval.manifest(s"collection-${UUID.randomUUID()}",None,CandidatePolicy.candidatesPerLeg,None)
    tx(index.initialize)
    index
  }
  private def in[A](c: Connection,index: PostgresRetrieval)(run: RetrievalUnit => A): A =
    PostgresRetrieval.joint(c,List(index))(j => run(j.view(index)))
  private def unit[A](index: PostgresRetrieval)(run: RetrievalUnit => A): A = tx(c => in(c,index)(run))
  private def create(u: RetrievalUnit,id: String): Incarnation = u.createIncarnation(id,u.incarnation(id))(true)
  private def description(u: RetrievalUnit,id: String,v: String): DescriptionSpec =
    DescriptionSpec(id,u.incarnation(id),DescriptionTarget.Install(v,u.manifestHead(id),Set.empty),v,header,0)
  private def begin(u: RetrievalUnit,id: String,v: String,parent: Option[ManifestPin],draft: DescriptionToken,p: StageProgress): StageToken =
    u.beginStage(StageSpec(id,draft.incarnation,v,u.manifestHead(id),authority,LexicalRule.id,ManifestMode.WordsOnly,p.next,draft,
      Set.empty,None,parent,p.digest,None))(Some(authority))
  private def stage(u: RetrievalUnit,v: String,parent: Option[ManifestPin]): StageToken =
    begin(u,source,v,parent,u.beginDescription(description(u,source,v)),content)
  private def append(u: RetrievalUnit,t: StageToken): StageProgress =
    u.stagePart(t,StagePart.Chunks(0,Vector(piece),Vector(None)))(Some(authority))
  private def install(u: RetrievalUnit,t: StageToken,p: StageProgress): ManifestHead = {
    assert(u.sealStage(t,p,0)(Some(authority)).sealedVersion)
    u.installStage(t)(Some(authority))
    u.manifestHead(t.source).get
  }
  private def prepareRetirement(index: PostgresRetrieval): (StageToken,Incarnation) = {
    val retired=unit(index) { u => create(u,source); stage(u,"old",None) }
    unit(index)(_.purgeManifest(source,retired.incarnation))
    retired -> unit(index)(create(_,source))
  }
  private def retired(c: Connection,t: StageToken): Option[Boolean] =
    one(c,"SELECT retired FROM pony_retrieval_mf_stages WHERE namespace=? AND token=?",key(t.namespace),t.id)(_.getBoolean(1))
  private def collectRetirement(c: Connection,index: PostgresRetrieval,t: StageToken): Unit = {
    assertEquals(retired(c,t),Some(false))
    assertEquals(in(c,index)(_.collectManifest(0L)),ManifestCollection(1L,true,0))
    assertEquals(retired(c,t),Some(true))
  }
  private def pid(c: Connection): Int = one(c,"SELECT pg_backend_pid()")(r => r.getInt(1)).get
  private def result[A](task: FutureTask[A]): A = try task.get(waitBound.toSeconds,TimeUnit.SECONDS)
    catch { case e: ExecutionException => throw e.getCause }
  private def thread[A](name: String,task: FutureTask[A]): Thread = {
    val out=new Thread(task,name)
    out.setDaemon(true)
    out
  }
  private def besideCollector[A](held: Connection => Unit)(write: Connection => A): A = {
    val behind=new CompletableFuture[Int]()
    val writer=new FutureTask[A](() => tx { c => behind.complete(pid(c)); write(c) })
    val writing=thread("manifest-writer",writer)
    try tx { c =>
      held(c)
      val ahead=pid(c)
      writing.start()
      val waitingPid=behind.get(waitBound.toSeconds,TimeUnit.SECONDS)
      val deadline=waitBound.fromNow
      def blocked: Boolean = one(c,"SELECT ?=ANY(pg_blocking_pids(?))",ahead,waitingPid)(_.getBoolean(1)).get
      var waiting=blocked
      while(!waiting && !writer.isDone && deadline.hasTimeLeft()) waiting=blocked
      if(!waiting && writer.isDone) result(writer) // Surface a refusal rather than a missing wait.
      assert(waiting,"the writer must wait for the open collector transaction")
    } catch { case e: Throwable => writer.cancel(true); throw e }
    result(writer)
  }

  test("a new version's description waits for stage retirement and commits") {
    val index=fresh(); val (old,_)=prepareRetirement(index)
    val spec=unit(index)(description(_,source,"new"))
    val draft=besideCollector(collectRetirement(_,index,old))(c => in(c,index)(_.beginDescription(spec)))
    val head=unit(index) { u => install(u,begin(u,source,"new",None,draft,StageProgress.Empty),StageProgress.Empty) }
    assertEquals(head.pin.version,"new")
    assertEquals(unit(index)(_.collectionCheckpoint),1L)
  }

  test("a piece append waits for stage retirement and commits") {
    val index=fresh(); val (old,_)=prepareRetirement(index)
    val t=unit(index)(stage(_,"new",None))
    assertEquals(besideCollector(collectRetirement(_,index,old))(c => in(c,index)(append(_,t))),content)
    val head=unit(index)(install(_,t,content))
    assertEquals(unit(index)(_.manifestPieces(source,head.pin,0,1)).map(_.digest),Vector(StageProgress.pieceDigest(piece,None)))
  }

  test("a purge waits for stage retirement and commits") {
    val index=fresh(); val (old,live)=prepareRetirement(index)
    unit(index) { u => val t=stage(u,"new",None); install(u,t,append(u,t)) }
    besideCollector(collectRetirement(_,index,old))(c => in(c,index)(_.purgeManifest(source,live)))
    assertEquals(unit(index)(_.incarnation(source)),Incarnation(live.epoch+1,false))
    assertEquals(unit(index)(_.manifestHead(source)),None)
  }

  test("a child's writer waits for a retired parent's range unlink and commits") {
    val index=fresh()
    val parent=unit(index) { u => create(u,source); val t=stage(u,"parent",None); t -> install(u,t,append(u,t)) }
    val child=unit(index) { u =>
      val t=stage(u,"child",Some(parent._2.pin))
      val p=u.stagePart(t,StagePart.Carried(0,1,0))(Some(authority))
      install(u,t,p)
    }
    val draft=unit(index)(description(_,source,"next-child"))
    assert(unit(index)(_.collectManifest(0L)).progressed) // Drain the retired parent's description.
    def rangeExists(c: Connection): Boolean = one(c,"SELECT 1 FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=?",
      key(index.namespace),parent._1.id)(_ => true).contains(true)
    val next=besideCollector { c =>
      assert(rangeExists(c))
      assertEquals(in(c,index)(_.collectManifest(1L)),ManifestCollection(2L,true,0))
      assert(!rangeExists(c))
    }(c => in(c,index)(_.beginDescription(draft)))
    val newer=unit(index) { u =>
      val t=begin(u,source,"next-child",Some(child.pin),next,content)
      install(u,t,u.stagePart(t,StagePart.Carried(0,1,0))(Some(authority)))
    }
    assertEquals(unit(index)(_.manifestPieces(source,newer.pin,0,1)).map(_.chunkId),Vector(piece.id))
  }

  test("a collector refuses an open writer without waiting or moving the queue and checkpoint") {
    val index=fresh(); val (old,_)=prepareRetirement(index)
    def queue(c: Connection) = rows(c,"SELECT number,kind,epoch,item FROM pony_retrieval_mf_queue WHERE namespace=? ORDER BY number",
      key(index.namespace))(r => (r.getLong(1),r.getString(2),r.getLong(3),r.getString(4)))
    tx { c => in(c,index) { u =>
      val before=queue(c)
      u.beginDescription(description(u,source,"new"))
      val refused=intercept[StorageFailure](tx { collector =>
        exec(collector,"SET LOCAL lock_timeout='250ms'")
        in(collector,index)(_.collectManifest(0L))
      })
      assertEquals(refused.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(refused.origin,None)
      assertEquals(u.collectionCheckpoint,0L)
      assertEquals(queue(c),before)
      assertEquals(retired(c,old),Some(false))
    }}
    tx(collectRetirement(_,index,old))
  }

  test("two joint units that collect and then write across namespaces refuse both writes without waiting") {
    val left=fresh(); val (oldLeft,_)=prepareRetirement(left)
    val right=fresh(); val (oldRight,_)=prepareRetirement(right)
    val collected=new CountDownLatch(2); val tried=new CountDownLatch(2)
    def rendezvous(latch: CountDownLatch): Unit = {
      latch.countDown()
      assert(latch.await(waitBound.toSeconds,TimeUnit.SECONDS))
    }
    def contender(own: PostgresRetrieval,old: StageToken,other: PostgresRetrieval) = new FutureTask[StorageFailure](() =>
      intercept[StorageFailure](tx { c =>
        exec(c,"SET LOCAL lock_timeout='250ms'")
        PostgresRetrieval.joint(c,List(own,other)) { j =>
          assertEquals(j.view(own).collectManifest(0L),ManifestCollection(1L,true,0))
          assertEquals(retired(c,old),Some(true))
          rendezvous(collected)
          try { val u=j.view(other); u.beginDescription(description(u,source,"other-writer")) }
          finally rendezvous(tried)
        }
      }))
    val a=contender(left,oldLeft,right); val b=contender(right,oldRight,left)
    thread("manifest-left",a).start(); thread("manifest-right",b).start()
    try Vector(result(a),result(b)).foreach { failure =>
      assertEquals(failure.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(failure.origin,None)
    } finally { a.cancel(true); b.cancel(true) }
    tx { c =>
      assertEquals(left.on(c).collectionCheckpoint,0L)
      assertEquals(right.on(c).collectionCheckpoint,0L)
      assertEquals(retired(c,oldLeft),Some(false))
      assertEquals(retired(c,oldRight),Some(false))
    }
  }

  test("the writer's lock timeout rolls back its entire unit beside an open collector") {
    val index=fresh(); val (old,_)=prepareRetirement(index)
    tx { c =>
      collectRetirement(c,index,old)
      val refused=intercept[StorageFailure](tx { writer =>
        exec(writer,"SET LOCAL lock_timeout='250ms'")
        in(writer,index) { u =>
          create(u,other)
          u.beginDescription(description(u,source,"timed-out"))
        }
      })
      assertEquals(refused.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(refused.origin.collect { case sql: SQLException => sql.getSQLState },Some("55P03"))
      assertEquals(index.on(c).incarnation(other),Incarnation.Initial)
      assert(!one(c,"SELECT 1 FROM pony_retrieval_mf_descriptions WHERE namespace=? AND request_key=?",
        key(index.namespace),RetrievalChecks.hash("timed-out"))(_ => true).contains(true))
    }
  }

  test("a joint writer with another source guard and another namespace's rows waits and commits") {
    val index=fresh(); val neighbor=fresh(); val (old,_)=prepareRetirement(index)
    val t=unit(index)(stage(_,"new",None))
    val (leftLife,rightLife,appended)=besideCollector(collectRetirement(_,index,old)) { c =>
      PostgresRetrieval.joint(c,List(index,neighbor)) { j =>
        val left=j.view(index); val right=j.view(neighbor)
        val l=create(left,other); val r=create(right,source)
        (l,r,append(left,t))
      }
    }
    assertEquals(unit(index)(_.incarnation(other)),leftLife)
    assertEquals(unit(neighbor)(_.incarnation(source)),rightLife)
    assertEquals(unit(index)(_.stageStatus(t)).appended,appended)
    assertEquals(appended,content)
  }
}
