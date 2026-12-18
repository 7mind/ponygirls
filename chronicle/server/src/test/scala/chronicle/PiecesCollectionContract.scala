package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*

private[chronicle] object PiecesCollectionContract {
  trait Store {
    def preparation: PiecesPreparationContract.Fixture
    def maintenance: StorageMaintenance
    def logger: logstage.IzLogger
    def lines: List[String]
    def purge(id: UUID): Unit
    def storedRows: Option[(Int,Int)]
    def collectionClock: StoreClock
    def backlog(namespace: PiecesCollection.Namespace): CollectionBacklog
    def collectorFirst[A](namespace: PiecesCollection.Namespace)(write: SessionArchive => A): A
    def refuseCollection[A](error: RuntimeException)(work: => A): A
    def restart(): Unit
    def overlapRead(reader: RetrievalReads => Unit)(collect: => Unit): Unit
  }
  trait Backend {
    def use(config: Config,budget: Int)(work: Store => Unit): Unit
  }
  def observed(ready: => Boolean): Boolean = {
    val deadline=System.nanoTime()+UploadHooks.patience.toNanos
    var seen=ready
    while(!seen && System.nanoTime()<deadline) { Thread.onSpinWait(); seen=ready }
    seen
  }
}

abstract class PiecesCollectionContract(backend: PiecesCollectionContract.Backend) extends munit.FunSuite {
  import PiecesCollectionContract.*
  import PiecesPreparationContract.{Owner,claim,request,rows}
  import PiecesCarryFixture.{Line,OrdinaryVector,Trace}
  import PiecesCollection.Namespace

  override val munitTimeout=2.minutes
  private val settings=PiecesCarryFixture.config
  private val budget=32
  private val small=2
  private val fields = raw"(\S+) steps=(\d+) reclaimedParts=(\d+) end=(\S+) behind=(true|false) backlogItems=(\d+|unknown)(?: oldestSeconds=(\d+))?(?: oldestPurgeSeconds=(\d+))?".r
  private case class Count(steps: Int,parts: Int,end: String,behind: Boolean,items: Option[Long],oldest: Option[Long],oldestPurge: Option[Long])
  private case class Pass(pieces: Count,heads: Count)
  private case class Version(pin: ManifestPin,pieces: Vector[ManifestPiece])

  private def checkpoint(f: Store): (Long,Long) = f.preparation.readIndex((p,h) => (p.collectionCheckpoint,h.collectionCheckpoint))
  private def version(index: RetrievalReads,id: UUID): Option[Version] = {
    val source=id.toString
    index.manifestRecords(None,16).find(_.source==source).map(r => Version(r.head.pin,index.manifestPieces(source,r.head.pin,0,r.chunkCount)))
  }
  private def versions(f: Store,id: UUID): (Option[Version],Option[Version]) = f.preparation.readIndex((p,h) => (version(p,id),version(h,id)))
  private def found(f: Store,id: UUID,pieces: Boolean,head: Boolean,pieceWord: String="finding"): Unit = f.preparation.readIndex { (p,h) =>
    def lookup(index: RetrievalReads,word: String): Set[String] = index.search(RetrievalQuery(SourceAdmission.Reader(Owner),word,RetrievalMode.Lexical,
      Vector.empty,false,0,10,EpochSeconds.fromInstant(MemoryStore.start),None,Some(SourceIds.of(Set(id.toString)))),None).hits.map(_.id).toSet
    assertEquals(lookup(p,pieceWord),if(pieces) Set(id.toString) else Set.empty[String])
    assertEquals(lookup(h,"project"),if(head) Set(id.toString) else Set.empty[String])
  }
  private def physical(f: Store,pieces: Int,heads: Int): Unit = f.storedRows.foreach(actual => assertEquals(actual,(pieces,heads)))
  private def logSince(f: Store,before: Int): Option[Pass] = summary(f.lines.drop(before))
  private def summary(lines: List[String]): Option[Pass] = lines match {
    case Nil => None
    case List(line) if line.startsWith("index collection: ") =>
      def read(field: String,ns: Namespace): Count = field match {
        case fields(label,steps,parts,end,behind,items,oldest,purge) if label==ns.label =>
          Count(steps.toInt,parts.toInt,end,behind.toBoolean,items.toLongOption,Option(oldest).map(_.toLong),Option(purge).map(_.toLong))
        case _ => fail(s"invalid collection summary fields: $field")
      }
      val sections=line.stripPrefix("index collection: ").split("; ")
      assertEquals(sections.length,2)
      Some(Pass(read(sections(0),Namespace.Pieces),read(sections(1),Namespace.Heads)))
    case other => fail(s"expected one collection summary, got $other")
  }
  private def collect(f: Store): Option[Pass] = {
    val before=f.lines.size
    f.maintenance.collectIndex.unsafeRunSync()
    logSince(f,before)
  }
  private def drain(f: Store): (Int,Int) = {
    var reclaimed=(0,0)
    var pass=collect(f)
    while(pass.nonEmpty) {
      val current=pass.get
      reclaimed=(reclaimed._1+current.pieces.parts,reclaimed._2+current.heads.parts)
      pass=collect(f)
    }
    reclaimed
  }
  private def publish(f: Store,c: Claim,publication: ProblemRows): Trace = {
    val trace=new Trace(PiecesCarry.WorkingSlots)
    assert(f.preparation.traceCarry(trace)(f.preparation.archive.publishProblems(c,publication)))
    trace
  }
  private def fresh(trace: Trace): Int = trace.parts.count(_.parentFirst.isEmpty)
  private def install(f: Store,n: Int): (UUID,Int) = {
    val r=request(n,None,0)
    val id=f.preparation.archive.ingest(Owner,r).sessionId
    val c=claim(f.preparation,settings)
    assertEquals(c.sessionId,id)
    (id,fresh(publish(f,c,rows(c,1,OrdinaryVector))))
  }

