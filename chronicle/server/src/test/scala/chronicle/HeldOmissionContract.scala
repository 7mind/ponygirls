package chronicle

import java.util.UUID
import chronicle.api.JobState
import ponygirls.retrieval.*
import PiecesPreparationContract.{Backend,Fixture as PublicationFixture,Owner,claim,request,rows}
import PiecesPreparationJournal.{Key,Detached,Reason,Receipt}

private[chronicle] abstract class HeldOmissionContract(backend: Backend) extends munit.FunSuite {
  protected val config=PiecesCarryFixture.config
  protected val next=config.copy(embedding=config.embedding.copy(revision="omission-space-b"))
  private val direction=List(3d,4d,0d)
  protected def lane(a: SessionArchive): HeldRestoreSwitch.Lane
  protected def reconciliation(a: SessionArchive): HeldOmissionReconcile.Lane
  protected def lose(f: PublicationFixture,a: SessionArchive,c: Claim,commit: Boolean,failure: StorageFailure)(ended: () => Unit): Boolean
  protected def holdWriter(a: SessionArchive,id: UUID)(work: => Unit): Unit
  protected def omitted(f: PublicationFixture,a: SessionArchive,c: Claim): Boolean
  protected def changePublishedCount(a: SessionArchive,id: UUID,generation: UUID,before: Int,after: Int): Unit
  protected def plant(work: (PublicationFixture,SessionArchive,Claim,HeldRestorePreparation.Outcome.Prepared) => Unit): Unit=backend.use(config,SpaceForm.Piece) { f =>
    f.verifyWrite((_,heads) => heads.setAdmissionEnabled(Owner,true))
    val source=request(1,None,0); val id=f.archive.ingest(Owner,source).sessionId; val older=claim(f,config)
    assert(f.withoutPreparation(f.archive.publishProblems(older,rows(older,1,direction))))
    f.archive.ingest(Owner,request(1,Some(source.source),1))
    val a=f.startTransitionProfile(next)._1; val l=lane(a); val writer=new HeldRestoreWriter(l.preparation)
    var result=writer.open(id); var steps=0
    while(result.isInstanceOf[HeldRestorePreparation.Outcome.More] && steps<100) {
      result=writer.advance(result.asInstanceOf[HeldRestorePreparation.Outcome.More].cursor,8); steps+=1
    }
    val c=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
    work(f,a,c,result.asInstanceOf[HeldRestorePreparation.Outcome.Prepared])
  }
  test("a legacy successor omits restored pieces without losing metadata, and the next fitting publication installs") { plant { (f,a,c,h) =>
    val id=c.sessionId; val l=lane(a); val receipt=new HeldRestoreSwitch(l).install(h)
    assert(omitted(f,a,c)); val key=Key(id,f.archive.session(Owner,id).view.generationId.get)
    assertNotEquals(key.candidate,receipt.binding.source.generation); assertEquals(f.transitionJob(c.jobId).state,JobState.Complete)
    f.readTransition { (j,pieces,heads,_) =>
      val attempt=j.latest(key).get
      assertEquals(attempt.binding.pointer,Some(receipt.binding.source.generation)); assertEquals(attempt.reason,Some(Reason.Count))
      assertEquals(attempt.receipt,Some(Receipt.NotIndexed(Some(Detached(receipt.life,Some(receipt.head.pin))),pieces.incarnation(id.toString))))
      assertEquals(pieces.manifestHead(id.toString),None); assert(heads.manifestHead(id.toString).nonEmpty)
      val q=RetrievalQuery(SourceAdmission.Reader(Owner),"finding",RetrievalMode.Lexical,Vector.empty,false,0,10,EpochSeconds.fromInstant(MemoryStore.start),None,Some(SourceIds.of(Set(id.toString))))
      assertEquals(pieces.search(q,None).total,0L)
      assertEquals(heads.search(q.copy(text="project",filters=Vector(SessionProjection.Keys.project.equal(c.snapshot.metadata.project.get))),None).hits.map(_.id),List(id.toString))
    }
    val settlement=reconciliation(a); val recorded=f.readTransition((j,_,_,_) => j.latest(key).get)
    val settled=HeldOmissionReconcile.Outcome.Settled(key,Reason.Count,recorded.binding.pointer,recorded.receipt.get.asInstanceOf[Receipt.NotIndexed])
    assertEquals(settlement.settle(key),settled); assertEquals(settlement.settle(key),settled)
    a.ingest(Owner,request(1,Some(c.snapshot.source),c.revision)); val fresh=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
    assert(a.publishProblems(fresh,rows(fresh,1,direction)))
    assertEquals(settlement.settle(key),HeldOmissionReconcile.Outcome.StalePublication)
    val last=Key(id,f.archive.session(Owner,id).view.generationId.get)
    f.readTransition((j,i,_,_) => assertEquals(j.latest(last).get.receipt,i.manifestHead(id.toString).map(h => Receipt.Installed(h.pin))))
  }}
  for(fault <- List("missing receipt","birth","life","metadata","origin mapping","attempt authority")) test(s"$fault cannot authorize withdrawal of restored pieces") { plant { (f,a,c,h) =>
    val id=c.sessionId; val l=lane(a); val receipt=new HeldRestoreSwitch(l).install(h)
    l.preparation.unit(id,false) { scope =>
      val r=scope.journal.current.get
      val altered=fault match {
        case "missing receipt" => h.row
        case "birth" =>
          val b=r.seal.binding; val changed=r.copy(seal=r.seal.copy(binding=b.copy(source=b.source.copy(firstRevision=UUID.randomUUID()))))
          changed.copy(receipt=Some(changed.installed(receipt.life,receipt.head)))
        case "life" => r.copy(receipt=Some(r.installed(receipt.life.copy(epoch=receipt.life.epoch+1),receipt.head)))
        case "metadata" => r.copy(receipt=Some(r.installed(receipt.life,receipt.head.copy(metadataRevision=UUID.randomUUID().toString))))
        case _ =>
          val spec=r.seal.request
          val other=if(fault=="attempt authority") spec.copy(target=spec.target.copy(authority=ManifestAuthority("other attempt",None)))
            else spec.copy(held=spec.held.copy(pin=spec.held.pin.copy(id=UUID.randomUUID().toString)))
          r.copy(seal=r.seal.copy(request=other),effective=other.copy(target=other.target.copy(replaces=r.effective.target.replaces)))
      }
      scope.journal.save(altered)
    }
    val before=l.read(id,None)(_.journal.current)
    val error=intercept[StorageFailure](omitted(f,a,c)); assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter)
    val refusal=error.origin.asInstanceOf[HeldOmissionReconcile.Refusal]
    assertEquals(refusal.problem,if(fault=="missing receipt") HeldOmissionReconcile.ReceiptProblem.Missing else HeldOmissionReconcile.ReceiptProblem.Conflicting)
    assertEquals(l.read(id,None)(v => (v.journal.current,v.index.manifestHead(id.toString))),(before,Some(receipt.head)))
    assertEquals(f.archive.session(Owner,id).view.generationId,Some(receipt.binding.source.generation)); assertEquals(f.transitionJob(c.jobId).state,JobState.Running)
  }}
  test("an intact installed receipt cannot detach a predecessor whose live publication count changed") { plant { (f,a,c,h) =>
    val id=c.sessionId; val l=lane(a); val receipt=new HeldRestoreSwitch(l).install(h)
    println(s"RR load live-only omission refusal: ${java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage}")
    val binding=receipt.binding; val generation=binding.source.generation
    def recorded=l.read(id,None)(v => (v.journal.current.get,v.index.manifestHead(id.toString),
      v.index.incarnation(id.toString),v.index.stageStatus(receipt.token.stage)))
    val before=recorded
    val row=before._1
    assertEquals(row.receipt,Some(receipt))
    assertEquals(row.installed(receipt.life,receipt.head),receipt)
    assert(l.read(id,None)(_.sameSpaceIdentity(binding)))
    val pointer=f.archive.session(Owner,id).view; val job=f.transitionJob(c.jobId)
    assertEquals(pointer.generationId,Some(generation)); assertEquals(job.state,JobState.Running)

    changePublishedCount(a,id,generation,binding.count,binding.count+1)
    assertEquals(recorded,before)
    assert(!l.read(id,None)(_.sameSpaceIdentity(binding)))
    val error=intercept[StorageFailure](omitted(f,a,c))
    assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter)
    assertEquals(error.origin.asInstanceOf[HeldOmissionReconcile.Refusal].problem,HeldOmissionReconcile.ReceiptProblem.Conflicting)
    assertEquals(recorded,before)
    assertEquals(f.archive.session(Owner,id).view,pointer)
    assertEquals(f.transitionJob(c.jobId),job)
  }}
  test("a held receipt for the published predecessor cannot certify a moved, now headless life") { plant { (f,a,c,h) =>
    val id=c.sessionId; val l=lane(a); val r=new HeldRestoreSwitch(l).install(h)
    val moved=f.verifyWrite { (i,_) =>
      i.purgeManifest(id.toString,r.life)
      val next=i.createIncarnation(id.toString,i.incarnation(id.toString))(true)
      i.beginDescription(DescriptionSpec(id.toString,next,DescriptionTarget.Install("independent",None,Set(Owner)),"new-life",ManifestDescription(Vector.empty,Set.empty,true,false,None),1))
    }
    val err=intercept[StorageFailure](omitted(f,a,c)); assertEquals(err.failureClass,StorageFailureClass.ConflictWithWriter)
    assertEquals(f.transitionJob(c.jobId).state,JobState.Running); assertEquals(f.archive.session(Owner,id).view.generationId,Some(r.binding.source.generation))
    f.verifyWrite((i,_) => assertEquals(i.appendDescription(moved,0,Vector(SessionProjection.Keys.publishedTag.pair("new"))),1))
  }}
  test("an ordinary omission winning before installation leaves the earlier handoff stale") { plant { (f,a,c,h) =>
    assert(omitted(f,a,c)); val l=lane(a)
    assertEquals(intercept[DomainError](new HeldRestoreSwitch(l).install(h)).code,"stale-publication")
    val key=Key(c.sessionId,f.archive.session(Owner,c.sessionId).view.generationId.get)
    f.readTransition { (j,i,_,_) =>
      assertEquals(j.latest(key).get.receipt,Some(Receipt.NotIndexed(None,h.token.stage.incarnation)))
      assertEquals(i.manifestHead(c.sessionId.toString),None)
    }
  }}
  for(commit <- List(false,true)) test(s"omission reply lost, committed=$commit: observe outside the write") { plant { (f,a,c,h) =>
    val id=c.sessionId; val l=lane(a); val installed=new HeldRestoreSwitch(l).install(h)
    val before=l.read(id,None)(_.journal.current); val job=f.transitionJob(c.jobId); val pointer=f.archive.session(Owner,id).view
    var reached=0
    val original=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost ordinary switch reply"))
    def publish=lose(f,a,c,commit,original)(() => reached+=1)
    if(commit) {
      assert(publish); val key=Key(id,f.archive.session(Owner,id).view.generationId.get)
      assertEquals(f.transitionJob(c.jobId).state,JobState.Complete)
      assertEquals(l.read(id,None)(_.index.manifestHead(id.toString)),None)
      val result=reconciliation(a).settle(key).asInstanceOf[HeldOmissionReconcile.Outcome.Settled]
      assertEquals(result.receipt.detached,Some(Detached(installed.life,Some(installed.head.pin))))
    } else {
      val error=intercept[StorageFailure](publish); assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter); assert(error.origin eq original)
      assertEquals(f.transitionJob(c.jobId),job); assertEquals(f.archive.session(Owner,id).view,pointer)
      assertEquals(l.read(id,None)(v => (v.journal.current,v.index.manifestHead(id.toString))),(before,Some(installed.head)))
      val staged=Key(id,f.staged(c)); assertEquals(f.readTransition((j,_,_,_) => j.latest(staged).get.receipt),None)
    }
    assertEquals(reached,1)
  }}
  test("a changed held receipt before fresh observation does not confirm the omission") { plant { (f,a,c,h) =>
    val l=lane(a); new HeldRestoreSwitch(l).install(h); var reached=false
    val original=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost ordinary switch reply"))
    val failure=intercept[StorageFailure](lose(f,a,c,true,original)(() => {
      reached=true; l.preparation.unit(c.sessionId,false)(_.journal.save(h.row))
    }))
    assert(reached); assertEquals(failure.failureClass,StorageFailureClass.OutcomeUnknown); assert(failure eq original)
    assertEquals(f.transitionJob(c.jobId).state,JobState.Complete)
  }}
  test("a writer still holding the source when the reply is lost keeps the original uncertainty") { plant { (f,a,c,h) =>
    val id=c.sessionId; new HeldRestoreSwitch(lane(a)).install(h)
    val original=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("disconnected"))
    val admitted=new java.util.concurrent.CountDownLatch(1); val release=new java.util.concurrent.CountDownLatch(1)
    var peer=Option.empty[java.util.concurrent.Future[Unit]]
    try {
      val error=intercept[StorageFailure](lose(f,a,c,true,original)(() => {
        peer=Some(UploadHooks.started("omission-writer")(holdWriter(a,id) {
          admitted.countDown(); require(release.await(UploadHooks.patience.toMillis,java.util.concurrent.TimeUnit.MILLISECONDS))
        })._2)
        require(admitted.await(UploadHooks.patience.toMillis,java.util.concurrent.TimeUnit.MILLISECONDS))
      }))
      assert(error eq original); assert(error.getSuppressed.nonEmpty)
    } finally { release.countDown(); peer.foreach(UploadHooks.outcome(_)) }
    assertEquals(f.transitionJob(c.jobId).state,JobState.Complete)
  }}
  test("a historical profile omission settles twice without disturbing another draft in its remaining life") {
    val (catalog,old)=PiecesPreparationContract.alternate(config)
    backend.withAlternate(config,catalog) { f =>
      f.retarget(old.profile,1); val id=f.archive.ingest(Owner,request(1,None,0)).sessionId; val raw=id.toString
      val draft=f.verifyWrite { (i,_) =>
        val life=i.createIncarnation(raw,i.incarnation(raw))(true)
        i.beginDescription(DescriptionSpec(raw,life,DescriptionTarget.Install("other",None,Set(Owner)),"other",ManifestDescription(Vector.empty,Set.empty,true,false,None),1))
      }
      val c=f.archive.claim(Set(old.profile),ClaimScope.Owner(Owner),300).get
      assert(f.archive.publishProblems(c,rows(c,1,direction)))
      val key=Key(id,f.archive.session(Owner,id).view.generationId.get)
      assertEquals(new HeldRestoreWriter(lane(f.archive).preparation).open(id),HeldRestorePreparation.Outcome.Reconcile(key))
      val before=f.readTransition((j,_,_,_) => j.latest(key)); val settle=reconciliation(f.archive)
      val r: Receipt.NotIndexed=Receipt.NotIndexed(None,draft.incarnation)
      val settled=HeldOmissionReconcile.Outcome.Settled(key,Reason.Profile,None,r)
      assertEquals(settle.settle(key),settled); assertEquals(settle.settle(key),settled)
      val pin=f.verifyWrite { (i,_) =>
        assertEquals(i.appendDescription(draft,0,Vector(SessionProjection.Keys.publishedTag.pair("other"))),1)
        val authority=ManifestAuthority("independent",None)
        val token=i.beginStage(StageSpec(raw,draft.incarnation,"other",None,authority,ponygirls.retrieval.lexical.LexicalRule.id,
          ManifestMode.WordsOnly,0,draft,Set(Owner),Some(Owner),None,StageProgress.Empty.digest,None))(Some(authority))
        assert(i.sealStage(token,StageProgress.Empty,0)(Some(authority)).sealedVersion); i.installStage(token)(Some(authority))
      }
      assertEquals(settle.settle(key),HeldOmissionReconcile.Outcome.ConflictingPoint)
      assertEquals(f.readIndex((i,_) => i.manifestHead(raw).map(_.pin)),Some(pin))
      f.verifyWrite((i,_) => i.purgeManifest(raw,draft.incarnation))
      assertEquals(settle.settle(key),HeldOmissionReconcile.Outcome.ConflictingPoint); assertEquals(f.readTransition((j,_,_,_) => j.latest(key)),before)
    }
  }
}
