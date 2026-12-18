package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.util.UUID
import scala.collection.mutable.ListBuffer
import ponygirls.retrieval.*
import HeldSearchVerify.*
import HeldSearchVerify.Result.*
import HeldRestorePreparation.Outcome
import PiecesPreparationContract.{Fixture as PublicationFixture,Owner,claim,request,rows}

/** `verification` is how a store's shipped verifier is invoked over the (possibly interposed) lane; the default is the neutral walk with the
  * contract's two-row pages. A store whose verifier has another entrance passes its own: it runs the same walk and returns its answer. */
private[chronicle] abstract class HeldSearchVerifyContract(backend: PiecesPreparationContract.Backend,
  verification: HeldSearchVerifyContract.Verification = HeldSearchVerifyContract.neutral) extends munit.FunSuite {
  protected val config=PiecesCarryFixture.config
  protected val next=config.copy(embedding=config.embedding.copy(revision="held-verify-other-space"))
  protected val components=List(3d,4d,0d)
  protected final def heldBackend: PiecesPreparationContract.Backend = backend
  protected def verifyLane(a: SessionArchive): HeldSearchVerify.Lane
  protected def switchLane(a: SessionArchive): HeldRestoreSwitch.Lane
  protected def dropPosting(a: SessionArchive,id: UUID): Unit
  protected def changeIndex(a: SessionArchive,receipt: HeldRestoreJournal.Receipt,damage: String): Unit
  protected def beforeProof(a: SessionArchive,generation: UUID,count: Int): Unit
  protected def legacyState(a: SessionArchive,generation: UUID): Any

  /** Installs a live head of each source in the pieces namespace, directly, in one joint unit of the fixture: the
    * arrangement of the cases that need a head without its source. The neutral installer seals in one call; a store
    * whose seal is opaque overrides this with its own installer and the same requests. */
  protected def installHeads(f: PublicationFixture,sources: UUID*): Unit = f.verifyWrite { (pieces,_) =>
    sources.foreach(id => HeadDualWrite.install(pieces,Owner,id,1,request(1,None,0),None))
  }

  protected def prepared(lane: HeldRestoreSwitch.Lane,id: UUID): Outcome.Prepared =
    HeldSearchVerifyContract.prepare(lane,id,8) match {
      case p: Outcome.Prepared => p
      case other => fail(s"preparation refused: ${other.getClass.getSimpleName}")
    }

  protected final case class Plant(f: PublicationFixture,a: SessionArchive,id: UUID,job: Claim,newerJob: UUID,lane: HeldRestoreSwitch.Lane,h: Outcome.Prepared,first: Option[UUID]) {
    def install(): HeldRestoreJournal.Receipt = new HeldRestoreSwitch(lane).install(h)
    def piece: UUID = first.get
    def unchanged: Any = {
      val source=lane.read(id,None)(v => (v.source.subject(),v.source.checkpoint(),v.journal.current,v.index.manifestHead(id.toString),
        v.index.incarnation(id.toString),v.index.collectionCheckpoint,v.index.stageStatus(h.token.stage)))
      val key=PiecesPreparationJournal.Key(id,h.row.seal.binding.source.generation)
      val joined=f.readTransition((j,i,heads,drafts) => (j.history(key),i.manifestRecords(None,8),heads.manifestRecords(None,8),heads.collectionCheckpoint,drafts))
      (source,joined,f.archive.session(Owner,id),f.transitionJob(job.jobId),f.transitionJob(newerJob),legacyState(a,key.candidate))
    }
  }
  protected def plant(form: SpaceForm,n: Int,off: Boolean)(work: Plant => Unit): Unit=backend.use(config,form) { f =>
    val id=f.archive.ingest(Owner,request(n,None,0)).sessionId; val c=claim(f,config)
    assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,components))))
    val generation=f.archive.session(Owner,id).view.generationId.get
    beforeProof(f.archive,generation,n)
    val first=f.legacy(id,PiecesPreparationContract.Marker).headOption.map(_._2)
    val newer=f.archive.ingest(Owner,request(n+1,Some(c.snapshot.source),1))
    assertEquals(newer.sessionId,id)
    val a=f.startTransitionProfile(next)._1; if(off) f.indexing(false)
    val l=switchLane(a); work(Plant(f,a,id,c,newer.jobId,l,prepared(l,id),first))
  }

  protected def run(a: SessionArchive,pause: IO[Unit] = IO.unit,selected: HeldSearchVerify.Lane => HeldSearchVerify.Lane = identity): (Boolean,List[Finding]) = {
    val found=ListBuffer.empty[Finding]
    val clean=verification(selected(verifyLane(a)),pause,f => { found+=f; () }).unsafeRunSync()
    (clean,found.toList)
  }
  protected def only(a: SessionArchive,id: UUID,count: Int,result: Result): Unit =
    assertEquals(run(a),(result==HeldResolvedPrefix || result==OrdinaryInstalled,List(Finding(Address.Publication(id.toString,None,Some(count)),result))))

  for((form,n) <- List(SpaceForm.Piece -> 0,SpaceForm.Piece -> 4,SpaceForm.Text -> 4) if backend.forms.contains(form)) test(s"restores $form/$n under another space and verifies across live policy and deployment changes") {
    plant(form,n,true) { p =>
      p.install()
      val before=p.unchanged
      only(p.a,p.id,n,HeldResolvedPrefix)
      assertEquals(p.unchanged,before)
      p.f.indexing(true)
      only(p.a,p.id,n,HeldResolvedPrefix)
      val a=p.f.startTransitionProfile(config)._1
      only(a,p.id,n,HeldResolvedPrefix)
    }
  }

  test("the carried legacy sequence is verified by logical slots and not by generation prefix") {
    backend.use(config,SpaceForm.Piece) { f =>
      val line=new PiecesCarryFixture.Line(f,config,components,Vector(4,6),true)
      val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
      val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
      val a=f.startTransitionProfile(next)._1; val l=switchLane(a); val receipt=new HeldRestoreSwitch(l).install(prepared(l,line.session))
      only(a,line.session,6,HeldResolvedPrefix)
      changeIndex(a,receipt,"component")
      assertEquals(run(a)._2,List(Finding(Address.Publication(line.session.toString,Some(0),Some(6)),IndexContent)))
    }
  }

  test("both walks agree on more than one installed publication") {
    backend.use(config,SpaceForm.Piece) { f =>
      val ids=List(2,3).map { count =>
        val id=f.archive.ingest(Owner,request(count,None,0)).sessionId
        val c=claim(f,config); assert(f.archive.publishProblems(c,rows(c,2,components)))
        Finding(Address.Publication(id.toString,None,Some(count)),OrdinaryInstalled)
      }
      val (clean,observed)=run(f.archive)
      assert(clean); assertEquals(observed.toSet,ids.toSet)
    }
  }

  test("a failed read after a manifest key is known reports that key and continues the inverse walk") {
    backend.use(config,SpaceForm.Piece) { f =>
      val ids=List.fill(2) {
        val id=f.archive.ingest(Owner,request(1,None,0)).sessionId
        val c=claim(f,config)
        assert(f.archive.publishProblems(c,rows(c,2,components)))
        id.toString
      }.sorted
      val reason=StorageFailureClass.DeadlineExceeded
      var failed=false
      val observed=run(f.archive,selected=real => new Lane {
        def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = {
          val result=real.read(step)(work)
          if(step==Step.ManifestSeek && !failed) {
            failed=true
            throw StorageFailure(reason,None,new RuntimeException("after read"))
          }
          result
        }
      })
      assertEquals(observed,(false,List(Finding(Address.Publication(ids.head,None,None),Unproved(Step.ManifestSeek,Failure.Store(reason))),
        Finding(Address.Publication(ids.last,None,Some(1)),OrdinaryInstalled))))
    }
  }

  test("a stable Chronicle omission, a missing publication and an orphan are separate facts") {
    backend.use(config,SpaceForm.Piece) { f =>
      def publish(n: Int): UUID = {
        val id=f.archive.ingest(Owner,request(n,None,0)).sessionId
        val c=claim(f,config); assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,components)))); id
      }
      val omitted=publish(3); assertEquals(f.fill(omitted,0),PiecesFill.Outcome.NotIndexed(PiecesPreparationJournal.Reason.Count))
      val missing=publish(2); val ordinary=publish(4)
      assertEquals(f.fill(ordinary,100),PiecesFill.Outcome.Installed)
      val orphan=UUID.randomUUID(); val tomb=f.archive.ingest(Owner,request(0,None,0)).sessionId; f.purgeFilled(tomb)
      installHeads(f,orphan,tomb)
      val (clean,observed)=run(f.archive)
      assert(!clean)
      assertEquals(observed.map {
        case Finding(Address.Publication(id,_,_),result) => id -> result
        case other => fail(s"unexpected address: ${other.address}")
      }.toSet,Set(omitted.toString -> OrdinaryOmission(PiecesPreparationJournal.Reason.Count),missing.toString -> Missing,
        ordinary.toString -> OrdinaryInstalled,orphan.toString -> Orphan,tomb.toString -> Unexpected))
      f.verifyWrite { (pieces,_) =>
        val source=omitted.toString; val life=pieces.incarnation(source)
        if(life.live) { PiecesPurge.detach(pieces,source); () }
        else { pieces.createIncarnation(source,life)(true); () }
      }
      assert(run(f.archive)._2.exists(f => f.address==Address.Publication(omitted.toString,None,Some(3)) && f.result==StaleInstallation))
      installHeads(f,omitted)
      assert(run(f.archive)._2.exists(f => f.address==Address.Publication(omitted.toString,None,Some(3)) && f.result==Unexpected))
    }
  }

  test("a missing legacy posting does not become a NULL tie and is not repaired") {
    plant(SpaceForm.Piece,4,false) { p =>
      val piece=p.piece; p.install(); dropPosting(p.a,piece)
      val before=p.unchanged; val (clean,findings)=run(p.a)
      assert(!clean)
      assert(findings.exists(_.result==Legacy(HeldPiecesProof.Reason.Posting)))
      assertEquals(p.unchanged,before)
    }
  }

  for((damage,wanted) <- List("attributes" -> IndexAttributes,"header" -> IndexHeader,"component" -> IndexContent,"tie" -> IndexContent,"missing-slot" -> IndexIncomplete)) {
    test(s"changed installed $damage is not excused by the recorded digest") {
      plant(SpaceForm.Piece,if(damage=="attributes") 0 else 4,false) { p =>
        val installed=p.install(); changeIndex(p.a,installed,damage)
        val before=p.unchanged; val (clean,findings)=run(p.a)
        assert(!clean); assertEquals(findings.map(_.result),List(wanted))
        assertEquals(p.unchanged,before)
      }
    }
  }

  test("a publication that vanishes between inventories cannot be reported clean") {
    plant(SpaceForm.Piece,4,false) { p =>
      p.install(); var purged=false
      val observed=run(p.a,selected=real => new Lane {
        def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = {
          val result=real.read(step)(work)
          if(step==Step.Header && !purged) { purged=true; p.f.purgeFilled(p.id) }
          result
        }
      })
      assert(purged); assert(!observed._1); assertEquals(observed._2.map(_.result),List(Moved))
    }
  }

  test("a source that vanishes between its seek and header is movement") {
    plant(SpaceForm.Piece,4,false) { p =>
      p.install(); var purged=false
      val observed=run(p.a,selected=real => new Lane {
        def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = {
          val result=real.read(step)(work)
          if(step==Step.SourceSeek && !purged) { purged=true; p.f.purgeFilled(p.id) }
          result
        }
      })
      assert(purged); assertEquals(observed,(false,List(Finding(Address.Publication(p.id.toString,None,None),Moved))))
    }
  }

  test("a missing posting at the positive second look prevents a clean result") {
    plant(SpaceForm.Piece,4,false) { p =>
      val piece=p.piece; p.install()
      val observed=run(p.a,IO(dropPosting(p.a,piece)))
      assert(!observed._1)
      assertEquals(run(p.a)._2.map(_.result),List(Legacy(HeldPiecesProof.Reason.Posting)))
    }
  }

  test("a historical ordinary receipt from an ended life does not conflict with a restored head") {
    backend.use(config,SpaceForm.Piece) { f =>
      val id=f.archive.ingest(Owner,request(4,None,0)).sessionId; val c=claim(f,config)
      assert(f.archive.publishProblems(c,rows(c,2,components)))
      val ordinary=f.readIndex((i,_) => (i.incarnation(id.toString),i.manifestHead(id.toString).get.pin))
      f.verifyWrite((i,_) => PiecesPurge.detach(i,id.toString))
      val a=f.startTransitionProfile(next)._1; val l=switchLane(a)
      val held=new HeldRestoreSwitch(l).install(prepared(l,id))
      assert(held.life.epoch>ordinary._1.epoch); assertNotEquals(held.head.pin,ordinary._2)
      only(a,id,4,HeldResolvedPrefix)
    }
  }

  test("a purge between content pages is movement") {
    plant(SpaceForm.Piece,4,false) { p =>
      p.install(); var purged=false
      val observed=run(p.a,selected=real => new Lane {
        def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = {
          val result=real.read(step)(work)
          if(step==Step.Content && !purged) { purged=true; p.f.purgeFilled(p.id) }
          result
        }
      })
      assert(purged); assert(!observed._1); assertEquals(observed._2.map(_.result),List(Moved))
    }
  }

  test("a new published generation between pages is movement, not damage to the old one") {
    plant(SpaceForm.Piece,4,false) { p =>
      p.install(); var published=false
      val observed=run(p.a,selected=real => new Lane {
        def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = {
          val result=real.read(step)(work)
          if(step==Step.Content && !published) {
            val nextJob=p.a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
            assert(p.a.publishProblems(nextJob,rows(nextJob,2,components)))
            published=true
          }
          result
        }
      })
      assert(published); assert(!observed._1); assertEquals(observed._2.map(_.result),List(Moved))
    }
  }

  test("a purge at the second look cannot certify a formerly installed publication") {
    plant(SpaceForm.Piece,4,false) { p =>
      p.install(); var purged=false
      val observed=run(p.a,IO { if(!purged) { purged=true; p.f.purgeFilled(p.id) } })
      assert(purged); assert(!observed._1); assertEquals(observed._2.map(_.result),List(Moved))
    }
  }

  test("a committed switch with a lost reply is verified by fresh observation") {
    plant(SpaceForm.Piece,4,true) { p =>
      val failure=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost switch reply"))
      val lost=new HeldRestoreSwitch.Lane {
        def preparation=p.lane.preparation
        def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A=p.lane.read(id,ended)(work)
        def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = { p.lane.write(id)(work); throw failure }
      }
      new HeldRestoreSwitch(lost).install(p.h)
      only(p.a,p.id,4,HeldResolvedPrefix)
    }
  }

  test("an inventory page over the fixture budget leaves the unseen tail unproved") {
    plant(backend.heldEvidenceForm,4,true) { p =>
      p.install()
      val observed=run(p.a,selected=real => new Lane {
        def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = real.read(step) { at =>
          // A test budget of zero pairs; use the real adapter's page rather than a prewritten finding.
          if(step==Step.ManifestSeek && at.index.manifestRecords(None,1).exists(_.description.attributes.nonEmpty))
            throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
          work(at)
        }
      })
      assertEquals(observed,(false,List(Finding(Address.Manifest(None),Unproved(Step.ManifestSeek,
        Failure.Port("unavailable",Some(UnavailableReason.CapacityExceeded)))))))
    }
  }
}