  test("a purge reclaims both namespaces and leaves other sessions whole and found") { backend.use(settings,budget) { f =>
    val (id,parts)=install(f,3)
    val (other,_)=install(f,2)
    val (pieces,head)=versions(f,id)
    val kept=versions(f,other)
    val keptRows=(kept._1.get.pieces.size,kept._2.get.pieces.size)
    physical(f,pieces.get.pieces.size+keptRows._1,head.get.pieces.size+keptRows._2)
    f.purge(id)
    assertEquals(versions(f,id),(None,None))
    found(f,id,false,false)
    physical(f,pieces.get.pieces.size+keptRows._1,head.get.pieces.size+keptRows._2)
    assertEquals(drain(f),(parts,1))
    physical(f,keptRows._1,keptRows._2)
    assertEquals(versions(f,other),kept)
    found(f,other,true,true)
  }}

  test("superseded publications and multiple archive heads lose only their own parts") { backend.use(settings,budget) { f =>
    val r=request(3,None,0)
    val id=f.preparation.archive.ingest(Owner,r).sessionId
    val p=claim(f.preparation,settings)
    val oldParts=fresh(publish(f,p,rows(p,1,OrdinaryVector)))
    val (first,firstHead)=versions(f,id)
    f.preparation.archive.ingest(Owner,request(4,Some(r.source),1))
    val middle=versions(f,id)._2.get
    f.preparation.archive.ingest(Owner,request(5,Some(r.source),2))
    val c=claim(f.preparation,settings)
    publish(f,c,rows(c,1,OrdinaryVector))
    val latest=versions(f,id)
    assertNotEquals(latest._1.get.pin,first.get.pin)
    val head=latest._2.get
    assertEquals(head.pin.version,"3")
    assertEquals(latest._1.get.pieces.size,5)
    physical(f,first.get.pieces.size+5,firstHead.get.pieces.size+middle.pieces.size+head.pieces.size)
    assertEquals(drain(f),(oldParts,2))
    physical(f,5,head.pieces.size)
    assertEquals(versions(f,id),latest)
    found(f,id,true,true)
  }}

