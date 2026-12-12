package ponygirls.retrieval.postgres

import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.{Connection,DriverManager,PreparedStatement,ResultSet,SQLException}
import java.util.UUID
import java.util.concurrent.{CompletableFuture,CountDownLatch,ExecutionException,FutureTask,TimeUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.provenance
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*
import scala.util.Using
import scala.util.control.NonFatal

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
  private def await(latch: CountDownLatch): Unit = assert(latch.await(waitBound.toSeconds,TimeUnit.SECONDS))
  private def observeWait(c: Connection,behind: CompletableFuture[Int],writer: FutureTask[?]): Unit =
    observeWait(c,behind,writer,() => false)
  private def observeWait(c: Connection,behind: CompletableFuture[Int],writer: FutureTask[?],earlyRefusal: () => Boolean): Unit = {
    val ahead=pid(c)
    val waiter=behind.get(waitBound.toSeconds,TimeUnit.SECONDS)
    val deadline=waitBound.fromNow
    def blocked: Boolean = one(c,"SELECT ?=ANY(pg_blocking_pids(?))",ahead,waiter)(_.getBoolean(1)).get
    var waiting=blocked
    while(!waiting && !earlyRefusal() && !writer.isDone && deadline.hasTimeLeft()) waiting=blocked
    assert(!earlyRefusal(),"the first encounter with the collector returned a refusal before waiting")
    if(!waiting && writer.isDone) result(writer) // Surface a refusal rather than a missing wait.
    assert(waiting,"the writer must wait for the open collector transaction")
  }
  private def besideCollector[A](held: Connection => Unit)(write: Connection => A): A = {
    val behind=new CompletableFuture[Int]()
    val writer=new FutureTask[A](() => tx { c => behind.complete(pid(c)); write(c) })
    val writing=thread("manifest-writer",writer)
    try tx { c =>
      held(c)
      writing.start()
      observeWait(c,behind,writer)
    } catch { case e: Throwable => writer.cancel(true); throw e }
    result(writer)
  }

  // Yield after the server decided a false guard result, before the call handles that result.
  private def afterRefusal(c: Connection)(run: => Unit): Connection = {
    def tap[A <: AnyRef](api: Class[A],value: A)(after: (String,AnyRef) => AnyRef): A =
      api.cast(Proxy.newProxyInstance(api.getClassLoader,Array(api),(_,m,args) => {
        val out=try m.invoke(value,Option(args).getOrElse(Array.empty[Object])*)
          catch { case e: InvocationTargetException => throw e.getCause }
        after(m.getName,out)
      }))
    tap(classOf[Connection],c) { (call,out) =>
      if(call!="prepareStatement") out
      else tap(classOf[PreparedStatement],out.asInstanceOf[PreparedStatement]) { (call,out) =>
        if(call!="executeQuery") out
        else tap(classOf[ResultSet],out.asInstanceOf[ResultSet]) { (call,out) =>
          if(call=="getBoolean" && out==java.lang.Boolean.FALSE) run
          out
        }
      }
    }
  }
  private def conflict(failure: StorageFailure): Unit = {
    assertEquals(failure.failureClass,StorageFailureClass.ConflictWithWriter)
    assertEquals(failure.origin,None)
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

  test("a writer remains refused when the ordinary holder commits after the server decides") {
    val index=fresh(); val (old,_)=prepareRetirement(index)
    val denied=unit(index)(description(_,source,"denied"))
    tx { first =>
      in(first,index)(u => u.beginDescription(description(u,source,"first")))
      tx { second =>
        var released=false
        val paused=afterRefusal(second) { first.commit(); released=true }
        conflict(intercept[StorageFailure](in(paused,index)(_.beginDescription(denied))))
        assert(released)
        tx(collectRetirement(_,index,old)) // The refused caller is still open, but its gate was rolled back.
      }
    }
    assert(!tx(c => one(c,"SELECT 1 FROM pony_retrieval_mf_descriptions WHERE namespace=? AND request_key=?",
      key(index.namespace),RetrievalChecks.hash(denied.request))(_ => true).contains(true)))
  }

  test("two queued writers decide while the winning transaction is still open") {
    val index=fresh(); val (old,_)=prepareRetirement(index)
    def descriptions(c: Connection): List[String] = rows(c,"""SELECT request_key FROM pony_retrieval_mf_descriptions
      WHERE namespace=? AND epoch=(SELECT epoch FROM pony_retrieval_mf_lives WHERE namespace=? AND source_id=?)""",
      key(index.namespace),key(index.namespace),key(source))(_.getString(1))
    Using.Manager { use =>
      def open(): Connection = {
        val c=use(DriverManager.getConnection(PostgresBackend.url,"postgres",""))
        c.setAutoCommit(false)
        c
      }
      val collector=open(); val left=open(); val right=open()
      val collectorPid=pid(collector); val leftPid=pid(left); val rightPid=pid(right)
      type Decision = Either[StorageFailure,DescriptionToken]
      def contender(c: Connection,version: String): FutureTask[Decision] = {
        val spec=description(index.on(c),source,version)
        new FutureTask[Decision](() =>
          try Right(in(c,index)(_.beginDescription(spec)))
          catch { case e: StorageFailure => Left(e) })
      }
      val l=contender(left,"queued-left"); val r=contender(right,"queued-right")
      val lt=thread("manifest-queued-left",l); val rt=thread("manifest-queued-right",r)
      val trace=new ManifestStatementFixture.Counter
      try {
        collectRetirement(collector,index,old)
        val winner=try {
          val (outcomes,completed)=trace.observe(Set(lt,rt)) {
            lt.start(); rt.start()
            observeWait(collector,CompletableFuture.completedFuture(leftPid),l)
            observeWait(collector,CompletableFuture.completedFuture(rightPid),r)
            collector.commit()
            Vector((left,lt,result(l)),(right,rt,result(r)))
          }
          val successes=outcomes.collect { case (c,_,Right(draft)) => c -> draft }
          assertEquals(successes.size,1)
          val refused=outcomes.collect { case (_,t,Left(failure)) => conflict(failure); completed(t) }
          val ordinary=tx { c =>
            val spec=description(index.on(c),source,"ordinary-refusal")
            trace.call("beginDescription") {
              conflict(intercept[StorageFailure](in(c,index)(_.beginDescription(spec))))
            }
            trace.take().head._2
          }
          assertEquals(refused,Vector(ordinary))
          assertEquals(tx(descriptions),Nil)
          successes.head
        } catch { case NonFatal(e) =>
          val activity=tx(c => rows(c,"""SELECT pid,state,wait_event_type,wait_event,pg_blocking_pids(pid)::text FROM pg_stat_activity
            WHERE pid IN (?,?,?) ORDER BY pid""",collectorPid,leftPid,rightPid)(r => (r.getInt(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5))))
          throw new IllegalStateException(s"collector and queued writers at decision: $activity",e)
        }
        winner._1.commit()
        (if(winner._1 eq left) right else left).rollback()
        assertEquals(tx(descriptions),List(RetrievalChecks.hash(winner._2.request)))
        assert(unit(index)(_.collectManifest(1L)).progressed) // Drain the retired stage's description.
        assert(unit(index)(_.collectManifest(2L)).progressed)
        assertEquals(tx(c => retired(c,old)),None)
      } finally { l.cancel(true); r.cancel(true) }
    }.get
  }

  test("a successor collector cannot pass the writer queued behind the first step") {
    val index=fresh()
    unit(index) { u => create(u,source); val t=stage(u,"parent",None); install(u,t,append(u,t)) }
    unit(index) { u => val t=stage(u,"child",None); install(u,t,append(u,t)) }
    assert(unit(index)(_.collectManifest(0L)).progressed) // Drain the retired parent's description.
    val beforeUnlink=1L; val afterUnlink=2L
    val behind=new CompletableFuture[Int]()
    val arrived=new CountDownLatch(1); val firstCommitted=new CountDownLatch(1); val letWriterCommit=new CountDownLatch(1)
    val earlyRefusal=new CountDownLatch(1); val deliver=new CountDownLatch(1)
    val writer=new FutureTask[DescriptionToken](() => tx { c =>
      behind.complete(pid(c))
      val spec=description(index.on(c),source,"queued-writer")
      val paused=afterRefusal(c) { earlyRefusal.countDown(); await(deliver) }
      val draft=in(paused,index)(_.beginDescription(spec))
      await(letWriterCommit)
      draft
    })
    val successor=new FutureTask[StorageFailure](() => intercept[StorageFailure](tx { c =>
      exec(c,"SET LOCAL lock_timeout='250ms'")
      val view=index.on(c)
      assertEquals(view.collectionCheckpoint,beforeUnlink)
      arrived.countDown()
      await(firstCommitted)
      assertEquals(view.collectionCheckpoint,afterUnlink)
      in(c,index)(_.collectManifest(afterUnlink))
    }))
    try {
      tx { c =>
        assertEquals(in(c,index)(_.collectManifest(beforeUnlink)),ManifestCollection(afterUnlink,true,1))
        thread("manifest-queued-writer",writer).start()
        observeWait(c,behind,writer,() => earlyRefusal.getCount==0L)
        thread("manifest-successor",successor).start()
        await(arrived)
      }
      firstCommitted.countDown()
      conflict(result(successor))
      assertEquals(unit(index)(_.collectionCheckpoint),afterUnlink)
      letWriterCommit.countDown()
      val draft=result(writer)
      unit(index)(u => begin(u,source,"queued-writer",None,draft,StageProgress.Empty))
      assert(unit(index)(_.collectManifest(afterUnlink)).progressed)
    } finally { deliver.countDown(); letWriterCommit.countDown(); writer.cancel(true); successor.cancel(true) }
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

  test("a mixed unit can write on the source whose collector gate it already holds") {
    val index=fresh(); prepareRetirement(index)
    val draft=unit(index) { u =>
      assertEquals(u.collectManifest(0L),ManifestCollection(1L,true,0))
      u.beginDescription(description(u,source,"mixed-writer"))
    }
    val head=unit(index) { u => install(u,begin(u,source,"mixed-writer",None,draft,StageProgress.Empty),StageProgress.Empty) }
    assertEquals(head.pin.version,"mixed-writer")
    assertEquals(unit(index)(_.collectionCheckpoint),1L)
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
