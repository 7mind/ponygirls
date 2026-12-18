package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.util.UUID
import scala.collection.mutable.ListBuffer
import ponygirls.retrieval.*
import PiecesPreparationContract.{Fixture as ArchiveFixture,Owner,claim,request,rows}

private[chronicle] abstract class HeldFillWalkContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  import HeldFillWalk.Result
  protected def lane(a: SessionArchive): HeldFillWalk.Lane
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture
  protected def nativePointer(a: SessionArchive,id: UUID): Option[UUID]
  protected def postingPresent(a: SessionArchive,id: UUID): Boolean
  protected def generationRetired(a: SessionArchive,generation: UUID): Boolean
  protected val config=PiecesCarryFixture.config
  protected val next=config.copy(embedding=config.embedding.copy(revision="walk-other-space"))
  protected def fixture(work: ArchiveFixture => Unit): Unit=backend.use(config,SpaceForm.Piece)(work)
  protected def dropPosting(a: SessionArchive,id: UUID): Unit
  protected def publish(f: ArchiveFixture,n: Int,ordinary: Boolean=false): (UUID,Claim) = {
    val id=f.archive.ingest(Owner,request(n,None,0)).sessionId; val c=claim(f,config)
    def finish=f.archive.publishProblems(c,rows(c,2,List(3d,4d,0d)))
    assert(if(ordinary) finish else f.withoutPreparation(finish)); (id,c)
  }
  protected def scan(l: HeldFillWalk.Lane,steps: Int=128,revisits: Int=1): Map[UUID,Result] = {
    val out=ListBuffer.empty[(UUID,Result)]
    HeldFillWalk.run(l,1,steps,revisits)((id,result) => {out+=id->result; ()}).unsafeRunSync()
    assertEquals(out.map(_._1).distinct.size,out.size); out.toMap
  }
  protected def rawClearPointer(a: SessionArchive,id: UUID): Unit
  protected def installForeign(f: ArchiveFixture,plant: HeldMixedInstallFixture.ForeignInstall): Unit
  protected def runVerification(reading: HeldSearchVerify.Lane,beforeSecondLook: IO[Unit])
    (report: HeldSearchVerify.Finding => Unit): IO[Boolean] = new HeldSearchVerify(reading,beforeSecondLook,2).run(report)
  private def verification(l: HeldFillWalk.Lane): (Boolean,List[HeldSearchVerify.Finding]) = {
    val out=ListBuffer.empty[HeldSearchVerify.Finding]
    val clean=runVerification(l.reading,IO.unit)(f => {out+=f; ()}).unsafeRunSync()
    clean -> out.toList
  }
  protected final def verify(l: HeldFillWalk.Lane): (Boolean,List[HeldSearchVerify.Result]) = {
    val (clean,findings)=verification(l)
    clean -> findings.map(_.result)
  }
  for(n <- List(0,4)) test(s"restores $n earlier-space pieces and replays both kinds of receipt without changing either publication") {
    fixture { f =>
      val (id,c)=publish(f,n); val (ordinary,other)=publish(f,2,true)
      val pending=f.archive.ingest(Owner,request(3,Some(c.snapshot.source),1))
      val a=f.startTransitionProfile(next)._1; val l=lane(a)
      def legacy=(List(c.jobId,other.jobId,pending.jobId).map(f.transitionJob),f.archive.session(Owner,id),f.legacy(id,PiecesPreparationContract.Marker))
      val before=legacy
      assertEquals(f.fillFrom(a,id,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Held(PiecesFill.Hold.EmbeddingSpace))
      assert(!verify(l)._1)
      assertEquals(scan(l),Map(id->Result.Installed,ordinary->Result.OrdinaryCurrent))
      val committed=l.switch.read(id,None)(v => (v.journal.current,v.index.manifestHead(id.toString),v.source.checkpoint()))
      val (clean,findings)=verification(l)
      assert(clean,findings.toString); assertEquals(scan(l),Map(id->Result.RestoredCurrent,ordinary->Result.OrdinaryCurrent))
      assertEquals(l.switch.read(id,None)(v => (v.journal.current,v.index.manifestHead(id.toString),v.source.checkpoint())),committed)
      assertEquals(legacy,before)
    }
  }
  for(stop <- List("proof","description","append","seal")) test(s"reopens the durable $stop checkpoint without a process cursor") {
    fixture { f =>
      val n=if(stop=="append") 129 else 4
      val (id,_)=publish(f,n); val a=f.startTransitionProfile(next)._1; val l=lane(a)
      val writer=new HeldRestoreWriter(l.switch.preparation)
      var out=writer.open(id)
      def reached=out match {
        case HeldRestorePreparation.Outcome.More(HeldRestorePreparation.Cursor.Proof(at)) => stop=="proof" && at.sequence>0
        case HeldRestorePreparation.Outcome.More(HeldRestorePreparation.Cursor.Preparing(_)) => l.switch.read(id,None)(v => v.journal.current.exists(r =>
          stop=="description" && r.description.nonEmpty && r.stage.isEmpty || stop=="append" && r.stage.nonEmpty && r.appended.next>0 && r.appended.next<n))
        case _: HeldRestorePreparation.Outcome.Prepared => stop=="seal"
        case _ => false
      }
      var remaining=80
      while(!reached && remaining>0) {out=writer.advance(out.asInstanceOf[HeldRestorePreparation.Outcome.More].cursor,if(stop=="append") 128 else 2); remaining-=1}
      assert(reached)
      val attempt=l.switch.read(id,None)(_.source.checkpoint().get.cursor.attempt)
      assertEquals(scan(lane(a))(id),Result.Installed)
      assertEquals(l.switch.read(id,None)(_.journal.current.get.receipt.get.at.attempt),attempt)
      assert(verify(l)._1)
    }
  }
  test("an ordinary omission settles without installation; an unreadable pointer stays incomplete while other sources finish") {
    fixture { f =>
      val (id,_)=publish(f,3); assertEquals(f.fill(id,0),PiecesFill.Outcome.NotIndexed(PiecesPreparationJournal.Reason.Count))
      val g=f.archive.session(Owner,id).view.generationId.get
      val (other,_)=publish(f,1); val a=f.startTransitionProfile(next)._1; val l=lane(a)
      assertEquals(scan(l)(id),Result.OrdinaryOmission(PiecesPreparationJournal.Reason.Count))
      val (clean,findings)=verify(l); assert(!clean); assert(findings.contains(HeldSearchVerify.Result.OrdinaryOmission(PiecesPreparationJournal.Reason.Count)))
      assert(!generationRetired(a,g))
      f.retireFilled(g); assert(generationRetired(a,g))
      assertEquals(scan(l),Map(id->Result.Unreadable(PiecesPreparationJournal.Key(id,g)),other->Result.RestoredCurrent))
    }
  }
  test("an installed ordinary generation in a different life does not authorize an unrelated head") {
    fixture { f =>
      val (id,_)=publish(f,1,true); val source=id.toString
      val prior=f.readIndex((i,_) => i.manifestHead(source).get.pin)
      // The whole stored head, its pieces and its life, as the index itself answers them.
      def stored=f.readIndex { (i,_) =>
        val head=i.manifestHead(source)
        (i.incarnation(source),i.manifestRecords(None,16).find(_.source==source),head.map(h => i.manifestPieces(source,h.pin,0,1)).getOrElse(Vector.empty))
      }
      val original=stored
      val projection=SourceProjection(source,prior.version,List(InputChunk("foreign","other",ChunkProvenance("piece",None,None,None))),Vector(SessionProjection.Keys.publishedTag.pair("other")),Set.empty,true,false,None,Set(Owner),Some(Owner))
      installForeign(f,HeldMixedInstallFixture.ForeignInstall(id,projection,UUID.randomUUID().toString))
      val planted=stored
      assertNotEquals(planted,original,"the plant changed nothing")
      assert(planted._1.live && planted._1.epoch>original._1.epoch,planted._1.toString)
      assertEquals(planted._2.map(r => (r.head.pin.version,r.owners,r.admissionOwner,r.chunkCount)),Some((prior.version,Set(Owner),Some(Owner),1)))
      assertEquals(planted._3.map(_.chunkId),Vector("foreign")); assertNotEquals(original._3.map(_.chunkId),planted._3.map(_.chunkId))
      val before=f.readIndex((i,_) => PiecesSwitch.point(i,source))
      assertEquals(before.head.map(_.pin.version),Some(prior.version)); assertNotEquals(before.head.map(_.pin),Some(prior))
      assertEquals(scan(lane(f.archive))(id),Result.ConflictingPoint); assertEquals(f.readIndex((i,_) => PiecesSwitch.point(i,source)),before)
    }
  }
  test("bounded turns yield durable progress and let the next id proceed") {
    fixture { f =>
      val ids=List(publish(f,3)._1,publish(f,2)._1); val a=f.startTransitionProfile(next)._1
      val l=lane(a); assertEquals(scan(l,steps=1,revisits=0),ids.map(_->Result.MoreWork).toMap)
      assert(ids.forall(id => f.readIndex((i,_) => i.incarnation(id.toString).live)))
      assertEquals(scan(lane(a)),ids.map(_->Result.Installed).toMap); assert(verify(l)._1)
    }
  }
  test("an installed stage whose receipt was erased is not current and is not retired") {
    fixture { f =>
      val (id,_)=publish(f,2); val a=f.startTransitionProfile(next)._1; val l=lane(a)
      var installation=Option.empty[(HeldRestoreJournal.Row,HeldRestoreJournal.Receipt)]
      val observed=new Forward(l) {
        override val switch: HeldRestoreSwitch.Lane=new HeldRestoreSwitch.Lane {
          val origin=l.switch
          export origin.{preparation,read}
          def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = {
            val (answer,before,receipt)=origin.write(id)(HeldMixedInstallFixture.captureInstall(work))
            require(installation.isEmpty)
            installation=Some(before -> receipt)
            answer
          }
        }
      }
      assertEquals(scan(observed)(id),Result.Installed)
      val (sealedRow,receipt)=installation.get
      HeldMixedInstallFixture.headOnly(l.switch,sealedRow,receipt,mixedInstall(a))
      val before=sealedRow.copy(receipt=Some(receipt))
      val damaged=new Forward(l) {
        override def cleanup(id: UUID,seen: HeldFillWalk.Seen): Unit=throw new AssertionError("receiptless installed stage entered retirement")
      }
      assertEquals(scan(damaged)(id),Result.ConflictingPoint); assert(!verify(l)._1)
      l.switch.read(id,None) { s =>
        assertEquals(s.journal.current,Some(before.copy(receipt=None))); assertEquals(s.index.manifestHead(id.toString),before.receipt.map(_.head))
        assertEquals(s.index.stageStatus(before.stage.get.stage).installed,before.receipt.map(_.head.pin))
      }
    }
  }
  test("a purge after an interrupted proof and an unpublished source leave nothing to install") {
    fixture { f =>
      val (id,_)=publish(f,2); val a=f.startTransitionProfile(next)._1; val l=lane(a)
      val writer=new HeldRestoreWriter(l.switch.preparation)
      var out=writer.open(id); var left=8
      while(l.switch.read(id,None)(_.source.checkpoint().isEmpty) && left>0) {
        out=writer.advance(out.asInstanceOf[HeldRestorePreparation.Outcome.More].cursor,1); left-=1
      }
      assert(l.switch.read(id,None)(_.source.checkpoint().nonEmpty)); f.purgeFilled(id)
      val unpublished=a.ingest(Owner,request(0,None,0)).sessionId
      assertEquals(scan(l),Map(id->Result.NoPublication,unpublished->Result.NoPublication)); assert(verify(l)._1)
      l.switch.read(id,None) { s => assertEquals(s.source.checkpoint(),None); assert(!s.index.incarnation(id.toString).live) }
    }
  }
  test("raw clearing only the published pointer leaves a same-life orphan untouched until a real successor publishes") {
    fixture { f =>
      val endpoints=List(publish(f,3),publish(f,2)).sortBy(_._1.toString)
      val (id,c)=endpoints.head; val later=endpoints.last._1
      f.archive.ingest(Owner,request(2,Some(c.snapshot.source),1))
      val a=f.startTransitionProfile(next)._1; val l=lane(a)
      val h=HeldSearchVerifyContract.prepare(l.switch,id,8).asInstanceOf[HeldRestorePreparation.Outcome.Prepared]
      def saved=l.switch.read(id,None)(v => (v.journal.current,v.source.checkpoint(),v.journal.anchor(h.token.stage.incarnation,h.token.stage.version),
        v.index.stageStatus(h.token.stage),PiecesSwitch.point(v.index,id.toString)))
      val before=saved
      assertEquals(nativePointer(a,id),Some(h.row.seal.binding.source.generation))
      rawClearPointer(a,id)
      assertEquals(nativePointer(a,id),None)
      assertEquals(saved,before)
      val results=ListBuffer.empty[(UUID,Result)]
      assert(!HeldFillWalk.run(l,1,128,1)((id,r) => {results+=id->r; ()}).unsafeRunSync())
      assertEquals(results.toList,List(id->Result.UnfencedWork(id,HeldFillWalk.MissingAuthority.PublishedPointer),later->Result.Installed))
      assertEquals(saved,before)
      val successor=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
      assertEquals(successor.sessionId,id); assert(a.publishProblems(successor,rows(successor,2,List(3d,4d,0d))))
      // Ordinary publication installs its own head, not this held stage.
      assertEquals(l.switch.read(id,None)(_.index.stageStatus(h.token.stage).installed),None)
      assertEquals(scan(l)(id),Result.OrdinaryCurrent); assert(verify(l)._1)
      assertEquals(intercept[RetrievalError](l.switch.read(id,None)(_.index.stageStatus(h.token.stage))).code,"stale-claim")
      assertEquals(l.switch.read(id,None)(_.journal.anchor(h.token.stage.incarnation,h.token.stage.version)),Some(h.token.stage))
      val replay=new Forward(l) {
        override def cleanup(id: UUID,seen: HeldFillWalk.Seen): Unit=fail("settled predecessor re-entered retirement")
      }
      assertEquals(scan(replay)(id),Result.OrdinaryCurrent)
    }
  }
  test("a stable unreadable earlier-space header records a held omission for the verifier") {
    fixture { f =>
      val (id,_)=publish(f,2); val g=f.archive.session(Owner,id).view.generationId.get
      assert(!generationRetired(f.archive,g))
      f.retireFilled(g)
      val a=f.startTransitionProfile(next)._1; val l=lane(a)
      assert(generationRetired(a,g))
      assertEquals(scan(l)(id),Result.HeldOmission(HeldPiecesProof.Reason.Form))
      val (clean,findings)=verify(l); assert(!clean); assert(findings.contains(HeldSearchVerify.Result.HeldOmission(HeldPiecesProof.Reason.Form)))
      assert(l.switch.read(id,None)(_.journal.current.isEmpty))
    }
  }
  test("a caller can release a directory page, reopen by key, and rediscover the unfinished prefix on its next pass") {
    fixture { f =>
      val ids=List(publish(f,3)._1,publish(f,2)._1).sortBy(_.toString)
      val a=f.startTransitionProfile(next)._1; val reports=ListBuffer.empty[(UUID,Result)]
      def record(id: UUID,r: Result): Unit={reports+=id->r; ()}
      val first=HeldFillWalk.page(lane(a),None,HeldFillWalk.Limits(1,1,0))(record).unsafeRunSync()
      assert(!first.complete); assertEquals(first.after,Some(ids.head))
      val nextPage=HeldFillWalk.page(lane(a),first.after,HeldFillWalk.Limits(1,128,0))(record).unsafeRunSync()
      assert(nextPage.complete); assertEquals(reports.toList,List(ids.head->Result.MoreWork,ids.last->Result.Installed))
      assertEquals(scan(lane(a)),Map(ids.head->Result.Installed,ids.last->Result.RestoredCurrent))
    }
  }
  test("an ended ordinary life cannot veto the new held proof's durable posting omission") {
    fixture { f =>
      val (id,_)=publish(f,2,true); val piece=f.legacy(id,PiecesPreparationContract.Marker).head._2
      f.verifyWrite((index,_) => PiecesPurge.detach(index,id.toString))
      val a=f.startTransitionProfile(next)._1; val l=lane(a)
      assert(postingPresent(a,piece)); dropPosting(a,piece); assert(!postingPresent(a,piece))
      assertEquals(scan(l)(id),Result.HeldOmission(HeldPiecesProof.Reason.Posting))
      l.switch.read(id,None)(s => assertEquals(s.source.checkpoint().flatMap(_.omission),Some(HeldPiecesProof.Reason.Posting)))
    }
  }
  private class Forward(val base: HeldFillWalk.Lane) extends HeldFillWalk.Lane {
    export base.{reading,seek,reconciliation,detach,inheritedAdmission}
    def ordinary(id: UUID)=base.ordinary(id)
    def switch: HeldRestoreSwitch.Lane=base.switch
    def cleanup(id: UUID,seen: HeldFillWalk.Seen): Unit=base.cleanup(id,seen)
  }
  test("a successor committed while retirement is queued keeps its own installed token") {
    fixture { f =>
      val (id,c)=publish(f,3); f.archive.ingest(Owner,request(2,Some(c.snapshot.source),1))
      val a=f.startTransitionProfile(next)._1; val real=lane(a)
      val old=HeldSearchVerifyContract.prepare(real.switch,id,8).asInstanceOf[HeldRestorePreparation.Outcome.Prepared]
      f.indexing(false); f.indexing(true)
      var raced=false
      val interposed=new Forward(real) {
        override def cleanup(id: UUID,seen: HeldFillWalk.Seen): Unit = {
          if(!raced) {
            raced=true
            val successor=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
            assert(a.publishProblems(successor,rows(successor,2,List(3d,4d,0d))))
          }
          base.cleanup(id,seen)
        }
      }
      assertEquals(scan(interposed)(id),Result.OrdinaryCurrent); assert(raced)
      assertEquals(intercept[RetrievalError](f.readIndex((i,_) => i.stageStatus(old.token.stage))).code,"stale-claim")
      assert(verify(real)._1)
    }
  }
  test("failed rollback is not deferred; clean busy turns cannot starve the next source") {
    fixture { f =>
      val ids=List(publish(f,1)._1,publish(f,2)._1).sortBy(_.toString); val l=lane(f.archive)
      val cause=new RuntimeException("busy guard"); val failure=StorageFailure(StorageFailureClass.ConflictWithWriter,None,cause)
      var attempts=0
      val busy=new Forward(l) {
        override def ordinary(id: UUID): PiecesFill.Outcome = {
          if(id==ids.head) { attempts+=1; throw failure }; base.ordinary(id)
        }
      }
      assertEquals(scan(busy,revisits=1),Map(ids.head->Result.Busy,ids.last->Result.Installed)); assertEquals(attempts,2)
      cause.addSuppressed(new IllegalStateException("rollback failed")); assert(intercept[StorageFailure](scan(busy)) eq failure)
      assertEquals(attempts,3)
    }
  }
  test("a busy error in the report is not a storage refusal and stops before the next source") {
    fixture { f =>
      val ids=List(publish(f,1)._1,publish(f,1)._1).sortBy(_.toString)
      val l=lane(f.archive)
      val failure=StorageFailure(StorageFailureClass.ConflictWithWriter,None,new RuntimeException("report"))
      val seen=ListBuffer.empty[(UUID,Result)]
      val walk=HeldFillWalk.run(l,2,128,1) { (id,result) => seen+=id->result; throw failure }
      val observed=intercept[StorageFailure](walk.unsafeRunSync())
      assert(observed eq failure)
      assertEquals(seen.toList,List(ids.head->Result.Installed))
      assertEquals(scan(l),Map(ids.head->Result.OrdinaryCurrent,ids.last->Result.Installed))
    }
  }
  test("a stale target-creation unit with failed rollback escapes without a revisit") {
    fixture { f =>
      val (id,_)=publish(f,2); val real=lane(f.startTransitionProfile(next)._1)
      val failure=DomainError("stale-publication","fault during target creation"); failure.addSuppressed(new IllegalStateException("rollback failed"))
      var failing=0
      val injected=new Forward(real) {
        override val switch: HeldRestoreSwitch.Lane=new HeldRestoreSwitch.Lane {
          val origin=real.switch; export origin.{write,read}
          val preparation: HeldRestoreWork.Lane=new HeldRestoreWork.Lane {
            def unit[A](id: UUID,proofWrite: Boolean)(work: HeldRestoreWork.Scope => A): A=origin.preparation.unit(id,proofWrite) { s =>
              val before=s.index.incarnation(id.toString); val result=work(s)
              if(!before.live && s.index.incarnation(id.toString).live && failing==0) { failing+=1; throw failure }; result
            }
          }
        }
      }
      assert(intercept[DomainError](scan(injected,revisits=1)) eq failure); assertEquals(failing,1)
      assert(!real.switch.read(id,None)(_.index.incarnation(id.toString).live))
    }
  }
  for(reply <- List("committed","rolled back","mixed")) test(s"a $reply switch with a lost reply is resolved only by independently matching both sides") {
    fixture { f =>
      val (id,_)=publish(f,2); val a=f.startTransitionProfile(next)._1; val real=lane(a)
      val failure=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost switch reply"))
      val damage=Option.when(reply=="mixed")(mixedInstall(a))
      var writes=0
      val injected=new HeldRestoreSwitch.Lane {
        val origin=real.switch
        export origin.{preparation,read}
        def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = {
          writes+=1
          if(reply=="committed") {origin.write(id)(work); throw failure}
          if(reply=="mixed") HeldMixedInstallFixture.receiptOnly(origin,id,damage.get,failure)(work)
          origin.write(id) { (s,x) => work(s,x); throw failure }
        }
      }
      val recovery=new HeldMixedInstallFixture.Recovery(injected,failure)
      val lost=new Forward(real) {
        override val switch: HeldRestoreSwitch.Lane=if(reply=="mixed") recovery else injected
      }
      reply match {
        case "mixed" =>
          val reported=ListBuffer.empty[(UUID,Result)]
          val seen=intercept[StorageFailure](HeldFillWalk.run(lost,1,128,0)((id,r) => { reported+=id->r; () }).unsafeRunSync())
          recovery.assertObserved(seen); assertEquals(reported.toList,Nil); assert(!verify(real)._1)
        case "committed" => assertEquals(scan(lost,revisits=0)(id),Result.Installed); assert(verify(real)._1)
        case _ => assertEquals(scan(lost,revisits=0)(id),Result.Busy); assertEquals(scan(real)(id),Result.Installed)
      }
      assertEquals(writes,1)
    }
  }

}