  test("carried child and grandchild keep their origins until purge reclaims each part once") { backend.use(settings,budget) { f =>
    val line=new Line(f.preparation,settings,OrdinaryVector,Vector(12,14,17),true)
    val parentCut=11
    val childCut=13
    val a=line.next(1)
    val root=publish(f,a,line.root(a,12,Vector(parentCut)))
    val original=versions(f,line.session)._1.get
    val b=line.next(2)
    val child=publish(f,b,line.child(b,14,Vector(childCut),Vector.empty))
    val second=versions(f,line.session)._1.get
    assert(child.parts.exists(_.parentFirst.nonEmpty))
    assertEquals(second.pieces.take(parentCut),original.pieces.take(parentCut))
    assertEquals(second.pieces.size,14)
    assertEquals(drain(f),(0,1))
    // The rewritten slot shares a physical leaf with inherited slots and cannot be reclaimed by itself.
    val childRows=original.pieces.size+child.parts.filter(_.parentFirst.isEmpty).map(_.count).sum
    physical(f,childRows,versions(f,line.session)._2.get.pieces.size)
    assertEquals(versions(f,line.session)._1,Some(second))
    found(f,line.session,true,true,"dense")
    val c=line.next(3)
    val grandchild=publish(f,c,line.child(c,17,Vector(16),Vector.empty))
    val latest=versions(f,line.session)._1.get
    assert(grandchild.parts.exists(_.parentFirst.nonEmpty))
    assertEquals(latest.pieces.take(childCut),second.pieces.take(childCut))
    assertEquals(latest.pieces.size,17)
    assertEquals(drain(f),(0,1))
    physical(f,childRows+grandchild.parts.filter(_.parentFirst.isEmpty).map(_.count).sum,versions(f,line.session)._2.get.pieces.size)
    assertEquals(versions(f,line.session)._1,Some(latest))
    found(f,line.session,true,true,"dense")
    f.purge(line.session)
    assertEquals(drain(f),(List(root,child,grandchild).map(fresh).sum,1))
    physical(f,0,0)
    assertEquals(versions(f,line.session),(None,None))
  }}

  test("committed description, leaf and seal remain usable while maintenance collects") { backend.use(settings,budget) { f =>
    import PiecesPreparationJournal.{Key,State}
    for(point <- List("description","leaf","seal")) {
      val (retired,parts)=install(f,1)
      f.purge(retired)
      // More than one metadata page and leaf are needed so they can be observed at separate commits.
      val count=PiecesPreparation.WorkingRows+1
      val id=f.preparation.archive.ingest(Owner,request(count,None,0)).sessionId
      val c=claim(f.preparation,settings)
      val offered=rows(c,count+1,OrdinaryVector)
      val stop=new RuntimeException(s"paused at committed $point")
      var stoppedAt=Option.empty[Key]
      val interrupted=intercept[RuntimeException] { f.preparation.afterCommit(() => {
        val key=Key(id,f.preparation.staged(c))
        val attempt=f.preparation.joined((j,_) => j.history(key)).lastOption
        if(attempt.exists(a => point match {
          case "description" => a.description.nonEmpty && a.stage.isEmpty
          case "leaf" => a.appended.next>0 && a.state==State.Preparing
          case _ => a.state==State.Sealed
        })) { stoppedAt=Some(key); throw stop }
      })(f.preparation.archive.publishProblems(c,offered)) }
      assert(interrupted eq stop,s"did not stop after $point")
      val key=stoppedAt.get
      val pending=f.preparation.joined((j,_) => j.history(key)).last
      assertEquals(drain(f),(parts,1))
      assertEquals(f.preparation.joined((j,_) => j.history(key)).last,pending)
      assert(f.preparation.archive.publishProblems(c,offered))
      assertEquals(versions(f,id)._1.get.pieces.size,count)
      found(f,id,true,true)
    }
  }}

  test("a joined reader still answers from its snapshot during collection") { backend.use(settings,budget) { f =>
    val (retired,parts)=install(f,3)
    val (live,_)=install(f,2)
    val before=versions(f,retired)._1.get
    f.overlapRead(index => assertEquals(version(index,retired),Some(before))) {
      f.purge(retired)
      assertEquals(drain(f),(parts,1))
    }
    assertEquals(versions(f,retired),(None,None))
    found(f,live,true,true)
  }}

