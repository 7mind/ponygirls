package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*

private[chronicle] object PiecesSweepContract {
  trait Store {
    def preparation: PiecesPreparationContract.Fixture
    def maintenance: StorageMaintenance
    def sweepOnly: Unit
    def logs: List[String]
    def purge(id: UUID): Unit
    def storedRows: Option[(Int,Int)]
    def backlog(namespace: PiecesCollection.Namespace): CollectionBacklog
    def restartSweep(): Unit
    def observeSweep[A](observe: String => Unit)(run: => A): A
  }
  trait Backend {
    def use(config: Config,budget: Int)(work: Store => Unit): Unit
  }
}

abstract class PiecesSweepContract(backend: PiecesSweepContract.Backend) extends munit.FunSuite {
  import PiecesPreparationContract.{Fixture as PreparationFixture,Marker,Owner,SwitchStop,claim,request,rows,searchLegacy}
  import PiecesPreparationJournal.*
  import PiecesSweepContract.Store

  override val munitTimeout=2.minutes
  private val config=Fixtures.config()
  private val publicationCount=PiecesPreparation.WorkingRows+23
  private val manyTags=publicationCount
  private val leaseVector=List(1.0,0.0,0.0)
  private val examinationBudget=32
  private val stopped=new RuntimeException("stop after checkpoint")
  protected enum Stop {
    case Draft, Leaf, Seal, Omission
    def reached(a: Attempt): Boolean = this match {
      case Draft => a.description.nonEmpty && a.stage.isEmpty
      case Leaf => a.stage.nonEmpty && a.appended.next>0 && a.state==State.Preparing
      case Seal => a.state==State.Sealed
      case Omission => a.state==State.NotIndexable
    }
  }
  private def history(f: PreparationFixture,key: Key): Vector[Attempt] = f.joined((j,_) => j.history(key))
  protected def hold(f: PreparationFixture,c: Claim,supplied: ProblemRows,stop: Stop): Attempt = {
    var seen=Option.empty[Attempt]
    val failure=intercept[RuntimeException] {
      f.afterCommit(() => history(f,Key(c.sessionId,f.staged(c))).lastOption.filter(stop.reached).foreach { a =>
        seen=Some(a)
        throw stopped
      })(f.archive.publishProblems(c,supplied))
    }
    assert(failure eq stopped,s"a committed checkpoint should stop this publication; got $failure: ${Option(failure.getCause)}")
    seen.get
  }
  private def publication(f: PreparationFixture,id: UUID): Key = Key(id,f.archive.session(Owner,id).view.generationId.get)
  private def hits(f: PreparationFixture,id: UUID): List[(chronicle.api.ContentView,UUID)] = searchLegacy(f.shared,id,Marker)
  private def pass(store: Store): Unit = store.maintenance.collectIndex.unsafeRunSync()
  private def stale(f: PreparationFixture,a: Attempt): Unit = {
    val refusal=intercept[RetrievalError] { f.joined { (_,index) =>
      a.stage match {
        case Some(token) => index.stageStatus(token)
        case None => index.applyDescription(a.description.get)
      }
    }}
    assertEquals(refusal.code,"stale-claim")
  }
  private def installed(f: PreparationFixture,key: Key): Unit = f.joined { (j,index) =>
    val a=j.history(key).last
    assertEquals(a.receipt,Some(Receipt.Installed(index.manifestHead(key.session.toString).get.pin)))
    assert(index.stageStatus(a.stage.get).installed.nonEmpty)
    val query=RetrievalQuery(SourceAdmission.Reader(Owner),"finding",RetrievalMode.Lexical,Vector.empty,false,0,10,
      EpochSeconds.fromInstant(MemoryStore.start),None,Some(SourceIds.of(Set(key.session.toString))))
    assert(index.search(query,None).hits.exists(_.id==key.session.toString))
  }

