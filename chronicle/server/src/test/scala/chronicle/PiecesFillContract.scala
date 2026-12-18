package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.{JobState,SearchFilter,SearchMode,SearchQuery}
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.util.UUID
import java.util.concurrent.{Callable,CountDownLatch,Executors,TimeUnit}
import ponygirls.retrieval.*
import scala.concurrent.duration.*

private[chronicle] object PiecesFillFixture {
  // Recreate a publication from before either index preparation or its switch receipt existed.
  def noPreparation(real: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = new PiecesPreparation.CandidateLane {
    def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = PublicationPieces.stale()
    def unit[A](work: PiecesPreparation.Scope => A): A = PublicationPieces.stale()
    def requireStaging(): Unit = real.requireStaging()
  }
  final class Hooks {
    var committed: () => Unit = () => ()
    var beforeIndex: Option[String => Unit] = None
    var afterIndex: Option[String => Unit] = None
    var afterCheckpoint: Option[PiecesPreparationJournal.Attempt => Unit] = None
    var latestUnitNanos=0L
    var refuseLeaf=false
    var installFailure=Option.empty[StorageFailure]
    var measureReads=false
    private var observed=0
    private var failedFinish=Option.empty[StorageFailure]
    private var recovered=Vector.empty[StorageFailure]
    def observations: Int = observed
    def observationsOf(failure: StorageFailure): Int = recovered.count(_ eq failure)
    val readPages=scala.collection.mutable.ArrayBuffer.empty[(Int,Int)]
    val segmentPages=scala.collection.mutable.ArrayBuffer.empty[Int]

    private def instrument[A](cls: Class[A],real: A)(handle: (String,Array[AnyRef],() => AnyRef) => AnyRef): A =
      cls.cast(Proxy.newProxyInstance(cls.getClassLoader,Array(cls),(_,method,passed) => {
        val args=Option(passed).getOrElse(Array.empty[AnyRef])
        handle(method.getName,args,() => try method.invoke(real,args*) catch { case e: InvocationTargetException => throw e.getCause })
      }))
    private def measure[A](work: (PublicationPieces => PublicationPieces) => A): A = {
      var pieces=0
      var tags=0
      var segments=0
      def trace(real: PublicationPieces): PublicationPieces = if(!measureReads) real else instrument(classOf[PublicationPieces],real) { (name,args,run) =>
        val out=run()
        if(name=="pieces") pieces+=out.asInstanceOf[Vector[PublicationPieces.Piece]].size
        if(name=="tags") tags+=out.asInstanceOf[PublicationPieces.TagPage].tags.size
        if(name=="fillSegments") segments+=out.asInstanceOf[Option[Vector[PublicationPieces.FillSegment]]].fold(0)(_.size)
        out
      }
      try work(trace) finally if(measureReads) { readPages+=((pieces,tags)); segmentPages+=segments }
    }
    private def write[A](run: (PiecesFill.Scope => A) => A)(work: PiecesFill.Scope => A): A = {
      val started=System.nanoTime()
      val answer=measure(trace => run { scope =>
        val index=if(!refuseLeaf && installFailure.isEmpty && beforeIndex.isEmpty && afterIndex.isEmpty) scope.pieces.index else
          instrument(classOf[RetrievalUnit],scope.pieces.index) { (name,_,execute) =>
            beforeIndex.foreach(_(name))
            if(name=="stagePart" && refuseLeaf) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
            val result=execute()
            afterIndex.foreach(_(name))
            if(name=="installStage") installFailure.foreach(e => throw e)
            result
          }
        val journal=afterCheckpoint.fold(scope.pieces.journal)(callback =>
          instrument(classOf[PiecesPreparationJournal.Journal],scope.pieces.journal) { (name,args,execute) =>
            val result=execute()
            if(name=="record") callback(args(0).asInstanceOf[PiecesPreparationJournal.Attempt])
            result
          })
        work(scope.copy(pieces=scope.pieces.copy(reader=trace(scope.pieces.reader),index=index,journal=journal)))
      })
      latestUnitNanos=System.nanoTime()-started
      committed()
      answer
    }
    def lane(real: PiecesFill.Lane): PiecesFill.Lane = new PiecesFill.Lane {
      def read[A](work: PiecesFill.Entrance => A): A = measure(trace => real.read(scope => work(scope.copy(reader=trace(scope.reader)))))
      def observe(key: PiecesPreparationJournal.Key,attempt: Int): PiecesFill.Observed = {
        val answer=real.observe(key,attempt)
        observed+=1
        failedFinish.foreach(failure => recovered :+= failure)
        answer
      }
      def unit[A](work: PiecesFill.Scope => A): A = write[A](real.unit[A])(work)
      def finish[A](work: PiecesFill.Scope => A): A = {
        failedFinish=None
        try write[A](real.finish[A])(work)
        catch { case failure: StorageFailure => failedFinish=Some(failure); throw failure }
      }
    }
  }
}

final class MongoFillContractTest extends PiecesFillContract(storage.mongodb.MongoFillContractFixture)
final class OpaqueSealCursorFillTest extends PiecesFillContract(storage.memory.OpaqueSealCursorFixture)

abstract class PiecesFillContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  import PiecesFill.{Hold,Outcome}
  import Outcome.*
  import PiecesPreparationContract.{Fixture as PublicationFixture,Owner,claim,request,rows}
  import PiecesPreparationJournal.*
  import PiecesCarryFixture.{Line,OrdinaryVector,Trace,config}

  override val munitTimeout=2.minutes
  private val Limit=RetrievalUnit.MaxManifestPieces
  private def fixture(work: PublicationFixture => Unit): Unit = backend.use(config,SpaceForm.Piece)(work)
  private def history(f: PublicationFixture,key: Key): Vector[Attempt] = f.joined((j,_) => j.history(key))
  private def head(f: PublicationFixture,id: UUID): Option[ManifestHead] = f.readIndex((i,_) => i.manifestHead(id.toString))
  private def key(f: PublicationFixture,id: UUID): Key = Key(id,f.archive.session(Owner,id).view.generationId.get)
  private def legacy(f: PublicationFixture,settings: Config,count: Int,vector: List[Double]): (Key,Claim) = {
    val id=f.archive.ingest(Owner,request(count,None,0)).sessionId
    val c=claim(f,settings)
    assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,vector))))
    val published=key(f,id)
    assertEquals(history(f,published),Vector.empty)
    assertEquals(head(f,id),None)
    (published,c)
  }
  private def unchanged[A](f: PublicationFixture,k: Key)(work: => A): A = {
    def snapshot = f.readTransition((j,i,h,drafts) => (j.history(k),PiecesSwitch.point(i,k.session.toString),
      PiecesSwitch.point(h,k.session.toString),drafts))
    val before=snapshot
    val result=work
    assertEquals(snapshot,before)
    result
  }
  private def search(f: PublicationFixture,reader: String,id: UUID,mode: SearchMode,vector: Option[List[Double]]) =
    f.shared.search(reader,SearchQuery("firstwinner",mode,SearchFilter(None,None,None,None,Nil),10,0),
      SessionScope(List(id),Nil),vector,ReadBudget.unrestricted).hits

  test("a prepared ordinary successor refuses one switch then publishes on the same claim") {
    fixture { f =>
      val line=new Line(f,config,OrdinaryVector,Vector(12,15),true)
      val c1=line.next(1)
      assert(f.withoutPreparation(f.archive.publishProblems(c1,line.root(c1,12,Vector(0,10)))))
      val parent=line.key
      val child=line.next(2)
      val offered=line.child(child,15,Vector.empty,Vector.empty)
      val trace=new Trace(PiecesCarry.WorkingSlots)
      var fillDone=false
      var attempts=0
      val paid=f.attemptsUsed(child.jobId)
      trace.committed=() => if(trace.sealedVersion && !fillDone) {
        fillDone=true
        assertEquals(f.fill(line.session,Limit),Installed)
      }
      val ordinary=IO {
        attempts+=1
        if(attempts==1) {
          throw ProductCall.failed[RuntimeException](run => f.traceCarry(trace)(run()))(f.archive.publishProblems(child,offered))(assert(fillDone))
        } else f.traceCarry(trace)(f.archive.publishProblems(child,offered))
      }.handleErrorWith { failure => IO {
        assertEquals(StorageFailure.classOf(failure),Some(StorageFailureClass.ConflictWithWriter))
        munit.Assertions.assert(ProductCall.switchRace(failure))
        assertEquals(f.job(child.jobId),JobState.Running)
        assertEquals(f.attemptsUsed(child.jobId),paid)
        assertEquals(line.key,parent)
        throw failure
      }}
      // Do not hold MUnit's clue lock while the fill worker checks its injection witness.
      val published=StoreUnits.unrefused(StoreUnits.Repeats.production)(ordinary).unsafeRunSync()
      assert(published)
      assert(fillDone)
      assertEquals(attempts,2)
      assertEquals(f.attemptsUsed(child.jobId),paid)
      assertEquals(f.job(child.jobId),JobState.Complete)
      assertNotEquals(line.key,parent)
      assert(line.head.exists(h => line.history(line.key).last.receipt.contains(Receipt.Installed(h.pin))))
    }
  }

  for(form <- backend.forms) test(s"$form: fill serves the exact published view by words and vectors, with normal admission") {
    backend.use(config,form) { f =>
      val (filled,original)=legacy(f,config,1,OrdinaryVector)
      val reference=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=claim(f,config)
      assert(f.archive.publishProblems(c,rows(c,2,OrdinaryVector)))
      val visible=f.legacy(filled.session,"firstwinner")
      assert(visible.nonEmpty)
      assertEquals(search(f,Owner,filled.session,SearchMode.Lexical,None),Nil)
      // A newer revision's metadata must not become the filled publication's metadata.
      f.archive.ingest(Owner,request(2,Some(original.snapshot.source),1))
      assertEquals(f.fill(filled.session,Limit),Installed)
      assertEquals(key(f,filled.session),filled)
      for((mode,vector) <- List((SearchMode.Lexical,None),(SearchMode.Semantic,Some(OrdinaryVector)))) {
        val actual=search(f,Owner,filled.session,mode,vector)
        assertEquals(actual.flatMap(h => h.chunks.map(chunk => (h.session.view,chunk.id))),visible)
        val ordinary=search(f,Owner,reference,mode,vector)
        assertEquals(actual.flatMap(_.chunks.map(_.text)),ordinary.flatMap(_.chunks.map(_.text)))
        assertEquals(actual.map(_.session.metadata),ordinary.map(_.session.metadata))
        assertEquals(search(f,"b",filled.session,mode,vector),Nil)
        val broad=SearchQuery("firstwinner",mode,SearchFilter(None,None,None,None,Nil),10,0)
        assert(f.shared.search(Owner,broad,SessionScope(Nil,Nil),vector,ReadBudget.unrestricted).hits.exists(_.session.id==filled.session))
        assertEquals(f.shared.search("b",broad,SessionScope(Nil,Nil),vector,ReadBudget.unrestricted).hits,Nil)
      }
      assertEquals(unchanged(f,filled)(f.fill(filled.session,Limit)),AlreadyInstalled)
    }
  }

  test("an inherited published version is filled whole and is a carry parent at the next ordinary switch") {
    fixture { f =>
      val line=new Line(f,config,OrdinaryVector,Vector(12,15,18),true)
      val root=line.next(1)
      assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,12,Vector(0,10)))))
      val old=line.next(2)
      assert(f.withoutPreparation(f.archive.publishProblems(old,line.child(old,15,Vector(0,13),Vector.empty))))
      val filled=line.key
      assertEquals(f.fill(line.session,Limit),Installed)
      val first=line.head.get.pin
      val held=line.history(filled).last
      assertEquals(held.appended.next,15)
      assertEquals(held.receipt,Some(Receipt.Installed(first)))
      f.heldIndex { i =>
        val rows=i.manifestPieces(line.session.toString,first,0,15)
        val legacy=f.read(_.plan(PublicationPieces.Target.Published(line.session,filled.candidate)))
        val all=f.read(_.pieces(legacy,0,15,PublicationPieces.Selection.Whole))
        assertEquals(rows.map(_.chunkId),all.map(_.id.toString))
      }
      val c=line.next(3)
      val trace=new Trace(PiecesCarry.WorkingSlots)
      assert(f.traceCarry(trace)(f.archive.publishProblems(c,line.child(c,18,Vector.empty,Vector.empty))))
      assert(trace.parts.exists(_.parentFirst.contains(0)))
      assertEquals(line.history(line.key).last.binding.indexed.flatMap(_.carryParent),Some(first))
      assertEquals(line.history(filled),Vector(held))
    }
  }

  test("a not-indexable ordinary successor withdraws exactly the filled pin") {
    fixture { f =>
      val (filled,original)=legacy(f,config,1,OrdinaryVector)
      assertEquals(f.fill(filled.session,Limit),Installed)
      val old=head(f,filled.session).get.pin
      f.archive.ingest(Owner,request(2,Some(original.snapshot.source),1))
      val c=claim(f,config)
      assert(f.limitCount(1)(f.archive.publishProblems(c,rows(c,2,OrdinaryVector))))
      val current=key(f,filled.session)
      val terminal=history(f,current).last
      assert(terminal.receipt.exists {
        case Receipt.NotIndexed(Some(Detached(_,Some(pin))),remaining) => pin==old && !remaining.live
        case _ => false
      })
      assertEquals(head(f,filled.session),None)
      assertEquals(unchanged(f,current)(f.fill(filled.session,Limit)),NotIndexed(Reason.Count))
      assertEquals(search(f,Owner,filled.session,SearchMode.Lexical,None),Nil)
    }
  }

  test("a purge detaches the fill and a tombstoned or unpublished source stays untouched") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      assertEquals(f.fill(filled.session,Limit),Installed)
      f.purgeFilled(filled.session)
      assertEquals(head(f,filled.session),None)
      assertEquals(unchanged(f,filled)(f.fill(filled.session,Limit)),Absent)
      val unborn=f.archive.ingest(Owner,request(1,None,0)).sessionId
      assertEquals(unchanged(f,Key(unborn,UUID.randomUUID()))(f.fill(unborn,Limit)),Absent)
      assertEquals(unchanged(f,Key(unborn,UUID.randomUUID()))(f.fill(unborn,Limit)),Absent)
    }
  }

  test("a later ordinary switch overtakes a sealed fill without changing its own pin") {
    fixture { f =>
      val (filled,original)=legacy(f,config,1,OrdinaryVector)
      f.archive.ingest(Owner,request(2,Some(original.snapshot.source),1))
      val child=claim(f,config)
      val hooks=new PiecesFillFixture.Hooks
      var switched=Option.empty[(Key,ManifestHead)]
      hooks.committed=() => if(switched.isEmpty && history(f,filled).lastOption.exists(_.state==State.Sealed)) {
        assert(f.archive.publishProblems(child,rows(child,2,OrdinaryVector)))
        switched=Some((key(f,filled.session),head(f,filled.session).get))
      }
      val outcome=ProductCall.returned[Outcome](run => f.withFill(hooks)(run()))(f.fill(filled.session,Limit))(assert(switched.nonEmpty))
      assertEquals(outcome,Stale)
      val (keyAfter,normal)=switched.get
      assertEquals(key(f,filled.session),keyAfter)
      assertEquals(head(f,filled.session),Some(normal))
      assertEquals(history(f,filled).last.receipt,None)
      assertEquals(history(f,keyAfter).last.receipt,Some(Receipt.Installed(normal.pin)))
      assertEquals(unchanged(f,keyAfter)(f.fill(filled.session,Limit)),AlreadyInstalled)
    }
  }

  private def walkLane(f: PublicationFixture,verify: SearchVerify.Lane): SearchFillWalk.Lane = {
    import SearchFillWalk.{HeadOutcome,PieceDecision}
    new SearchFillWalk.Lane {
      def preflight(): Unit = verify.preflight()
      def heads(after: Option[UUID],limit: Int): List[(SearchFill.Source,Boolean)] = verify.read { at =>
        at.sources(after).take(limit.min(1)).map(row => row -> at.headDiffers(row))
      }
      def repairHead(row: SearchFill.Source): HeadOutcome = throw DomainError("test","unexpected head repair")
      def headBusy(error: Throwable): Boolean = false
      def unsafeLineages(): Long = 0L // The fixture uses only dense, newly published roots.
      private def decision(at: SearchVerify.Reading,row: SearchFill.Source): PieceDecision =
        SearchFill.pieceDecision(row,at.index(SearchVerify.Namespace.Pieces))
      def pieces(after: Option[UUID],limit: Int): List[(UUID,PieceDecision)] = verify.read { at =>
        at.sources(after).take(limit.min(1)).map(row => row.id -> decision(at,row))
      }
      def piece(id: UUID): PieceDecision = verify.read(at => at.source(id).fold(PieceDecision.Absent)(decision(at,_)))
      def installPieces(id: UUID): Outcome = f.fill(id,Limit)
    }
  }

  test("walk cancellation during pacing reports the committed installation and leaves later sources untouched") {
    fixture { f =>
      val ids=List.fill(2)(legacy(f,config,1,OrdinaryVector)._1.session).sortBy(_.toString)
      val lines=scala.collection.mutable.ListBuffer.empty[String]
      val walk=SearchFillWalk.run(walkLane(f,f.verifyLane(f.archive,config)),0,Duration.Zero,1.millis,line => { lines+=line; () },_ => IO.unit,
        _ => IO.unit,_ => IO.canceled)
      val interrupted=walk.start.flatMap(_.join).unsafeRunSync()
      assert(interrupted.isCanceled)
      assertEquals(lines.size,1)
      assert(lines.head.split(" ").contains("pieces-installed=1"))
      assert(head(f,ids.head).nonEmpty)
      assertEquals(head(f,ids.last),None)
    }
  }

  for(failing <- List(false,true)) test(if(failing) "walk reports a pending stale publication on failure" else
    "walk advances across pages, revisits a stale publication once, and paces only installs") {
    fixture { f =>
      import scala.collection.mutable.ListBuffer
      val publications=List.fill(3)(legacy(f,config,1,OrdinaryVector)).map((k,c) => k.session -> (k,c)).toMap
      val verify=f.verifyLane(f.archive,config)
      val ordered=verify.read(_.sources(None).map(_.id))
      val stale=ordered.head
      val (former,original)=publications(stale)
      f.archive.ingest(Owner,request(2,Some(original.snapshot.source),1))
      val successor=claim(f,config)
      val hooks=new PiecesFillFixture.Hooks
      var switched=false
      hooks.committed=() => if(!switched && history(f,former).lastOption.exists(_.state==State.Sealed)) {
        assert(f.withoutPreparation(f.archive.publishProblems(successor,rows(successor,2,OrdinaryVector))))
        switched=true
      }
      val visits=ListBuffer.empty[UUID]
      val lines=ListBuffer.empty[String]
      var paced=0
      val fault=StorageFailure(StorageFailureClass.Fault,None,DomainError("test","walk piece failure"))
      var events=0
      if(failing) hooks.beforeIndex=Some(_ => if(visits.last==ordered(1)) { events+=1; throw fault })
      val lane=walkLane(f,verify)
      def run(): Boolean = SearchFillWalk.run(lane,0,Duration.Zero,1.millis,line => { lines+=line; () },_ => IO.unit,
        id => IO { visits+=id; () },_ => IO { paced+=1 }).unsafeRunSync()
      def counters(): Map[String,Long] = lines.last.split(" ").iterator.drop(1).map { field =>
        val Array(key,value)=field.split("=",2): @unchecked
        key -> value.toLong
      }.toMap
      if(failing) {
        val observed=ProductCall.failed[StorageFailure](call => f.withFill(hooks)(call()))(run())(assertEquals(events,1))
        assert(observed eq fault)
        assert(switched)
        assertEquals(visits.toList,ordered.take(2))
        assertEquals(counters()("pieces-stale"),1L)
        assertEquals(counters()("pieces-examined"),1L)
        assertEquals(paced,0)
        ordered.foreach(id => assertEquals(head(f,id),None))
      } else {
        val complete=f.withFill(hooks)(run())
        assert(complete)
        assert(switched)
        assertEquals(visits.toList,ordered :+ stale)
        assertEquals(counters()("pieces-installed"),3L)
        assertEquals(counters()("pieces-stale"),0L)
        assertEquals(paced,3)
        val installed=ordered.map { id =>
          val pin=head(f,id).get.pin
          assertEquals(history(f,key(f,id)).last.receipt,Some(Receipt.Installed(pin)))
          pin
        }
        val replay=run()
        assert(replay)
        assertEquals(counters()("pieces-current"),3L)
        assertEquals(visits.toList,ordered :+ stale)
        assertEquals(paced,3)
        assertEquals(ordered.map(id => head(f,id).get.pin),installed)
      }
    }
  }

  test("two overlapping fills share one sealed checkpoint, installed pin and receipt") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      val ready=new CountDownLatch(1)
      val proceed=new CountDownLatch(1)
      val pool=Executors.newSingleThreadExecutor()
      val hooks=new PiecesFillFixture.Hooks
      hooks.committed=() => if(ready.getCount!=0L && history(f,filled).lastOption.exists(_.state==State.Sealed)) {
        ready.countDown()
        val released=proceed.await(10,TimeUnit.SECONDS)
        assert(released)
      }
      try f.withFill(hooks) {
        val first=pool.submit(new Callable[Outcome] { def call(): Outcome = f.fill(filled.session,Limit) })
        val sealedCheckpoint=ready.await(10,TimeUnit.SECONDS)
        assert(sealedCheckpoint)
        assertEquals(f.fill(filled.session,Limit),Installed)
        proceed.countDown()
        val result=first.get(10,TimeUnit.SECONDS)
        assert(Set[Outcome](AlreadyInstalled,Stale)(result))
        val attempts=history(f,filled)
        assertEquals(attempts.size,1)
        assertEquals(attempts.last.receipt,head(f,filled.session).map(h => Receipt.Installed(h.pin)))
      } finally { proceed.countDown(); pool.shutdown() }
    }
  }

  // Limit: the observation is counted once the supplied failure has escaped the lane's finish. A fixture lane that
  // catches it and reads the commit itself before returning is not told apart from the product's recovery read.
  test("losing the final commit answer is resolved by one joint observation") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      val hooks=new PiecesFillFixture.Hooks
      var events=0
      val supplied=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("commit answer lost"))
      hooks.committed=() => if(head(f,filled.session).nonEmpty) {
        events+=1
        throw supplied
      }
      val outcome=ProductCall.returned[Outcome](run => f.withFill(hooks)(run()))(f.fill(filled.session,Limit)) {
        assertEquals(events,1)
        assertEquals(hooks.observations,1)
        assertEquals(hooks.observationsOf(supplied),1)
      }
      assertEquals(outcome,Installed)
      assertEquals(unchanged(f,filled)(f.fill(filled.session,Limit)),AlreadyInstalled)
    }
  }

  test("a lost install that rolled back is retryable, and leaves its seal untouched") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      val hooks=new PiecesFillFixture.Hooks
      val supplied=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("install answer lost before commit"))
      val failed=ProductCall.failed[StorageFailure](run => f.abortFillBeforeSubmit(hooks,supplied)(run()))(f.fill(filled.session,Limit))(assertEquals(hooks.observations,1))
      assertEquals(failed.failureClass,StorageFailureClass.ConflictWithWriter)
      assert(failed.origin eq supplied)
      assertEquals(head(f,filled.session),None)
      val sealedFill=history(f,filled).last
      assertEquals(sealedFill.state,State.Sealed)
      assertEquals(sealedFill.receipt,None)
      assertEquals(f.fill(filled.session,Limit),Installed)
      assertEquals(history(f,filled).last.copy(receipt=None),sealedFill)
    }
  }

  test("a different count limit can replace an interrupted refusal before the receipt") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      val hooks=new PiecesFillFixture.Hooks
      val stopped=new RuntimeException("stop between refusal and receipt")
      var events=0
      hooks.committed=() => { events+=1; throw stopped }
      val failed=ProductCall.failed[RuntimeException](run => f.withFill(hooks)(run()))(f.fill(filled.session,0))(assertEquals(events,1))
      assert(failed eq stopped)
      val omitted=history(f,filled).last
      assertEquals(omitted.reason,Some(Reason.Count))
      assertEquals(omitted.receipt,None)
      f.readWithFault(PiecesPreparationContract.ReaderFault.Absent) {
        assertEquals(f.fill(filled.session,1),NotIndexed(Reason.Vector))
        true
      }
      val after=history(f,filled)
      assertEquals(after.head,omitted)
      assertEquals(after.last.reason,Some(Reason.Vector))
      assert(after.last.receipt.exists(_.isInstanceOf[Receipt.NotIndexed]))
      assertEquals(head(f,filled.session),None)
    }
  }

  test("a fill fault with an unchanged point remains a fault") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      val hooks=new PiecesFillFixture.Hooks
      var events=0
      val injected=RetrievalError("conflict","unexplained fill write refusal")
      hooks.beforeIndex=Some(name => if(name=="createIncarnation") { events+=1; throw injected })
      val failure=unchanged(f,filled) {
        ProductCall.failed[StorageFailure](run => f.withFill(hooks)(run()))(f.fill(filled.session,Limit))(assertEquals(events,1))
      }
      assert(failure.origin eq injected)
      assertEquals(failure.failureClass,StorageFailureClass.Fault)
    }
  }

  test("a published tag seek accepts the largest positive limit") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      f.read { reader =>
        val plan=reader.plan(PublicationPieces.Target.Published(filled.session,filled.candidate))
        val page=reader.tags(plan,None,Int.MaxValue)
        assert(page.tags.nonEmpty)
        assertEquals(page.next,None)
      }
    }
  }

  test("overlapping membership of two origins at slot zero is held without reading payload") {
    fixture { f =>
      val line=new Line(f,config,OrdinaryVector,Vector(1,1),true)
      val first=line.next(1)
      assert(f.withoutPreparation(f.archive.publishProblems(first,line.root(first,1,Vector.empty))))
      val origin=line.key
      val next=line.next(2)
      assert(f.withoutPreparation(f.archive.publishProblems(next,line.root(next,1,Vector.empty))))
      val current=line.key
      f.overlapFillOrigins(origin,current)
      val hooks=new PiecesFillFixture.Hooks
      hooks.measureReads=true
      assertEquals(unchanged(f,current)(f.withFill(hooks)(f.fill(line.session,Limit))),Held(Hold.StoredForm))
      val largest=hooks.segmentPages.max
      assert(largest<=PiecesPreparation.WorkingRows+1)
      assert(hooks.readPages.forall(_==(0,0)))
      println(s"PIECES FILL OVERLAP: ${getClass.getSimpleName} maxSegmentHeaders=$largest maxPayloadRows=0")
    }
  }

  test("a layout with pieces beyond the publication count is held before staging") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      f.addFillTail(filled)
      assertEquals(unchanged(f,filled)(f.fill(filled.session,Limit)),Held(Hold.StoredForm))
      assertEquals(history(f,filled),Vector.empty)
    }
  }

  test("a fill seeks and folds at most one bounded legacy page per unit") {
    fixture { f =>
      val count=PiecesPreparation.WorkingRows*2+17
      val id=f.archive.ingest(Owner,request(count,None,0)).sessionId
      val c=claim(f,config)
      // Each piece has a separate generated tag, so both dimensions necessarily cross units.
      assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,count+1,OrdinaryVector))))
      val published=key(f,id)
      val hooks=new PiecesFillFixture.Hooks
      hooks.measureReads=true
      assertEquals(f.withFill(hooks)(f.fill(id,Limit)),Installed)
      val loads=hooks.readPages.toVector
      val largest=loads.map((pieces,tags) => pieces+tags).max
      println(s"PIECES FILL BOUNDED: ${getClass.getSimpleName} maxLegacyRows=$largest, maxPieces=${loads.map(_._1).max}, maxTags=${loads.map(_._2).max}")
      assert(largest<=PiecesPreparation.WorkingRows)
      assert(loads.map(_._1).sum>=count*2,"density/digest preflight and append must both have read the content")
      assert(loads.map(_._2).sum>=count*2,"both tag passes must use the generated tags")
      assertEquals(history(f,published).last.appended.next,count)
    }
  }

  for(reason <- List(Reason.Count,Reason.Vector,Reason.Piece)) test(s"$reason: omission retains the heads projection but serves no pieces") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      val hooks=new PiecesFillFixture.Hooks
      val limit=if(reason==Reason.Count) 0 else Limit
      hooks.refuseLeaf=reason==Reason.Piece
      val result=ProductCall.returned[Outcome](run => f.withFill(hooks)(run())) {
        if(reason==Reason.Vector) {
          var answer=Option.empty[Outcome]
          val returned=f.readWithFault(PiecesPreparationContract.ReaderFault.NonFinite) { answer=Some(f.fill(filled.session,limit)); true }
          assert(returned)
          answer.getOrElse(fail("the fixture did not run the fill with non-finite vectors"))
        } else f.fill(filled.session,limit)
      }(())
      assertEquals(result,NotIndexed(reason))
      assertEquals(head(f,filled.session),None)
      assert(f.readIndex((_,heads) => heads.manifestHead(filled.session.toString).nonEmpty))
      assertEquals(search(f,Owner,filled.session,SearchMode.Lexical,None),Nil)
      assertEquals(search(f,Owner,filled.session,SearchMode.Semantic,Some(OrdinaryVector)),Nil)
      val omission=history(f,filled).last
      assert(omission.receipt.exists(_.isInstanceOf[Receipt.NotIndexed]))
      assertEquals((omission.description,omission.stage),(None,None))
      assertEquals(unchanged(f,filled)(f.fill(filled.session,limit)),NotIndexed(reason))
    }
  }

  for(why <- List(Hold.StoredForm,Hold.IndexingDisabled,Hold.OwnerDisabled,Hold.EmbeddingSpace)) test(s"$why: held publications write nothing") {
    fixture { f =>
      val (filled,_)=legacy(f,config,1,OrdinaryVector)
      val fill = why match {
        case Hold.StoredForm =>
          f.retireFilled(filled.candidate)
          () => f.fill(filled.session,Limit)
        case Hold.IndexingDisabled =>
          f.indexing(false)
          () => f.fill(filled.session,Limit)
        case Hold.OwnerDisabled =>
          val settings=config
          f.startTransitionProfile(settings.copy(users=settings.users.map(u => u.copy(enabled=u.id!=Owner))))
          () => f.fill(filled.session,Limit)
        case Hold.EmbeddingSpace =>
          val settings=config
          val (next,_) = f.startTransitionProfile(settings.copy(embedding=settings.embedding.copy(revision="new-space")))
          () => f.fillFrom(next,filled.session,Limit)
      }
      for(_ <- 1 to 2) assertEquals(unchanged(f,filled)(fill()),Held(why))
      assertEquals(history(f,filled),Vector.empty)
    }
  }

  test("a legacy profile omission remains held when its published embedding space is not executable") {
    val settings=config
    val (catalog,earlier)=PiecesPreparationContract.alternate(settings)
    backend.withAlternate(settings,catalog) { f =>
      f.retarget(earlier.profile,1L)
      val source=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=f.archive.claim(Set(earlier.profile),ClaimScope.Owner(Owner),300).get
      assert(f.archive.publishProblems(c,rows(c,2,OrdinaryVector)))
      val omitted=key(f,source)
      assertEquals(history(f,omitted).last.reason,Some(Reason.Profile))
      assertEquals(unchanged(f,omitted)(f.fill(source,Limit)),Held(Hold.EmbeddingSpace))
    }
  }

  test("a retained same-space registry profile is held once no longer executable") {
    val settings=config
    fixture { f =>
      val (published,_)=legacy(f,settings,1,OrdinaryVector)
      val next=settings.copy(annotation=settings.annotation.copy(model="superseding-annotation"))
      val (archive,_)=f.startTransitionProfile(next)
      assertEquals(unchanged(f,published)(f.fillFrom(archive,published.session,Limit)),Held(Hold.EmbeddingSpace))
      assertEquals(history(f,published),Vector.empty)
    }
  }

  test("a registered annotation profile in the same embedding space does not have to be the owner's target") {
    val settings=config
    val (catalog,earlier)=PiecesPreparationContract.alternateAnnotation(settings)
    backend.withAlternate(settings,catalog) { f =>
      f.retarget(earlier.profile,1L)
      val source=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=f.archive.claim(Set(earlier.profile),ClaimScope.Owner(Owner),300).get
      assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,OrdinaryVector))))
      val published=key(f,source)
      f.retarget(settings.profile,2L)
      assertEquals(f.fill(source,Limit),Installed)
      assertEquals(key(f,source),published)
      assert(search(f,Owner,source,SearchMode.Semantic,Some(OrdinaryVector)).nonEmpty)
    }
  }

  test("a fill leaves a claimed attempt for the same generation untouched") {
    fixture { f =>
      val id=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=claim(f,config)
      assert(f.withoutIndexInstall(f.archive.publishProblems(c,rows(c,2,OrdinaryVector))))
      val published=key(f,id)
      assert(history(f,published).last.stage.nonEmpty)
      for(_ <- 1 to 2) assertEquals(unchanged(f,published)(f.fill(id,Limit)),Stale)
    }
  }

  test("an owner rebuild and its replay preserve the jobless installed receipt") {
    fixture { f =>
      val (published,_)=legacy(f,config,1,OrdinaryVector)
      assertEquals(f.fill(published.session,Limit),Installed)
      val auth=f.transitionAuth
      val (_,owner)=AccountFixtures.session(auth,Owner)
      val preview=auth.previewOwnerReindex(owner)
      val envelope=chronicle.api.ClientEnvelope(UUID.randomUUID(),chronicle.api.Operation.ApplyOwnerReindex(preview.targetProfile,preview.selectionHash,true))
      unchanged(f,published) {
        val rebuild=auth.mutate(owner,envelope)
        assert(rebuild.isInstanceOf[chronicle.api.Result.OwnerReindexed])
        assertEquals(auth.mutate(owner,envelope),rebuild)
        assertEquals(f.fill(published.session,Limit),AlreadyInstalled)
      }
    }
  }

  test("an unexplained port conflict during ordinary preparation is still a fault") {
    fixture { f =>
      val id=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=claim(f,config)
      val trace=new Trace(PiecesCarry.WorkingSlots)
      var events=0
      val injected=RetrievalError("conflict","synthetic description conflict at the unchanged point")
      trace.beforeDescription=() => { events+=1; throw injected }
      val error=ProductCall.failed[StorageFailure](run => f.traceCarry(trace)(run()))(f.archive.publishProblems(c,rows(c,2,OrdinaryVector)))(assertEquals(events,1))
      assert(error.origin eq injected)
      assertEquals(error.failureClass,StorageFailureClass.Fault)
      assertEquals(head(f,id),None)
    }
  }

  test("a job's retry, reclaim, renewal and failure do not own a fill's stage") {
    fixture { f =>
      val (filled,original)=legacy(f,config,1,OrdinaryVector)
      val hooks=new PiecesFillFixture.Hooks
      val interrupted=new RuntimeException("pause after seal")
      var events=0
      hooks.committed=() => if(history(f,filled).lastOption.exists(_.state==State.Sealed)) { events+=1; throw interrupted }
      val failed=ProductCall.failed[RuntimeException](run => f.withFill(hooks)(run()))(f.fill(filled.session,Limit))(assertEquals(events,1))
      assert(failed eq interrupted)
      val sealedFill=history(f,filled).last
      assert(sealedFill.stage.nonEmpty && sealedFill.receipt.isEmpty)
      unchanged(f,filled) {
        val auth=f.transitionAuth
        val (_,owner)=AccountFixtures.session(auth,Owner)
        auth.mutate(owner,chronicle.api.ClientEnvelope(UUID.randomUUID(),chronicle.api.Operation.RetryJob(original.jobId)))
        val retried=claim(f,config)
        assert(f.archive.renew(retried,300))
        val claimProof=Some(ManifestAuthority(sealedFill.authority.build,Some(s"${retried.jobId}/${retried.runId}/${retried.fence}")))
        val token=sealedFill.stage.get
        val offered=f.read { reader =>
          val plan=reader.plan(PublicationPieces.Target.Published(filled.session,filled.candidate))
          val piece=reader.pieces(plan,0,1,PublicationPieces.Selection.Whole).head
          StagePart.Chunks(0,Vector(SessionProjection.pieceChunk(piece.value.chunk)),Vector(Some(piece.vector.widened.map(_.toDouble).toList)))
        }
        def refused(work: RetrievalUnit => Any): Unit =
          assertEquals(intercept[RetrievalError](f.joined((_,i) => work(i))).code,"stale-claim")
        refused(_.stagePart(token,offered)(claimProof))
        refused(_.sealStage(token,sealedFill.appended,sealedFill.checked)(claimProof))
        refused(_.installStage(token)(claimProof))
        f.archive.fail(retried,"test-fill-authority",IndexingStage.Publication)
        assertEquals(f.job(retried.jobId),JobState.Queued)
        assertEquals(f.verdict(retried.jobId),Some("test-fill-authority"))
      }
      assertEquals(f.fill(filled.session,Limit),Installed)
      val outcome=history(f,filled)
      assertEquals(outcome.size,1)
      assertEquals(outcome.last.copy(receipt=None),sealedFill)
    }
  }
}