  test("both namespaces get the budget per pass, stop at idle and log just one summary") { backend.use(settings,small) { f =>
    assertEquals(collect(f),None)
    val purged=List.fill(3)(install(f,2))
    purged.foreach((id,_) => f.purge(id))
    val before=checkpoint(f)
    val logged=f.lines.size
    // Run the real background pass on a controlled tick, not on elapsed time.
    val ticks=Queue.unbounded[IO,Deferred[IO,Unit]].unsafeRunSync()
    EpochMaintenance.resource(f.maintenance,f.logger,EpochMaintenance.interval,_ =>
      Deferred[IO,Unit].flatMap(tick => ticks.offer(tick) *> tick.get)).use { _ =>
      ticks.take.flatMap(_.complete(())) *> ticks.take.void
    }.unsafeRunSync()
    val first=logSince(f,logged).get
    assertEquals((first.pieces.steps,first.heads.steps),(small,small))
    assert(first.pieces.behind && first.heads.behind)
    assertEquals(checkpoint(f),(before._1+small,before._2+small))
    val second=collect(f).get
    assertEquals(checkpoint(f),(before._1+2*small,before._2+2*small))
    assertEquals((second.pieces.steps,second.heads.steps),(small,small))
    val rest=drain(f)
    assertEquals((rest._1+first.pieces.parts+second.pieces.parts,rest._2+first.heads.parts+second.heads.parts),(purged.map(_._2).sum,purged.size))
    physical(f,0,0)
    val idle=checkpoint(f)
    assertEquals(collect(f),None)
    assertEquals(checkpoint(f),idle)
    // With only heads queued, the other namespace ends at its first idle probe.
    val r=request(1,None,0)
    f.preparation.archive.ingest(Owner,r)
    f.preparation.archive.ingest(Owner,request(2,Some(r.source),1))
    val headsOnly=collect(f).get
    assertEquals(headsOnly.pieces,Count(1,0,"idle",false,Some(0L),None,None))
    assertEquals(drain(f),(0,1-headsOnly.heads.parts))
  }}

  test("a refused pieces step rolls back without skipping heads or swallowing the failure") { backend.use(settings,budget) { f =>
    val (id,parts)=install(f,2)
    f.purge(id)
    val before=checkpoint(f)
    val logged=f.lines.size
    val refused=new RuntimeException("collection refusal")
    val raised=intercept[RuntimeException](f.refuseCollection(refused)(f.maintenance.collectIndex.unsafeRunSync()))
    assert(raised eq refused)
    val after=checkpoint(f)
    assertEquals(after._1,before._1)
    assert(after._2>before._2)
    val summary=logSince(f,logged).get
    assertEquals(summary.pieces.end,"failed")
    val head=summary.heads
    assertEquals(head.parts,1)
    assert(!head.behind && head.steps==after._2-before._2+1)
    assertEquals(drain(f),(parts,0))
    physical(f,0,0)
  }}

