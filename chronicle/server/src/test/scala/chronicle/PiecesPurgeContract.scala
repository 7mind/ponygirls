package chronicle

import chronicle.api.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.{CountDownLatch,Future,TimeUnit}
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

abstract class PiecesPurgeContract extends munit.FunSuite {
  import PiecesPreparationJournal.{Attempt,Key,Receipt,State}
  import UploadFixtures.*

  override val munitTimeout=2.minutes
  protected val owner="a"
  protected def config: Config = Fixtures.config().copy(indexingPolicy=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true))
  protected enum Stop { case Sealed, Switched, HeadWrite, PartWrite }
  protected final class Hooks {
    private val point=new ThreadLocal[(Stop,() => Boolean,() => Unit)]
    def at[A](stop: Stop,ready: () => Boolean,pause: () => Unit)(run: => A): A = {
      point.set((stop,ready,pause))
      try run finally point.remove()
    }
    def reached(stops: Stop*): Unit = Option(point.get()).filter(p => stops.contains(p._1)).foreach { p =>
      point.remove()
      if(p._2()) p._3() else point.set(p)
    }
  }
  protected trait Store {
    def setup: Config
    def archive: SessionArchive & SessionReads
    def index: SearchUnits
    def accounts: AccountUnits
    def mutations: OwnerMutations
    def auth: Auth
    def uploads: UploadStore
    def epochs: (Long,Long)
    def history(key: Key): Vector[Attempt]
    def candidate(claim: Claim): Option[UUID]
    def hooks: Hooks
    def publicationAt(stop: Stop,ready: () => Boolean)(publish: => Boolean)(observe: => Unit): Boolean = {
      val paused=new CountDownLatch(1)
      val release=new CountDownLatch(1)
      val (_,publishing)=UploadHooks.started("publication beside purge") {
        hooks.at(stop,ready,() => { paused.countDown(); await(release) })(publish)
      }
      try {
        awaitStop(paused,publishing)
        observe
      } finally release.countDown()
      UploadHooks.outcome(publishing)
    }
    def waiting(contender: Thread,holder: Thread): Boolean
    def refusePurge[A](namespace: String)(run: => A): A
    def withSmallLimit[A](run: => A): A
    def deletePurged(): Unit
    def retained(id: UUID): Int
    def restart(): Unit
    def retire(): Unit
    def retirements: Int
  }
  protected def fixture(run: Store => Unit): Unit

  private val first=header(3)++pi("u1","s","user","first finding",1)
  private val extra=pi("u2","u1","user","second finding",2)
  private val headWord="orchard"
  private val piecesWord="finding"
  private val vector=List(1.0,0.0,0.0)
  private val manualAuthority=ManifestAuthority("purge-fixture",None)
  private val manualChunk=InputChunk("draft",piecesWord,ChunkProvenance("text",None,None,None))
  private val manualPart=StagePart.Chunks(0,Vector(manualChunk),Vector(None))
  private val manualProgress=StageProgress.append(StageProgress.Empty,manualChunk,None)
  private val headerOnly=ManifestDescription(Vector.empty,Set.empty,true,false,None)
  private val tag=SessionProjection.Keys.project.pair(headWord)

  private def snapshot(source: SourceIdentity,prior: Int,content: Content): IngestRequest = {
    val r=request(source,prior,content)
    r.copy(metadata=r.metadata.copy(title=headWord))
  }
  private def take(f: Store): Claim = f.archive.claim(Set(f.setup.profile),ClaimScope.Owner(owner),Worker.Leases.production.lease.toSeconds.toInt).get
  private def rows(claim: Claim): ProblemRows = PiecesPreparationContract.rows(claim,1,vector)
  private def published(f: Store,r: IngestRequest): (IngestReceipt,Claim,Attempt) = {
    val receipt=f.archive.ingest(owner,r)
    val claim=take(f)
    assertEquals(claim.sessionId,receipt.sessionId)
    assert(f.archive.publishProblems(claim,rows(claim)))
    val key=Key(claim.sessionId,f.archive.session(owner,claim.sessionId).view.generationId.get)
    (receipt,claim,f.history(key).last)
  }
  private def envelope(id: UUID): ClientEnvelope = ClientEnvelope(UUID.randomUUID(),Operation.Purge(id))
  private def purge(f: Store,request: ClientEnvelope,actor: String): Result =
    f.auth.mutate(Identity(UserInfo(actor,actor,List(Scope.Read)),true,""),request)
  private def stageUpload(f: Store,source: SourceIdentity): UploadState =
    f.uploads.open(owner,declaration(source,1,first++extra,Some(first)))
  private def receiptMissing(f: Store,e: ClientEnvelope,actor: String): Unit =
    assertEquals(intercept[DomainError](f.mutations.receipt(actor,e.requestId)).code,OwnerMutations.noReceipt.code)

  private final case class View(life: Incarnation,head: Option[ManifestHead],record: Option[ManifestRecord],hits: List[RetrievalHit])
  private final case class Both(pieces: View,heads: View)
  private def inspect(f: Store,id: UUID,reader: String): Both = f.index.read { (_,pieces,heads) =>
    def view(index: RetrievalReads,word: String): View = {
      val source=id.toString
      val query=RetrievalQuery(SourceAdmission.Reader(reader),word,RetrievalMode.Lexical,Vector.empty,false,0,10,
        EpochSeconds.fromInstant(Instant.EPOCH),None,Some(SourceIds.of(Set(source))))
      View(index.incarnation(source),index.manifestHead(source),index.manifestRecords(None,16).find(_.source==source),index.search(query,None).hits)
    }
    Both(view(pieces,piecesWord),view(heads,headWord))
  }
  private def installed(before: Both): Unit = for(view <- List(before.pieces,before.heads)) {
    assert(view.life.live)
    assertEquals(view.record.map(_.head),view.head)
    assert(view.head.nonEmpty && view.hits.nonEmpty)
  }
  protected def detached(f: Store,id: UUID,pieces: Incarnation,heads: Incarnation): Unit = {
    val after=inspect(f,id,owner)
    def empty(old: Incarnation) = View(if(old.live) Incarnation(old.epoch+1,false) else old,None,None,Nil)
    assertEquals(after,Both(empty(pieces),empty(heads)))
  }
  private def detached(f: Store,id: UUID,before: Both): Unit = detached(f,id,before.pieces.life,before.heads.life)
  private def described(unit: RetrievalUnit,id: UUID,n: Int): DescriptionToken = {
    val source=id.toString
    val held=unit.incarnation(source)
    val life=if(held.live) held else unit.createIncarnation(source,held)(true)
    val version=UUID.randomUUID().toString
    unit.beginDescription(DescriptionSpec(source,life,DescriptionTarget.Install(version,unit.manifestHead(source),Set(owner)),version,headerOnly,n))
  }
  private def stage(unit: RetrievalUnit,id: UUID,install: Boolean): StageToken = {
    val draft=described(unit,id,0)
    val token=unit.beginStage(StageSpec(id.toString,draft.incarnation,draft.request,unit.manifestHead(id.toString),
      manualAuthority,LexicalRule.id,ManifestMode.WordsOnly,1,draft,Set(owner),Some(owner),None,manualProgress.digest,None))(Some(manualAuthority))
    if(install) {
      unit.stagePart(token,manualPart)(Some(manualAuthority))
      assert(unit.sealStage(token,manualProgress,0)(Some(manualAuthority)).sealedVersion)
      unit.installStage(token)(Some(manualAuthority))
    }
    token
  }
  private def stale(work: => Any): Unit = assertEquals(intercept[RetrievalError](work).code,"stale-claim")
  private def oldTokens(f: Store,attempt: Attempt,headDraft: StageToken): Unit = {
    val token=attempt.stage.get
    val authority=Some(attempt.binding.authority)
    stale(f.index.read((_,pieces,_) => pieces.stageStatus(token)))
    stale(f.index.read((_,_,heads) => heads.stageStatus(headDraft)))
    // Each refusal ends its view, so test these in separate units. Even a matching old probe cannot help.
    stale(f.index.write((_,_,heads) => heads.stagePart(headDraft,manualPart)(Some(manualAuthority))))
    stale(f.index.write((_,_,heads) => heads.sealStage(headDraft,StageProgress.Empty,0)(Some(manualAuthority))))
    stale(f.index.write((_,_,heads) => heads.installStage(headDraft)(Some(manualAuthority))))
    val offered=StagePart.Chunks(0,Vector(manualChunk),Vector(Some(vector)))
    stale(f.index.write((_,pieces,_) => pieces.stagePart(token,offered)(authority)))
    stale(f.index.write((_,pieces,_) => pieces.sealStage(token,attempt.appended,attempt.checked)(authority)))
    stale(f.index.write((_,pieces,_) => pieces.installStage(token)(authority)))
  }

  test("bare purge detaches both installs") { fixture { f =>
    val (receipt,_,_)=published(f,snapshot(source(),0,first))
    val id=receipt.sessionId
    val before=inspect(f,id,owner)
    installed(before)
    assert(f.mutations.mutate(owner)(_.purge(id)))
    detached(f,id,before)
    assertEquals(code(f.archive.session(owner,id)),"not-found")
  }}

  test("receipted purge preserves absent pieces") { fixture { f =>
    val id=f.archive.ingest(owner,snapshot(source(),0,first)).sessionId
    val before=inspect(f,id,owner)
    assert(before.heads.hits.nonEmpty)
    assertEquals(before.pieces,View(Incarnation.Initial,None,None,Nil))
    val e=envelope(id)
    val result=purge(f,e,owner)
    assertEquals(f.mutations.receipt(owner,e.requestId),result)
    detached(f,id,before)
  }}

  test("purge detaches a headless draft") { fixture { f =>
    val id=f.archive.ingest(owner,snapshot(source(),0,first)).sessionId
    val draft=f.index.write((_,pieces,_) => described(pieces,id,1))
    val before=inspect(f,id,owner)
    assertEquals(before.pieces,View(draft.incarnation,None,None,Nil))
    purge(f,envelope(id),owner)
    detached(f,id,before)
    stale(f.index.write((_,pieces,_) => pieces.appendDescription(draft,0,Vector(tag))))
  }}

  test("missing and wrong owner leave no receipt") { fixture { f =>
    val id=published(f,snapshot(source(),0,first))._1.sessionId
    val before=inspect(f,id,owner)
    installed(before)
    for((actor,subject) <- List((owner,UUID.randomUUID()),("b",id))) {
      val e=envelope(subject)
      assertEquals(code(purge(f,e,actor)),"not-found")
      receiptMissing(f,e,actor)
    }
    assertEquals(inspect(f,id,owner),before)
  }}

  test("hidden, opted-out and disabled detach") { fixture { f =>
    val id=published(f,snapshot(source(),0,first))._1.sessionId
    installed(inspect(f,id,owner))
    val hidden=inspect(f,id,"b")
    assert(hidden.pieces.head.nonEmpty && hidden.heads.head.nonEmpty)
    assert(hidden.pieces.hits.isEmpty && hidden.heads.hits.isEmpty)
    f.accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle,f.setup.indexingPolicy).setChoice(owner,IndexingChoice.Disable)
      assert(unit.updated(owner,unit.credential(owner).get,false))
    }
    val before=inspect(f,id,owner)
    assertEquals((before.pieces.head,before.heads.head),(hidden.pieces.head,hidden.heads.head))
    assert(before.pieces.hits.isEmpty && before.heads.hits.isEmpty)
    assert(f.mutations.mutate(owner)(_.purge(id)))
    detached(f,id,before)
  }}

  test("not-indexable publication still purges") { fixture { f =>
    val (receipt,_,attempt)=f.withSmallLimit(published(f,snapshot(source(),0,first++extra)))
    assertEquals(attempt.state,State.NotIndexable)
    val before=inspect(f,receipt.sessionId,owner)
    assert(before.heads.hits.nonEmpty && before.pieces.head.isEmpty)
    purge(f,envelope(receipt.sessionId),owner)
    detached(f,receipt.sessionId,before)
    assertEquals(f.history(attempt.key),Vector(attempt))
  }}

  test("step rollback and joint refusal are atomic") { fixture { f =>
    val r=snapshot(source(),0,first)
    val (ingest,_,attempt)=published(f,r)
    val id=ingest.sessionId
    val upload=stageUpload(f,r.source)
    val before=inspect(f,id,owner)
    installed(before)
    val epochs=f.epochs
    val journal=f.history(attempt.key)
    val stopped=new DomainError("conflict","rollback this owner step")
    val e=envelope(id)
    def unchanged(): Unit = {
      val state=f.uploads.status(owner,upload.uploadId)
      assertEquals(state.copy(expiresInSeconds=upload.expiresInSeconds),upload)
      assertEquals(f.epochs,epochs)
      assertEquals(inspect(f,id,owner),before)
      assertEquals(f.history(attempt.key),journal)
      receiptMissing(f,e,owner)
      assertEquals(f.archive.session(owner,id).view.generationId,Some(attempt.key.candidate))
    }
    f.mutations.mutate(owner) { unit =>
      val rolledBack=unit.attempt {
        unit.receipted(e.requestId,"fixture",None) {
          assert(unit.purge(id))
          Result.Mutation(MutationReceipt(e.requestId,"Purge",Some(id)))
        }
        throw stopped
      } { case refusal if refusal eq stopped => "rolled back" }
      assertEquals(rolledBack,"rolled back")
      assert(unit.enabled(owner))
    }
    unchanged()
    // One refusal just after the first detach, one after both adapters wrote. Neither is inside the owner's step.
    for(namespace <- List(SessionProjection.piecesNamespace,SessionProjection.headsNamespace)) {
      val refused=intercept[StorageFailure](f.refusePurge(namespace)(purge(f,e,owner)))
      assertEquals(refused.failureClass,StorageFailureClass.Unavailable)
      unchanged()
    }
    purge(f,e,owner)
    detached(f,id,before)
    assertEquals(f.uploads.status(owner,upload.uploadId).phase,UploadPhase.Aborted)
  }}

  test("lost reply preserves recreated incarnations") { fixture { f =>
    val id=published(f,snapshot(source(),0,first))._1.sessionId
    val e=envelope(id)
    val before=inspect(f,id,owner)
    val lost=new RuntimeException("reply lost after owner commit")
    assert(intercept[RuntimeException] { purge(f,e,owner); throw lost } eq lost)
    detached(f,id,before)
    val tokens=f.index.write((_,pieces,heads) => (stage(pieces,id,true),stage(heads,id,true)))
    val recreated=inspect(f,id,owner)
    assert(recreated.pieces.head.nonEmpty && recreated.heads.head.nonEmpty)
    assertNotEquals(recreated.pieces.life,before.pieces.life)
    assertNotEquals(recreated.heads.life,before.heads.life)
    val epochs=f.epochs
    assertEquals(purge(f,e,owner),f.mutations.receipt(owner,e.requestId))
    assertEquals(f.epochs,epochs)
    assertEquals(inspect(f,id,owner),recreated)
    f.deletePurged()
    assertEquals(inspect(f,id,owner),recreated)
    f.index.read { (_,pieces,heads) =>
      assertEquals(pieces.stageStatus(tokens._1).installed,recreated.pieces.head.map(_.pin))
      assertEquals(heads.stageStatus(tokens._2).installed,recreated.heads.head.map(_.pin))
    }
  }}

  test("old work stays fenced through deletion and start") { fixture { f =>
    val r=snapshot(source(),0,first)
    val ingest=f.archive.ingest(owner,r)
    val id=ingest.sessionId
    val claim=take(f)
    val offered=rows(claim)
    assert(f.archive.publishProblems(claim,offered))
    val attempt=f.history(Key(id,f.archive.session(owner,id).view.generationId.get)).last
    val draft=f.index.write((_,_,heads) => stage(heads,id,false))
    val before=inspect(f,id,owner)
    installed(before)
    val e=envelope(id)
    val response=purge(f,e,owner)
    def remainsGone(): Unit = {
      detached(f,id,before)
      oldTokens(f,attempt,draft)
      assertEquals(f.history(attempt.key),Vector(attempt))
      assert(!f.archive.publishProblems(claim,offered))
      assertEquals(purge(f,e,owner),response)
      assertEquals(f.archive.ingest(owner,r),ingest)
      assertEquals(code(f.archive.ingest(owner,snapshot(r.source,1,first++extra))),"gone")
    }
    remainsGone()
    assert(f.retained(id)>0)
    f.deletePurged()
    assertEquals(f.retained(id),0)
    remainsGone()
    f.restart()
    remainsGone()
    val fresh=published(f,snapshot(source(),0,first))._1.sessionId
    installed(inspect(f,fresh,owner))
  }}

  private def await(latch: CountDownLatch): Unit =
    Check(latch.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS),"test","stop was not released")
  private def awaitStop(latch: CountDownLatch,task: Future[?]): Unit = {
    if(!latch.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS)) {
      if(task.isDone) UploadHooks.outcome(task)
      fail("writer did not reach the stop")
    }
  }
  private def awaitBlocked(f: Store,contender: Thread,holder: Thread): Unit = {
    val limit=UploadHooks.patience.toNanos
    val start=System.nanoTime()
    var waiting=f.waiting(contender,holder)
    while(!waiting && contender.isAlive && System.nanoTime()-start<limit) {
      Thread.onSpinWait()
      waiting=f.waiting(contender,holder)
    }
    assert(waiting,"purge did not wait for the in-flight writer")
  }

  for(stop <- List(Stop.Sealed,Stop.Switched)) {
    val beforeSwitch=stop==Stop.Sealed
    test(if(beforeSwitch) "purge wins against a sealed publication" else "committed publication is visible until purge") { fixture { f =>
      val request=snapshot(source(),0,first)
      val id=f.archive.ingest(owner,request).sessionId
      val claim=take(f)
      val offered=rows(claim)
      def candidate: Option[UUID] = if(beforeSwitch) f.candidate(claim) else f.archive.session(owner,id).view.generationId
      def ready(): Boolean = candidate.exists { gen =>
        f.history(Key(id,gen)).lastOption.exists(a => a.state==State.Sealed && (a.receipt.isEmpty==beforeSwitch))
      }
      val switched=f.publicationAt(stop,ready)(f.archive.publishProblems(claim,offered)) {
        val key=Key(id,candidate.get)
        val attempt=f.history(key).last
        val before=inspect(f,id,owner)
        assert(before.heads.hits.nonEmpty)
        assert(before.pieces.life.live)
        if(beforeSwitch) {
          assertEquals(before.pieces.head,None)
          f.index.read((_,pieces,_) => assert(pieces.stageStatus(attempt.stage.get).verification.exists(_.sealedVersion)))
        } else installed(before)
        purge(f,envelope(id),owner)
        detached(f,id,before)
        assertEquals(f.history(key),Vector(attempt))
        stale(f.index.write((_,pieces,_) => pieces.installStage(attempt.stage.get)(Some(attempt.binding.authority))))
      }
      assertEquals(switched,!beforeSwitch)
      assertEquals(code(f.archive.session(owner,id)),"not-found")
    }}
  }

  for(stop <- List(Stop.HeadWrite,Stop.PartWrite)) {
    val plain=stop==Stop.HeadWrite
    test(if(plain) "in-flight plain ingest cannot revive"
      else "in-flight upload part cannot revive") { fixture { f =>
      val request=snapshot(source(),0,first)
      val id=f.archive.ingest(owner,request).sessionId
      val before=inspect(f,id,owner)
      assert(before.heads.hits.nonEmpty)
      val next=snapshot(request.source,1,first++extra)
      val upload=Option.unless(plain)(stageUpload(f,request.source))
      val paused=new CountDownLatch(1)
      val release=new CountDownLatch(1)
      val (writer,written)=UploadHooks.started("ingest beside purge") {
        f.hooks.at(stop,() => true,() => { paused.countDown(); await(release) }) {
          upload match {
            case None => assertEquals(f.archive.ingest(owner,next).revision,2)
            case Some(open) => assertEquals(send(f.uploads,owner,open.uploadId,part(0,extra)).receivedParts,1)
          }
        }
      }
      val purged=try {
        awaitStop(paused,written)
        val (contender,answer)=UploadHooks.started("purge beside ingest")(purge(f,envelope(id),owner))
        awaitBlocked(f,contender,writer)
        answer
      } finally release.countDown()
      UploadHooks.outcome(written)
      UploadHooks.outcome(purged)
      detached(f,id,before)
      upload.foreach { open =>
        val status=f.uploads.status(owner,open.uploadId)
        assertEquals((status.phase,status.receivedParts),(UploadPhase.Aborted,1))
        assertEquals(code(f.uploads.commit(owner,open.uploadId)),"gone")
        assertEquals(code(send(f.uploads,owner,open.uploadId,part(0,extra))),"gone")
      }
      if(plain) assertEquals(f.archive.ingest(owner,next).revision,2)
      assertEquals(code(f.archive.ingest(owner,next.copy(requestId=UUID.randomUUID()))),"gone")
      val fresh=f.archive.ingest(owner,snapshot(source(),0,first)).sessionId
      assertNotEquals(fresh,id)
      assert(inspect(f,fresh,owner).heads.hits.nonEmpty)
    }}
  }

  test("legacy retirement preserves replacement") { fixture { f =>
    val r=snapshot(source(),0,first)
    val (ingest,_,old)=published(f,r)
    val id=ingest.sessionId
    val (_,replacement,current)=published(f,snapshot(r.source,1,first++extra))
    val before=inspect(f,id,owner)
    installed(before)
    assert(f.retirements>0)
    f.archive.retire(replacement)
    f.retire()
    assertEquals(f.retirements,0)
    assertEquals(inspect(f,id,owner),before)
    stale(f.index.write((_,pieces,_) => pieces.installStage(old.stage.get)(Some(old.binding.authority))))
    val replay=f.index.write((_,pieces,_) => pieces.installStage(current.stage.get)(None))
    assertEquals(current.receipt,Some(Receipt.Installed(replay)))
    assertEquals(before.pieces.head.map(_.pin),Some(replay))
    purge(f,envelope(id),owner)
    detached(f,id,before)
  }}
}
