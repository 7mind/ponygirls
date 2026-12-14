package chronicle

import java.util.UUID
import chronicle.api.JobState
import ponygirls.retrieval.*
import PiecesPreparationContract.{Backend,Fixture as PublicationFixture,Owner,claim,request,rows}
import PiecesPreparationJournal.{Key,Detached,Reason,Receipt}

private[chronicle] abstract class HeldOmissionContract(backend: Backend,damageFixture: HeldOmissionDamageFixture) extends munit.FunSuite {
  import HeldOmissionDamage.*
  import HeldOmissionReconcile.ReceiptProblem

  protected val config=PiecesCarryFixture.config
  protected lazy val next=config.copy(embedding=config.embedding.copy(revision="omission-space-b"))
  private val direction=List(3d,4d,0d)
  protected def lane(a: SessionArchive): HeldRestoreSwitch.Lane
  protected def reconciliation(a: SessionArchive): HeldOmissionReconcile.Lane
  protected def lose(f: PublicationFixture,a: SessionArchive,c: Claim,commit: Boolean,failure: StorageFailure)(ended: () => Unit): Boolean
  protected def omitted(f: PublicationFixture,a: SessionArchive,c: Claim): Boolean
  protected def changePublishedCount(a: SessionArchive,id: UUID,generation: UUID,before: Int,after: Int): Unit
  protected def deploy(f: PublicationFixture): SessionArchive=f.startTransitionProfile(next)._1
  protected def plant(work: (PublicationFixture,SessionArchive,Claim,HeldRestorePreparation.Outcome.Prepared) => Unit): Unit=backend.use(config,SpaceForm.Piece) { f =>
    f.verifyWrite((_,heads) => heads.setAdmissionEnabled(Owner,true))
    val source=request(1,None,0); val id=f.archive.ingest(Owner,source).sessionId; val older=claim(f,config)
    assert(f.withoutPreparation(f.archive.publishProblems(older,rows(older,1,direction))))
    f.archive.ingest(Owner,request(1,Some(source.source),1))
    val a=deploy(f); val l=lane(a); val writer=new HeldRestoreWriter(l.preparation)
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
  private def plantDamage(a: SessionArchive,l: HeldRestoreSwitch.Lane,original: HeldRestoreJournal.Row,
    damage: HeldOmissionDamage,expected: HeldRestoreJournal.Row): () => Unit = {
    assertNotEquals(expected,original)
    val witness=damageFixture.witness(a,l,original,damage,expected)
    damageFixture.plant(a,l,original,damage)
    witness()
    witness
  }

  private[chronicle] final def refusesWithdrawal(damageFor: HeldRestoreJournal.Receipt => HeldOmissionDamage): Unit = plant { (f,a,c,h) =>
    val id=c.sessionId; val l=lane(a); val receipt=new HeldRestoreSwitch(l).install(h)
    val t=receipt.token.stage
    def recorded=l.read(id,None)(v => (v.index.manifestHead(id.toString),v.index.incarnation(id.toString),
      v.index.stageStatus(t),v.journal.anchor(t.incarnation,t.version)))
    val r=l.read(id,None)(_.journal.current.get)
    assertEquals(r.receipt,Some(receipt))
    val before=recorded
    assertEquals(before._1,Some(receipt.head)); assertEquals(before._4,Some(t))
    val pointer=f.archive.session(Owner,id).view; val job=f.transitionJob(c.jobId)
    assertEquals(pointer.generationId,Some(receipt.binding.source.generation)); assertEquals(job.state,JobState.Running)
    val damage=damageFor(receipt)
    def requestChanged(spec: RestoreSpec) = r.copy(seal=r.seal.copy(request=spec),
      effective=spec.copy(target=spec.target.copy(replaces=r.effective.target.replaces)))
    val (expected,problem)=damage match {
      case MissingReceipt =>
        assertEquals(r.copy(receipt=None),h.row)
        (h.row,ReceiptProblem.Missing)
      case Birth(revision) =>
        val b=r.seal.binding; val binding=b.copy(source=b.source.copy(firstRevision=revision))
        val spec=damageFixture.birthRequest(r,binding,l.read(id,None)(_.source.checkpoint().get))
        val changed=requestChanged(spec).copy(seal=r.seal.copy(binding=binding,request=spec))
        assert(l.read(id,None)(_.sameSpaceIdentity(b)))
        assert(!l.read(id,None)(_.sameSpaceIdentity(binding)))
        (changed.copy(receipt=Some(changed.installed(receipt.life,receipt.head))),ReceiptProblem.Conflicting)
      case Life(epoch) =>
        (r.copy(receipt=Some(r.installed(receipt.life.copy(epoch=epoch),receipt.head))),ReceiptProblem.Conflicting)
      case Metadata(revision) =>
        (r.copy(receipt=Some(r.installed(receipt.life,receipt.head.copy(metadataRevision=revision)))),ReceiptProblem.Conflicting)
      case OriginPin(newPin) =>
        val spec=r.seal.request
        (requestChanged(spec.copy(held=spec.held.copy(pin=spec.held.pin.copy(id=newPin)))),ReceiptProblem.Conflicting)
      case AttemptAuthority(authority) =>
        val spec=r.seal.request
        (requestChanged(spec.copy(target=spec.target.copy(authority=authority))),ReceiptProblem.Conflicting)
    }
    val witness=plantDamage(a,l,r,damage,expected)
    assertEquals(recorded,before)
    if (damage.isInstanceOf[Birth]) {
      assert(l.read(id,None)(_.sameSpaceIdentity(receipt.binding)))
      assert(!l.read(id,None)(_.sameSpaceIdentity(expected.seal.binding)))
    }
    val error=intercept[StorageFailure](omitted(f,a,c)); assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter)
    assertEquals(error.origin.asInstanceOf[HeldOmissionReconcile.Refusal].problem,problem)
    witness(); assertEquals(recorded,before)
    assertEquals(f.archive.session(Owner,id).view,pointer); assertEquals(f.transitionJob(c.jobId),job)
  }

  test("missing receipt cannot authorize withdrawal of restored pieces") { refusesWithdrawal(_ => MissingReceipt) }
  test("birth cannot authorize withdrawal of restored pieces") { refusesWithdrawal(_ => Birth(UUID.randomUUID())) }
  test("life cannot authorize withdrawal of restored pieces") { refusesWithdrawal(r => Life(r.life.epoch+1)) }
  test("metadata cannot authorize withdrawal of restored pieces") { refusesWithdrawal(_ => Metadata(UUID.randomUUID().toString)) }
  test("an intact installed receipt cannot detach a predecessor whose live publication count changed") { plant { (f,a,c,h) =>
    val id=c.sessionId; val l=lane(a); val receipt=new HeldRestoreSwitch(l).install(h)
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

    def physicalCount=damageFixture.publishedCount(a,id,generation)
    val changedCount=binding.count+1
    assertEquals(physicalCount,binding.count)
    changePublishedCount(a,id,generation,binding.count,changedCount)
    assertEquals(physicalCount,changedCount)
    assertEquals(recorded,before)
    assert(!l.read(id,None)(_.sameSpaceIdentity(binding)))
    val error=intercept[StorageFailure](omitted(f,a,c))
    assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter)
    assertEquals(error.origin.asInstanceOf[HeldOmissionReconcile.Refusal].problem,HeldOmissionReconcile.ReceiptProblem.Conflicting)
    assertEquals(recorded,before)
    assertEquals(physicalCount,changedCount)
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
    val id=c.sessionId; val l=lane(a); val installed=new HeldRestoreSwitch(l).install(h)
    val row=l.read(id,None)(_.journal.current.get)
    assertEquals(row.receipt,Some(installed)); assertEquals(row.copy(receipt=None),h.row)
    val original=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost ordinary switch reply"))
    def committed = {
      val view=f.archive.session(Owner,id).view; val key=Key(id,view.generationId.get)
      assertNotEquals(key.candidate,installed.binding.source.generation)
      val job=f.transitionJob(c.jobId); assertEquals(job.state,JobState.Complete)
      val ordinary=f.readTransition((j,i,_,_) => (j.latest(key).get,i.manifestHead(id.toString)))
      assertEquals(ordinary._2,None)
      (view,job,ordinary._1)
    }
    var unchanged=Option.empty[() => Unit]
    val failure=intercept[StorageFailure](lose(f,a,c,true,original)(() => {
      assert(unchanged.isEmpty)
      val afterCommit=committed
      val witness=plantDamage(a,l,row,MissingReceipt,h.row)
      unchanged=Some(() => { witness(); assertEquals(committed,afterCommit) })
    }))
    assertEquals(failure.failureClass,StorageFailureClass.OutcomeUnknown); assert(failure eq original)
    unchanged.get.apply()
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

/** These faults keep the proof inputs fixed and require separately stored mapping fields. */
private[chronicle] trait SeparatelyStoredHeldOmissionMapping extends munit.FunSuite { self: HeldOmissionContract =>
  import HeldOmissionDamage.*

  test("origin mapping cannot authorize withdrawal of restored pieces") { refusesWithdrawal(_ => OriginPin(UUID.randomUUID().toString)) }
  test("attempt authority cannot authorize withdrawal of restored pieces") { refusesWithdrawal(_ => AttemptAuthority(ManifestAuthority("other attempt",None))) }
}

/** The recovery observation of these stores waits for a writer that is pending at the source, as a store with writer
  * exclusion does: a writer holding the source keeps the lost reply's outcome unknown. A store whose observation does not
  * wait for writers (ClickHouse: a unit that only reads waits for none, and a writer that opened before a commit cannot
  * commit after it) does not have this hazard and does not mix this in. */
private[chronicle] trait PendingWriterRecovery extends HeldOmissionContract {
  protected def holdWriter(a: SessionArchive,id: UUID)(work: => Unit): Unit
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
}