  test("both failed namespaces preserve the first error and ordered suppressions, and still report the other backlog") { backend.use(settings,budget) { f =>
    val (id,_)=install(f,2)
    f.purge(id)
    val queued=f.backlog(Namespace.Heads)
    assert(queued.items>0)
    for(duplicate <- List(false,true)) {
      val log=new WorkerLog
      val first=new IllegalStateException("collector defect")
      val second=StorageFailure(StorageFailureClass.Unavailable,None,new RuntimeException("heads unavailable"))
      val probe=if(duplicate) first else ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.ConflictWithWriter,None)
      val collector=new PiecesCollection(budget,f.collectionClock,{
        case Namespace.Pieces => throw first
        case Namespace.Heads => IO.raiseError(second)
      },{
        case Namespace.Pieces => IO.raiseError(probe)
        case Namespace.Heads => IO.blocking(f.backlog(Namespace.Heads))
      })
      val failure=intercept[IllegalStateException](collector.run(log.logger).unsafeRunSync())
      assert(failure eq first)
      assertEquals(failure.getSuppressed.toList,if(duplicate) List(second) else List(second,probe))
      val reported=summary(log.lines).get
      assertEquals((reported.pieces.items,reported.heads.items),(None,Some(queued.items)))
    }
  }}

  test("a busy pieces step leaves its checkpoint and backlog, without skipping heads or failing") { backend.use(settings,budget) { f =>
    val (id,parts)=install(f,2)
    f.purge(id)
    val before=checkpoint(f)
    val backlog=f.backlog(Namespace.Pieces)
    val busy=ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.ConflictWithWriter,None)
    val summary=f.refuseCollection(busy)(collect(f)).get
    assertEquals(checkpoint(f)._1,before._1)
    assert(checkpoint(f)._2>before._2)
    assertEquals(summary.pieces.end,"busy")
    assert(summary.pieces.behind)
    assertEquals(summary.pieces.items,Some(backlog.items))
    assertEquals(summary.heads.parts,1)
    assertEquals(drain(f),(parts,0))
    physical(f,0,0)
  }}

  test("a pass reports the post-step backlog and ages on the server clock") { backend.use(settings,1) { f =>
    val r=request(2,None,0)
    val id=f.preparation.archive.ingest(Owner,r).sessionId
    val c=claim(f.preparation,settings)
    publish(f,c,rows(c,1,OrdinaryVector))
    f.preparation.archive.ingest(Owner,request(3,Some(r.source),1))
    val oldest=f.backlog(Namespace.Heads).oldest.get
    assertEquals(f.backlog(Namespace.Heads).oldestPurge,None)
    def setClock(to: Instant): Unit =
      f.collectionClock.advance(java.time.Duration.between(f.collectionClock.instant(),to).toNanos.nanos)
    setClock(oldest.plusSeconds(18))
    val superseded=collect(f).get.heads
    assertEquals(superseded.oldest,Some(18L))
    assertEquals(superseded.oldestPurge,None)
    assertEquals(superseded.items,Some(f.backlog(Namespace.Heads).items))
    f.purge(id)
    val pending=f.backlog(Namespace.Pieces)
    val purge=pending.oldestPurge.get
    setClock(purge.plusSeconds(42))
    val detained=collect(f).get.pieces
    val after=f.backlog(Namespace.Pieces)
    assertEquals(detained.items,Some(after.items))
    assertEquals(detained.oldestPurge,Some(42L))
    assert(after.items>0L)
    setClock(after.oldest.get.minusSeconds(1))
    val future=collect(f).get.pieces
    assertEquals(future.oldest,Some(0L))
    assertEquals(future.oldestPurge,Some(0L))
    drain(f)
    assertEquals(collect(f),None)
  }}

  test("a heads collector already in its unit does not refuse the next ingest") { backend.use(settings,budget) { f =>
    val archive=f.preparation.archive
    val first=request(1,None,0)
    val id=archive.ingest(Owner,first).sessionId
    archive.ingest(Owner,request(2,Some(first.source),1))
    val third=request(3,Some(first.source),2)
    val receipt=f.collectorFirst(Namespace.Heads)(_.ingest(Owner,third))
    assertEquals((receipt.sessionId,receipt.revision),(id,3))
    assertEquals(archive.ingest(Owner,third),receipt)
    assertEquals(versions(f,id)._2.get.pin.version,"3")
  }}

  test("a pieces collector already in its unit does not refuse publication preparation") { backend.use(settings,budget) { f =>
    val archive=f.preparation.archive
    val first=request(1,None,0)
    val id=archive.ingest(Owner,first).sessionId
    for(revision <- 1 to 2) {
      if(revision>1) archive.ingest(Owner,request(revision,Some(first.source),revision-1))
      val c=claim(f.preparation,settings)
      publish(f,c,rows(c,1,OrdinaryVector))
    }
    archive.ingest(Owner,request(3,Some(first.source),2))
    val c=claim(f.preparation,settings)
    val published=f.collectorFirst(Namespace.Pieces)(_.publishProblems(c,rows(c,1,OrdinaryVector)))
    assert(published)
    val view=archive.session(Owner,id).view
    assertEquals(view.revision,3)
    val key=PiecesPreparationJournal.Key(id,view.generationId.get)
    val history=f.preparation.joined((journal,_) => journal.history(key))
    assertEquals(history.map(_.receipt),Vector(Some(PiecesPreparationJournal.Receipt.Installed(versions(f,id)._1.get.pin))))
    found(f,id,true,true)
  }}

  test("restart continues both durable checkpoints rather than replaying a last step") { backend.use(settings,small) { f =>
    val (id,parts)=install(f,3)
    f.purge(id)
    val first=collect(f).get
    val before=checkpoint(f)
    assert(first.pieces.behind && first.heads.behind)
    f.restart()
    assertEquals(checkpoint(f),before)
    val second=collect(f).get
    assertEquals(checkpoint(f),(before._1+small,before._2+small))
    val rest=drain(f)
    assertEquals((first.pieces.parts+second.pieces.parts+rest._1,first.heads.parts+second.heads.parts+rest._2),(parts,1))
    physical(f,0,0)
  }}
}