  for((stop,transition) <- List((Stop.Draft,"failed"),(Stop.Leaf,"fenced"),(Stop.Seal,"reclaimed")))
    test(s"a $transition job leaves retired and reclaimed $stop work") { backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(publicationCount,None,0)).sessionId
      val c=claim(f,config)
      val trace=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      var checkpoint=Option.empty[Attempt]
      f.traceCarry(trace) { checkpoint=Some(hold(f,c,rows(c,manyTags,leaseVector),stop)); true }
      val a=checkpoint.get
      val freshParts=trace.parts.count(_.parentFirst.isEmpty)
      if(stop==Stop.Seal) assert(freshParts>1)
      val keepLife=f.readIndex((p,_) => p.incarnation(id.toString))
      val before=store.storedRows
      if(stop!=Stop.Draft) before.foreach(counts => assert(counts._1>0))
      transition match {
        case "failed" => f.archive.fail(c,"model-timeout",IndexingStage.Publication)
        case "fenced" =>
          f.archive.fail(c,"model-timeout",IndexingStage.Publication)
          f.verifyOwners.mutate(Owner)(_.retryJob(c.jobId))
          val retried=claim(f,config)
          assertEquals(retried.runId,c.runId)
          assertNotEquals(retried.fence,c.fence)
        case "reclaimed" => f.expire(c); assertNotEquals(claim(f,config).fence,c.fence)
      }
      pass(store)
      stale(f,a)
      assertEquals(history(f,a.key).last.state,State.Abandoned)
      assertEquals(f.readIndex((p,_) => p.incarnation(id.toString)),keepLife)
      if(stop!=Stop.Draft) store.storedRows.foreach(counts => assertEquals(counts._1,0))
      val partsField="reclaimedParts=(\\d+)".r
      val reclaimed=store.logs.iterator.filter(_.startsWith("index collection:")).flatMap(line =>
        partsField.findFirstMatchIn(line.takeWhile(_!=';')).map(_.group(1).toInt)).sum
      assertEquals(reclaimed,freshParts)
      assertEquals(store.backlog(PiecesCollection.Namespace.Pieces).items,0L)
    }}

  for(stop <- List(Stop.Draft,Stop.Leaf,Stop.Seal,Stop.Omission))
    test(s"live $stop checkpoint survives maintenance and can switch") { backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(publicationCount,None,0)).sessionId
      val c=claim(f,config)
      val supplied=rows(c,manyTags,leaseVector)
      def inLimits(work: => Boolean): Boolean = if(stop==Stop.Omission) f.limitCount(0)(work) else work
      var a=Option.empty[Attempt]
      inLimits { a=Some(hold(f,c,supplied,stop)); true }
      val before=a.get
      pass(store)
      assertEquals(history(f,before.key).last,before)
      assert(!store.logs.exists(_.startsWith("pieces sweep:")))
      assert(inLimits(f.archive.publishProblems(c,supplied)))
      if(stop==Stop.Omission) {
        assert(history(f,before.key).last.receipt.exists(_.isInstanceOf[Receipt.NotIndexed]))
        assert(f.legacy(id,"finding").nonEmpty)
      } else installed(f,before.key)
      assertEquals(f.archive.session(Owner,id).view.generationId,Some(before.key.candidate))
    }}

  private enum Burst { case Tokens, Omissions }
  private def distinctRows(c: Claim,n: Int): ProblemRows = rows(c,1,List(1.0,n.toDouble/AttemptsPerCandidate,0.0))
  private def duplicates(f: PreparationFixture,c: Claim,kind: Burst,supplied: ProblemRows): Attempt = kind match {
    case Burst.Tokens => hold(f,c,supplied,Stop.Seal)
    case Burst.Omissions =>
      var attempt=Option.empty[Attempt]
      f.limitCount(0) { attempt=Some(hold(f,c,supplied,Stop.Omission)); true }
      attempt.get
  }
  private def invalidate(f: PreparationFixture,c: Claim,kind: Burst): Claim = kind match {
    case Burst.Tokens => f.archive.discardCheckpoints(c,IndexingStage.Embedding,0); c
    case Burst.Omissions => f.indexing(false); f.indexing(true); claim(f,config)
  }
  for(kind <- Burst.values)
    test(s"swept $kind do not fill the history and request numbers do not repeat") { backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      f.archive.ingest(Owner,request(2,None,0))
      var c=claim(f,config)
      val attempts=Vector.newBuilder[Attempt]
      val firstRows=distinctRows(c,0)
      for(n <- 0 until AttemptsPerCandidate+1) {
        val a=duplicates(f,c,kind,if(n==0) firstRows else distinctRows(c,n))
        attempts+=a
        c=invalidate(f,c,kind)
        pass(store)
      }
      val seen=attempts.result()
      assertEquals(seen.map(_.key).distinct,Vector(seen.head.key))
      assert(seen.zip(seen.tail).forall((a,b) => a.number<b.number && a.request!=b.request))
      if(kind==Burst.Tokens) {
        stale(f,seen.head)
        assertEquals(store.backlog(PiecesCollection.Namespace.Pieces).items,0L)
      }
      assert(f.archive.publishProblems(c,if(kind==Burst.Tokens) firstRows else rows(c,1,leaseVector)))
      val current=history(f,seen.head.key).last
      assert(current.number>seen.last.number)
      if(kind==Burst.Tokens) assertEquals(current.version,seen.head.version)
      installed(f,seen.head.key)
    }}

  test("alternating content keeps both exact replacement tokens across collection") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    f.archive.ingest(Owner,request(2,None,0))
    val c=claim(f,config)
    val a=distinctRows(c,1)
    val b=distinctRows(c,2)
    val seen=Vector(a,b,a,b).map { supplied =>
      val attempt=hold(f,c,supplied,Stop.Seal)
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      pass(store)
      stale(f,attempt)
      assertEquals(store.backlog(PiecesCollection.Namespace.Pieces).items,0L)
      attempt
    }
    assertEquals(seen(0).version,seen(2).version)
    assertEquals(seen(1).version,seen(3).version)
    assertNotEquals(seen(0).version,seen(1).version)
    assert(f.archive.publishProblems(c,a))
    assertEquals(history(f,seen.head.key).last.version,seen.head.version)
    installed(f,seen.head.key)
  }}

  test("a burst without maintenance still refuses when every history slot is open") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    f.archive.ingest(Owner,request(2,None,0))
    var c=claim(f,config)
    for(n <- 0 until AttemptsPerCandidate) {
      duplicates(f,c,Burst.Tokens,distinctRows(c,n))
      c=invalidate(f,c,Burst.Tokens)
    }
    val failure=intercept[StorageFailure](f.archive.publishProblems(c,rows(c,1,List(0.0,1.0,0.0))))
    assertEquals(failure.failureClass,StorageFailureClass.UnitTooLarge)
    assert(Option(failure.getCause).exists { case d: DomainError => d.detail.contains("history is full"); case _ => false })
  }}

  test("lease expiry alone leaves the same running attempt intact") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    f.archive.ingest(Owner,request(2,None,0))
    val c=claim(f,config)
    val supplied=rows(c,1,leaseVector)
    val a=hold(f,c,supplied,Stop.Seal)
    val sealedStatus=f.joined((_,i) => i.stageStatus(a.stage.get))
    f.expire(c)
    pass(store)
    assertEquals(history(f,a.key).last,a)
    assertEquals(f.joined((_,i) => i.stageStatus(a.stage.get)),sealedStatus)
    val newClaim=claim(f,config)
    assertNotEquals(newClaim.fence,c.fence)
    pass(store)
    stale(f,a)
    assert(f.archive.publishProblems(newClaim,supplied))
    installed(f,a.key)
  }}

  test("an interrupted fill of the still-published generation resumes its checkpoint") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    val id=f.archive.ingest(Owner,request(3,None,0)).sessionId
    val c=claim(f,config)
    assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,1,leaseVector))))
    val key=Key(id,f.archive.session(Owner,id).view.generationId.get)
    val hooks=new PiecesFillFixture.Hooks
    hooks.committed=() => if(history(f,key).lastOption.exists(_.state==State.Sealed)) throw stopped
    assert(intercept[RuntimeException](f.withFill(hooks)(f.fill(id,RetrievalUnit.MaxManifestPieces))) eq stopped)
    val a=history(f,key).last
    assertEquals(a.binding.origin,Origin.PublishedFill)
    pass(store)
    assertEquals(history(f,key).last,a)
    assertEquals(f.fill(id,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Installed)
    assertEquals(history(f,key).last.copy(receipt=None),a)
    installed(f,key)
  }}

  test("a fill omission can finish when its planned incarnation was never created") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    val original=request(1,None,0)
    val untagged=original.copy(metadata=original.metadata.copy(project=None,gitBranch=None,startedAt=None,tags=Nil))
    val id=f.archive.ingest(Owner,untagged).sessionId
    val c=claim(f,config)
    assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,0,leaseVector))))
    val key=Key(id,f.archive.session(Owner,id).view.generationId.get)
    val absent=f.readIndex((i,_) => i.incarnation(id.toString))
    assert(!absent.live)
    val hooks=new PiecesFillFixture.Hooks
    hooks.refuseLeaf=true
    var saved=Option.empty[Attempt]
    hooks.committed=() => if(saved.isEmpty) {
      history(f,key).lastOption.filter(_.reason.contains(Reason.Piece)).foreach { a =>
        assertEquals(a.binding.indexed.map(_.incarnation),Some(absent.copy(live=true)))
        assertEquals(a.binding.indexed.map(_.pairCount),Some(0))
        assertEquals(f.readIndex((i,_) => i.incarnation(id.toString)),absent)
        saved=Some(a)
        pass(store)
      }
    }
    val outcome=f.withFill(hooks)(f.fill(id,RetrievalUnit.MaxManifestPieces))
    assertEquals(outcome,PiecesFill.Outcome.NotIndexed(Reason.Piece))
    val receipt=saved.get.copy(receipt=Some(Receipt.NotIndexed(None,absent)))
    assertEquals(history(f,key),Vector(receipt))

    def publishLegacy(previous: Int): Key = {
      val next=request(1,Some(untagged.source),previous)
      f.archive.ingest(Owner,next.copy(metadata=untagged.metadata))
      val claimNext=claim(f,config)
      assert(f.withoutPreparation(f.archive.publishProblems(claimNext,rows(claimNext,0,leaseVector))))
      Key(id,f.archive.session(Owner,id).view.generationId.get)
    }
    val later=publishLegacy(1)
    hooks.committed=() => if(history(f,later).lastOption.exists(_.reason.contains(Reason.Piece))) throw stopped
    assert(intercept[RuntimeException](f.withFill(hooks)(f.fill(id,RetrievalUnit.MaxManifestPieces))) eq stopped)
    val unfinished=history(f,later).last
    assertEquals(unfinished.receipt,None)
    publishLegacy(2)
    pass(store)
    assertEquals(history(f,later),Vector(unfinished.retired(false)))
    store.sweepOnly
    assertEquals(history(f,key),Vector.empty)
    assertEquals(history(f,later),Vector.empty)
  }}

  test("a pending switch overtaken by sweep of its detached seal is a writer conflict") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
    val before=f.archive.session(Owner,id).view
    val c=claim(f,config)
    val supplied=rows(c,1,leaseVector)
    var prepared=Option.empty[Attempt]
    val failure=intercept[StorageFailure] {
      f.afterCommit(() => if(prepared.isEmpty) {
        val key=Key(id,f.staged(c))
        history(f,key).lastOption.filter(_.state==State.Sealed).foreach { a =>
          prepared=Some(a)
          f.joined((_,i) => i.purgeManifest(id.toString,a.binding.indexed.get.incarnation))
          store.sweepOnly
        }
      })(f.archive.publishProblems(c,supplied))
    }
    assertEquals(failure.failureClass,StorageFailureClass.ConflictWithWriter)
    val a=prepared.get
    assertEquals(history(f,a.key),Vector(a))
    assertEquals(f.archive.session(Owner,id).view,before)
    assertEquals(f.readIndex((i,_) => i.manifestHead(id.toString)),None)
    assert(f.archive.publishProblems(c,supplied))
    val done=history(f,a.key).last
    assert(done.number>a.number)
    assertEquals(history(f,a.key).head,a)
    pass(store)
    stale(f,a)
    assertEquals(history(f,a.key),Vector(done))
    installed(f,a.key)
  }}

  test("purge has already invalidated a detached stage; the sweep calls neither port abandonment") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
    val c=claim(f,config)
    val a=hold(f,c,rows(c,1,leaseVector),Stop.Seal)
    store.purge(id)
    stale(f,a)
    val writes=Vector.newBuilder[String]
    store.observeSweep(op => if(op.startsWith("abandon")) writes+=op) {
      pass(store)
      store.sweepOnly
    }
    assertEquals(writes.result(),Vector.empty)
    assertEquals(history(f,a.key),Vector.empty)
    assertEquals(store.backlog(PiecesCollection.Namespace.Pieces).items,0L)
  }}

  for(hasInstalled <- List(false,true)) test(s"omission withdrawal with installed predecessor=$hasInstalled handles an older draft") {
    backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val request1=request(publicationCount,None,0)
      val id=f.archive.ingest(Owner,request1).sessionId
      var c=claim(f,config)
      val predecessor=Option.when(hasInstalled) {
        assert(f.archive.publishProblems(c,rows(c,1,leaseVector)))
        val key=publication(f,id)
        f.archive.ingest(Owner,request(publicationCount,Some(request1.source),1))
        c=claim(f,config)
        key
      }
      val supplied=rows(c,manyTags,leaseVector)
      val a=hold(f,c,supplied,Stop.Draft)
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      assert(f.limitCount(0)(f.archive.publishProblems(c,supplied)))
      val before=f.readIndex((i,_) => i.incarnation(id.toString))
      assertEquals(before.live,!hasInstalled)
      val writes=Vector.newBuilder[String]
      store.observeSweep(op => if(op.startsWith("abandon")) writes+=op)(pass(store))
      assertEquals(writes.result(),if(hasInstalled) Vector.empty else Vector("abandonDescription"))
      stale(f,a)
      assert(!history(f,a.key).exists(_.number==a.number))
      val omitted=history(f,a.key).last
      assert(omitted.receipt.exists(_.isInstanceOf[Receipt.NotIndexed]))
      assertEquals(f.readIndex((i,_) => i.incarnation(id.toString)),before)
      predecessor.foreach(key => assertEquals(history(f,key),Vector.empty))
      f.archive.ingest(Owner,request(publicationCount,Some(request1.source),if(hasInstalled) 2 else 1))
      val next=claim(f,config)
      assert(f.archive.publishProblems(next,rows(next,1,leaseVector)))
      store.sweepOnly
      assertEquals(history(f,a.key),Vector.empty)
      installed(f,publication(f,id))
    }
  }

  test("a claimed omission can still switch after it outlives its incarnation") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    val first=request(1,None,0)
    val id=f.archive.ingest(Owner,first).sessionId
    val parent=claim(f,config)
    assert(f.archive.publishProblems(parent,rows(parent,1,leaseVector)))
    val oldLife=f.readIndex((i,_) => i.incarnation(id.toString))
    f.archive.ingest(Owner,request(1,Some(first.source),1))
    val c=claim(f,config)
    var saved=Option.empty[(Attempt,DescriptionToken)]
    assert(f.refuseSingleton(f.afterCommit(() => if(saved.isEmpty) {
      val key=Key(id,f.staged(c))
      history(f,key).lastOption.filter(_.reason.contains(Reason.Piece)).foreach { a =>
        val draft=f.joined { (_,index) =>
          index.purgeManifest(id.toString,oldLife)
          val fresh=index.createIncarnation(id.toString,Incarnation(oldLife.epoch+1,false))(true)
          index.beginDescription(DescriptionSpec(id.toString,fresh,DescriptionTarget.Install("foreign",None,Set(Owner)),
            "foreign",ManifestDescription(Vector.empty,Set.empty,true,false,None),1))
        }
        saved=Some((a,draft))
        store.sweepOnly
        assertEquals(history(f,key).last,a)
      }
    })(f.archive.publishProblems(c,rows(c,1,leaseVector)))))
    val (a,draft)=saved.get
    assertEquals(history(f,a.key).last.receipt,Some(Receipt.NotIndexed(None,draft.incarnation)))
    assertEquals(f.joined((_,i) => i.appendDescription(draft,0,Vector(SessionProjection.Keys.publishedTag.pair("foreign")))),1)
  }}

  test("a refusing port rolls back retirement, but head collection runs and the pass fails") { backend.use(config,examinationBudget) { store =>
    val f=store.preparation
    f.archive.ingest(Owner,request(2,None,0))
    val c=claim(f,config)
    val a=hold(f,c,rows(c,1,leaseVector),Stop.Seal)
    f.archive.fail(c,"model-timeout",IndexingStage.Publication)
    val extra=request(1,None,0)
    f.archive.ingest(Owner,extra)
    f.archive.ingest(Owner,request(2,Some(extra.source),1))
    val before=f.readIndex((_,h) => h.collectionCheckpoint)
    assert(store.backlog(PiecesCollection.Namespace.Heads).items>0)
    val refusal=RetrievalError("conflict","planted after abandonment")
    val seen=intercept[RetrievalError] {
      store.observeSweep(op => if(op=="abandonStage") throw refusal)(pass(store))
    }
    assert(seen eq refusal)
    assertEquals(history(f,a.key).last,a)
    assert(f.joined((_,i) => i.stageStatus(a.stage.get)).verification.exists(_.sealedVersion))
    assert(f.readIndex((_,h) => h.collectionCheckpoint)>before)
    assertEquals(store.backlog(PiecesCollection.Namespace.Heads).items,0L)
    assertEquals(store.logs.count(line => line.startsWith("pieces sweep:") && line.contains(a.key.session.toString)),1)
    assertEquals(store.logs.count(_.startsWith("index collection:")),1)
    pass(store)
    stale(f,a)
  }}

  test("the cursor wraps past live rows within the examination budget and a new sweep starts over") { backend.use(config,2) { store =>
    val f=store.preparation
    val batch=Vector.fill(5) {
      f.archive.ingest(Owner,request(2,None,0))
      val c=claim(f,config)
      (c,hold(f,c,rows(c,1,leaseVector),Stop.Seal))
    }.sortBy(_._2.key.session.toString)
    def dead(i: Int): Unit = f.archive.fail(batch(i)._1,"model-timeout",IndexingStage.Publication)
    def retired: Set[Int] = batch.indices.filter(i => history(f,batch(i)._2.key).last.state==State.Abandoned).toSet
    dead(1); dead(4)
    pass(store)
    assertEquals(retired,Set(1))
    dead(0)
    store.restartSweep()
    pass(store)
    assertEquals(retired,Set(0,1))
    dead(2)
    pass(store)
    assertEquals(retired,Set(0,1,4))
    dead(3)
    pass(store)
    assertEquals(retired,batch.indices.toSet)
    batch.foreach((_,a) => stale(f,a))
  }}

  test("open retirement and receipt pruning each make progress with a one-item budget across restart and wrap") {
    backend.use(config,1) { store =>
      val f=store.preparation
      val ordered=Vector.fill(3) {
        val original=request(2,None,0)
        val id=f.archive.ingest(Owner,original).sessionId
        val c=claim(f,config)
        assert(f.archive.publishProblems(c,rows(c,1,leaseVector)))
        (original,publication(f,id))
      }.sortBy(_._2.session.toString)
      val (_,keeper)=ordered(1)
      val retained=history(f,keeper)
      val dead=Vector(ordered.head,ordered.last).map { (original,key) =>
        f.archive.ingest(Owner,request(2,Some(original.source),1))
        val newer=claim(f,config)
        assert(f.archive.publishProblems(newer,rows(newer,1,leaseVector)))
        key
      }
      val open=Vector.fill(2) {
        f.archive.ingest(Owner,request(2,None,0))
        val c=claim(f,config)
        (c,hold(f,c,rows(c,1,leaseVector),Stop.Seal))
      }.sortBy(_._2.key.session.toString)
      open.foreach((c,_) => f.archive.fail(c,"model-timeout",IndexingStage.Publication))
      val pending=open.map(_._2)
      store.sweepOnly
      assertEquals(history(f,dead.head),Vector.empty)
      assert(history(f,dead.last).nonEmpty)
      assertEquals(history(f,pending.head.key).last.state,State.Abandoned)
      assertEquals(history(f,pending.last.key).last,pending.last)
      store.restartSweep()
      store.sweepOnly
      assertEquals(history(f,pending.last.key).last.state,State.Abandoned)
      store.sweepOnly
      assertEquals(history(f,dead.last),Vector.empty)
      assertEquals(history(f,keeper),retained)
      assert(hits(f,keeper.session).nonEmpty)
    }
  }

  test("a filled receipt survives ingest, but a legacy-only successor makes it obsolete without changing its pin") {
    backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      val first=claim(f,config)
      assert(f.withoutPreparation(f.archive.publishProblems(first,rows(first,1,leaseVector))))
      val old=Key(id,f.archive.session(Owner,id).view.generationId.get)
      assertEquals(f.fill(id,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Installed)
      val receipt=history(f,old).last
      val oldHead=f.readIndex((i,_) => i.manifestHead(id.toString))
      f.indexing(false)
      pass(store)
      assertEquals(history(f,old),Vector(receipt))
      f.indexing(true)
      f.archive.ingest(Owner,request(2,Some(original.source),1))
      pass(store)
      assertEquals(history(f,old),Vector(receipt))
      val next=claim(f,config)
      assert(f.withoutPreparation(f.archive.publishProblems(next,rows(next,1,leaseVector))))
      assertEquals(f.fill(id,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Stale)
      val verifier=new SearchVerify(f.verifyLane(f.archive,config),IO.unit)
      def verify(): (Boolean,Vector[String]) = {
        val findings=Vector.newBuilder[String]
        val clean=SearchVerify.reporting(line => { findings+=line; () })(verifier.run(true,_)).unsafeRunSync()
        (clean,findings.result())
      }
      val before=verify()
      assert(!before._1)
      val refusal=intercept[DomainError](hits(f,id)).code
      pass(store)
      assertEquals(history(f,old),Vector.empty)
      assertEquals(f.readIndex((i,_) => i.manifestHead(id.toString)),oldHead)
      assertEquals(f.fill(id,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Stale)
      assertEquals(verify(),before)
      assertEquals(intercept[DomainError](hits(f,id)).code,refusal)
    }
  }

  test("rollback of a switch or tombstone leaves the current receipt and a later purge does not affect a neighbor") {
    backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      val c=claim(f,config)
      assert(f.archive.publishProblems(c,rows(c,1,leaseVector)))
      val key=publication(f,id)
      val receipt=history(f,key)
      val neighbor=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val other=claim(f,config)
      assert(f.archive.publishProblems(other,rows(other,1,leaseVector)))
      val neighborHits=hits(f,neighbor)
      assert(neighborHits.nonEmpty)
      f.archive.ingest(Owner,request(2,Some(original.source),1))
      val next=claim(f,config)
      assert(!f.expireAtCompletion(next)(f.archive.publishProblems(next,rows(next,1,leaseVector))))
      val failure=intercept[RuntimeException] {
        f.verifyOwners.mutate(Owner) { unit => assert(unit.purge(id)); throw stopped }
      }
      assert(failure eq stopped)
      pass(store)
      assertEquals(publication(f,id),key)
      assertEquals(history(f,key),receipt)
      assert(hits(f,id).nonEmpty)
      store.purge(id)
      pass(store)
      assertEquals(history(f,key),Vector.empty)
      assertEquals(hits(f,id),Nil)
      assertEquals(hits(f,neighbor),neighborHits)
    }
  }

  for(fill <- List(false,true); supersede <- List(false,true))
    test(s"lost ${if(fill) "fill" else "switch"} commit answer after supersession=$supersede") {
      backend.use(config,examinationBudget) { store =>
        val f=store.preparation
        val original=request(2,None,0)
        val id=f.archive.ingest(Owner,original).sessionId
        val c=claim(f,config)
        if(fill) assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,1,leaseVector))))
        var observed=Option.empty[Key]
        val lost=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("commit answer lost"))
        def afterCommit(): Unit = if(observed.isEmpty) {
          val key=publication(f,id)
          observed=Some(key)
          assert(history(f,key).last.receipt.nonEmpty)
          if(supersede) {
            f.archive.ingest(Owner,request(2,Some(original.source),1))
            val next=claim(f,config)
            assert(f.archive.publishProblems(next,rows(next,1,leaseVector)))
          }
          store.sweepOnly
          throw lost
        }
        val hooks=new PiecesFillFixture.Hooks
        hooks.committed=() => if(f.readIndex((i,_) => i.manifestHead(id.toString)).nonEmpty) afterCommit()
        def run(): Boolean = if(fill)
          f.withFill(hooks)(f.fill(id,RetrievalUnit.MaxManifestPieces))==PiecesFill.Outcome.Installed
        else f.atSwitch(SwitchStop.Committed)(() => afterCommit())(f.archive.publishProblems(c,rows(c,1,leaseVector)))
        if(supersede) {
          val refused=intercept[StorageFailure](run())
          assert(refused eq lost)
          assertEquals(history(f,observed.get),Vector.empty)
          assertNotEquals(publication(f,id),observed.get)
        } else {
          assert(run())
          assertEquals(publication(f,id),observed.get)
          assert(history(f,observed.get).last.receipt.nonEmpty)
        }
        if(fill) assertEquals(hooks.observations,1)
        assert(hits(f,id).nonEmpty)
      }
    }

  test("an omission prunes detached replacements beyond its predecessor without changing index state") {
    backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      val first=claim(f,config)
      val a=hold(f,first,distinctRows(first,1),Stop.Seal)
      val token=a.stage.get
      def replacement() = f.joined((j,_) => j.replacement(a.key,false,token.version,token.incarnation))
      f.archive.discardCheckpoints(first,IndexingStage.Embedding,0)
      store.sweepOnly
      stale(f,a)
      assert(f.archive.publishProblems(first,distinctRows(first,2)))
      f.archive.ingest(Owner,request(2,Some(original.source),1))
      val second=claim(f,config)
      assert(f.archive.publishProblems(second,distinctRows(second,3)))
      val b=publication(f,id)
      store.sweepOnly
      store.sweepOnly
      assert(!history(f,a.key).exists(_.receipt.nonEmpty))
      assertEquals(replacement().flatMap(_.stage),Some(token))
      assertEquals(history(f,b).last.binding.indexed.get.incarnation,token.incarnation)

      val neighbor=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val nearby=claim(f,config)
      assert(f.archive.publishProblems(nearby,rows(nearby,1,leaseVector)))
      val neighborHits=hits(f,neighbor)
      assert(neighborHits.nonEmpty)
      f.archive.ingest(Owner,request(2,Some(original.source),2))
      val third=claim(f,config)
      assert(f.limitCount(0)(f.archive.publishProblems(third,rows(third,1,leaseVector))))
      val c=publication(f,id)
      val omission=history(f,c).last
      assert(omission.receipt.exists {
        case Receipt.NotIndexed(Some(detached),_) => detached.incarnation==token.incarnation
        case _ => false
      })
      val before=f.readIndex((i,_) => (PiecesSwitch.point(i,id.toString),PiecesSwitch.point(i,neighbor.toString)))
      val backlog=store.backlog(PiecesCollection.Namespace.Pieces)
      val writes=Vector.newBuilder[String]
      store.observeSweep(op => { writes+=op; () }) {
        store.sweepOnly
        assertEquals(replacement(),None)
        store.sweepOnly
      }
      assertEquals(history(f,a.key),Vector.empty)
      assertEquals(writes.result(),Vector.empty)
      assertEquals(publication(f,id),c)
      assertEquals(history(f,c).last,omission)
      assertEquals(f.readIndex((i,_) => (PiecesSwitch.point(i,id.toString),PiecesSwitch.point(i,neighbor.toString))),before)
      assertEquals(store.backlog(PiecesCollection.Namespace.Pieces),backlog)
      assertEquals(hits(f,neighbor),neighborHits)

      f.archive.ingest(Owner,request(2,Some(original.source),3))
      val fourth=claim(f,config)
      assert(f.archive.publishProblems(fourth,rows(fourth,1,leaseVector)))
      val next=publication(f,id)
      installed(f,next)
      assert(history(f,next).last.binding.indexed.get.incarnation.epoch>token.incarnation.epoch)
    }
  }

  test("a detached historical replacement without a pending source notice stays named") {
    backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      val c=claim(f,config)
      val a=hold(f,c,distinctRows(c,1),Stop.Seal)
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      store.sweepOnly
      assert(f.archive.publishProblems(c,distinctRows(c,2)))
      f.archive.ingest(Owner,request(2,Some(original.source),1))
      val next=claim(f,config)
      assert(f.archive.publishProblems(next,rows(next,1,leaseVector)))
      store.sweepOnly
      store.sweepOnly
      assert(!history(f,a.key).exists(_.receipt.nonEmpty))

      // The old worklist is already drained. Model the post-upgrade state with no wake by moving only the fence.
      val token=a.stage.get
      f.joined((_,index) => index.purgeManifest(id.toString,token.incarnation))
      store.restartSweep()
      pass(store)
      assertEquals(history(f,a.key),Vector(a.retired(true)))
      assertEquals(f.joined((j,_) => j.replacement(a.key,false,token.version,token.incarnation)),Some(a.retired(true)))
    }
  }

  test("a tombstone prunes an already-retired replacement only after its detach commits") {
    backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,config)
      val a=hold(f,c,rows(c,1,leaseVector),Stop.Seal)
      val token=a.stage.get
      def anchor() = f.joined((j,_) => j.replacement(a.key,false,token.version,token.incarnation))
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      store.sweepOnly
      assertEquals(anchor(),Some(a.retired(true)))
      val failure=intercept[RuntimeException] {
        f.verifyOwners.mutate(Owner) { unit => assert(unit.purge(id)); throw stopped }
      }
      assert(failure eq stopped)
      store.sweepOnly
      assertEquals(anchor(),Some(a.retired(true)))
      store.purge(id)
      val before=f.readIndex((i,_) => PiecesSwitch.point(i,id.toString))
      assert(!before.life.live && before.life.epoch>token.incarnation.epoch)
      store.sweepOnly
      assertEquals(anchor(),None)
      assertEquals(history(f,a.key),Vector.empty)
      assertEquals(f.readIndex((i,_) => PiecesSwitch.point(i,id.toString)),before)
    }
  }

  test("a budget-one sweep preserves the ordinal of a detached latest replacement across restart") {
    backend.use(config,1) { store =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      val first=claim(f,config)
      assert(f.archive.publishProblems(first,rows(first,1,leaseVector)))
      val predecessor=publication(f,id)
      f.archive.ingest(Owner,request(2,Some(original.source),1))
      val second=claim(f,config)
      assert(f.archive.publishProblems(second,rows(second,1,leaseVector)))
      val current=publication(f,id)
      val receipt=history(f,current)
      f.archive.ingest(Owner,request(2,Some(original.source),2))
      val returning=claim(f,config)
      val supplied=rows(returning,1,leaseVector)
      val a=hold(f,returning,supplied,Stop.Seal)
      val token=a.stage.get
      def anchor() = f.joined((j,_) => j.replacement(a.key,false,token.version,token.incarnation))
      f.archive.discardCheckpoints(returning,IndexingStage.Embedding,0)
      store.sweepOnly
      assertEquals(history(f,predecessor),Vector.empty)
      assertEquals(anchor(),Some(a.retired(true)))

      // Move only the pieces incarnation: the current legacy receipt and the returning staged UUID stay put.
      f.joined((_,index) => index.purgeManifest(id.toString,token.incarnation))
      val trace=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      trace.readCommitted=() => {
        trace.readCommitted=() => ()
        store.sweepOnly
        store.restartSweep()
        (1 to 5).foreach(_ => store.sweepOnly)
      }
      val refusal=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(returning,supplied)))
      assertEquals(refusal.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(history(f,current),receipt)
      assertEquals(anchor(),None)
      assertEquals(history(f,a.key),Vector(a.retired(false)))
      assert(f.archive.publishProblems(returning,supplied))
      val next=history(f,a.key).last
      assert(next.number>a.number && next.request!=a.request)
      installed(f,a.key)
    }
  }

  test("a source whose incarnation keeps moving cannot monopolize budget-one anchor pruning") {
    backend.use(config,1) { store =>
      val f=store.preparation
      val ordered=Vector.fill(2) {
        val original=request(2,None,0)
        f.archive.ingest(Owner,original).sessionId -> original
      }.sortBy(_._1.toString)
      val (moving,movingSource)=ordered.head
      val (waiting,waitingSource)=ordered.last
      val retired=Vector.fill(2) {
        val c=claim(f,config)
        if(c.sessionId==waiting) {
          val a=hold(f,c,distinctRows(c,1),Stop.Seal)
          f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
          store.sweepOnly
          assert(f.archive.publishProblems(c,distinctRows(c,2)))
          Some(a)
        } else {
          assertEquals(c.sessionId,moving)
          assert(f.archive.publishProblems(c,rows(c,1,leaseVector)))
          None
        }
      }.flatten.head
      val token=retired.stage.get
      def anchor() = f.joined((j,_) => j.replacement(retired.key,false,token.version,token.incarnation))
      def switch(original: chronicle.api.IngestRequest,previous: Int,omit: Boolean): Unit = {
        f.archive.ingest(Owner,request(2,Some(original.source),previous))
        val c=claim(f,config)
        def publish() = f.archive.publishProblems(c,rows(c,1,leaseVector))
        assert(if(omit) f.limitCount(0)(publish()) else publish())
      }
      switch(movingSource,1,false)
      store.sweepOnly // Only the moving source is noticed, and its installed row begins the anchor walk.
      switch(waitingSource,1,true)
      val omission=history(f,publication(f,waiting)).last
      assertEquals(anchor(),Some(retired.retired(true)))
      for(pass <- 0 until 4) {
        val previous=2+pass*3
        val before=f.readIndex((i,_) => i.incarnation(moving.toString))
        switch(movingSource,previous,false)
        switch(movingSource,previous+1,false)
        switch(movingSource,previous+2,true)
        assert(f.readIndex((i,_) => i.incarnation(moving.toString)).epoch>before.epoch)
        store.sweepOnly
      }
      assertEquals(anchor(),None)
      assertEquals(history(f,publication(f,waiting)).last,omission)
    }
  }

  test("the first publication withdrawing its own headless draft leaves its older detached replacement") {
    backend.use(config,examinationBudget) { store =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(publicationCount,None,0)).sessionId
      val c=claim(f,config)
      val older=hold(f,c,rows(c,manyTags,List(0.0,1.0,0.0)),Stop.Seal)
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      store.sweepOnly
      val draftRows=rows(c,manyTags,leaseVector)
      val draft=hold(f,c,draftRows,Stop.Draft)
      assertEquals(draft.key,older.key)
      val token=older.stage.get
      assertEquals(draft.description.get.incarnation,token.incarnation)
      assert(f.refuseSingleton(f.archive.publishProblems(c,draftRows)))
      val first=publication(f,id)
      assertEquals(first,older.key)
      val omission=history(f,first).last
      assert(omission.receipt.exists {
        case Receipt.NotIndexed(Some(detached),_) => detached.incarnation==token.incarnation && detached.pin.isEmpty
        case _ => false
      })
      pass(store)
      assertEquals(history(f,first),Vector(omission))
      assertEquals(f.joined((j,_) => j.replacement(older.key,false,token.version,token.incarnation)),Some(older.retired(true)))
    }
  }

  for(stop <- List(Stop.Draft,Stop.Seal); stagedFirst <- List(false,true))
    test(s"never-published $stop leaves a named residual after stage deletion first=$stagedFirst") {
      backend.use(config,examinationBudget) { store =>
        val f=store.preparation
        val id=f.archive.ingest(Owner,request(publicationCount,None,0)).sessionId
        val c=claim(f,config)
        val a=hold(f,c,rows(c,manyTags,leaseVector),stop)
        f.archive.fail(c,"model-timeout",IndexingStage.Publication)
        if(stagedFirst) f.sweep(c)
        else assertEquals(f.staged(c),a.key.candidate)
        store.sweepOnly
        if(!stagedFirst) f.sweep(c)
        intercept[NoSuchElementException](f.staged(c))
        store.restartSweep()
        pass(store)
        assertEquals(f.archive.session(Owner,id).view.generationId,None)
        assertEquals(history(f,a.key),Vector(a.retired(stop==Stop.Seal)))
        assertEquals(f.joined((j,_) => j.openCount(a.key)),0)
        stale(f,a)
      }
    }

  test("verification is clean and the installed parent's earlier retired work does not prevent carry") {
    val settings=PiecesCarryFixture.config
    backend.use(settings,examinationBudget) { store =>
      import PiecesCarryFixture.{Line,OrdinaryVector,Trace}
      val f=store.preparation
      val count=620
      val line=new Line(f,settings,OrdinaryVector,Vector(count,count+30,count+31),true)
      val parent=line.next(1)
      val supplied=line.root(parent,count,Vector(0,110,156,279,310,602))
      val changed=new ProblemRows {
        def parent: Option[PublicationParent] = supplied.parent
        def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = supplied.passages(from)(write)
        def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit =
          supplied.pieces(from,stored)((step,parts) => write(step,parts.map(_.copy(embedded=ProblemRows.Embedded.Accepted(List(0.0,1.0,0.0))))))
      }
      val earlier=hold(f,parent,changed,Stop.Seal)
      f.archive.discardCheckpoints(parent,IndexingStage.Embedding,0)
      pass(store)
      stale(f,earlier)
      assert(f.archive.publishProblems(parent,supplied))
      val pin=line.head.get.pin
      assert(history(f,earlier.key).last.receipt.contains(Receipt.Installed(pin)))
      assertNotEquals(earlier.version,Some(pin.version))
      assert(f.joined((j,_) => j.replacement(earlier.key,false,earlier.stage.get.version,earlier.stage.get.incarnation))
        .exists(_.state==State.Abandoned))
      val child=line.next(2)
      val trace=new Trace(PiecesCarry.WorkingSlots)
      assert(f.traceCarry(trace)(f.archive.publishProblems(child,line.child(child,count+30,Vector(0,491,628),Vector(110 until 156,279 until 310)))))
      assert(trace.begins.exists(_.parent.contains(pin)))
      assert(trace.parts.exists(_.parentFirst.nonEmpty))
      val successor=Key(child.sessionId,f.archive.session(Owner,child.sessionId).view.generationId.get)
      pass(store)
      assert(!history(f,earlier.key).exists(_.receipt.nonEmpty))
      assert(f.joined((j,_) => j.replacement(earlier.key,false,earlier.stage.get.version,earlier.stage.get.incarnation))
        .exists(_.state==State.Abandoned))
      installed(f,successor)
      val lines=Vector.newBuilder[String]
      val verifier=new SearchVerify(f.verifyLane(f.archive,settings),IO.unit)
      assert(SearchVerify.reporting(line => { lines+=line; () })(verifier.run(true,_)).unsafeRunSync())

      store.sweepOnly
      val omit=line.next(3)
      assert(f.limitCount(0)(f.archive.publishProblems(omit,line.root(omit,count+31,Vector(0,491,628)))))
      store.sweepOnly
      val token=earlier.stage.get
      assertEquals(f.joined((j,_) => j.replacement(earlier.key,false,token.version,token.incarnation)),None)
    }
  }

}