/** For a store whose held inventory keeps a publication with a damaged posting ready: its proof records the omission itself, so the
  * verifier reports it at the publication's count and then as moved when the owner's policy changes. A store that answers a
  * damaged posting as a bad subject does not take this case (see its own native case). */
private[chronicle] trait HeldInventoryKeepsDamagedPostingReady extends HeldSearchVerifyContract {
  private def backend=heldBackend
  test("a held proof omission is reported until its authority moves") {
    backend.use(config,SpaceForm.Piece) { f =>
      val id=f.archive.ingest(Owner,request(3,None,0)).sessionId; val c=claim(f,config)
      assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,components))))
      val piece=f.legacy(id,PiecesPreparationContract.Marker).head._2
      val generation=f.archive.session(Owner,id).view.generationId.get
      val a=f.startTransitionProfile(next)._1; dropPosting(a,piece)
      val l=switchLane(a)
      assertEquals(HeldSearchVerifyContract.prepare(l,id,8),Outcome.Omitted(id,generation,HeldPiecesProof.Reason.Posting))
      only(a,id,3,HeldOmission(HeldPiecesProof.Reason.Posting))
      f.indexing(false)
      only(a,id,3,CheckpointMoved)
    }
  }
}

private[chronicle] object HeldSearchVerifyContract {
  /** The lane, the pause before each second look, the report; the answer is whether the walk found nothing to report. */
  type Verification = (HeldSearchVerify.Lane,IO[Unit],Finding => Unit) => IO[Boolean]
  val neutral: Verification = (lane,pause,report) => new HeldSearchVerify(lane,pause,2).run(report)
  def prepare(lane: HeldRestoreSwitch.Lane,id: UUID,rows: Int): Outcome = {
    val writer=new HeldRestoreWriter(lane.preparation)
    var result=writer.open(id); var steps=0
    while(result.isInstanceOf[Outcome.More] && steps<RetrievalUnit.MaxManifestPieces.toLong*4+100) {
      result=writer.advance(result.asInstanceOf[Outcome.More].cursor,rows); steps+=1
    }
    result
  }
}
