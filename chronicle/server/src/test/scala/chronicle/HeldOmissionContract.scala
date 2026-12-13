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
  protected def omitted(f: PublicationFixture,a: SessionArchive,c: Claim): Boolean
  protected def plant(work: (PublicationFixture,SessionArchive,Claim,HeldRestorePreparation.Outcome.Prepared) => Unit): Unit=backend.use(config,SpaceForm.Piece) { f =>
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
    }
    a.ingest(Owner,request(1,Some(c.snapshot.source),c.revision)); val fresh=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
    assert(a.publishProblems(fresh,rows(fresh,1,direction)))
    val last=Key(id,f.archive.session(Owner,id).view.generationId.get)
    f.readTransition((j,i,_,_) => assertEquals(j.latest(last).get.receipt,i.manifestHead(id.toString).map(h => Receipt.Installed(h.pin))))
  }}
  for(fault <- List("missing receipt","birth","life","metadata")) test(s"$fault cannot authorize withdrawal of restored pieces") { plant { (f,a,c,h) =>
    val id=c.sessionId; val l=lane(a); val receipt=new HeldRestoreSwitch(l).install(h)
    l.preparation.unit(id,false) { scope =>
      val r=scope.journal.current.get
      val altered=fault match {
        case "missing receipt" => h.row
        case "birth" =>
          val b=r.seal.binding; val changed=r.copy(seal=r.seal.copy(binding=b.copy(source=b.source.copy(firstRevision=UUID.randomUUID()))))
          changed.copy(receipt=Some(changed.installed(receipt.life,receipt.head)))
        case "life" => r.copy(receipt=Some(r.installed(receipt.life.copy(epoch=receipt.life.epoch+1),receipt.head)))
        case _ => r.copy(receipt=Some(r.installed(receipt.life,receipt.head.copy(metadataRevision=UUID.randomUUID().toString))))
      }
      scope.journal.save(altered)
    }
    val before=l.read(id,None)(_.journal.current)
    val error=intercept[StorageFailure](omitted(f,a,c)); assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter)
    assertEquals(l.read(id,None)(v => (v.journal.current,v.index.manifestHead(id.toString))),(before,Some(receipt.head)))
    assertEquals(f.archive.session(Owner,id).view.generationId,Some(receipt.binding.source.generation)); assertEquals(f.transitionJob(c.jobId).state,JobState.Running)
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
}
