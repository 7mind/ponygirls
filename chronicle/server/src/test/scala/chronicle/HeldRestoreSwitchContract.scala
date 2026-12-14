package chronicle

import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import chronicle.api.Chunk
import HeldRestorePreparation.Outcome
import HeldRestoreSwitch.Lane
import HeldRestoreJournal.{Receipt,Row}
import PiecesPreparationContract.{Owner,Fixture as PublicationFixture,request,claim,rows}

private[chronicle] abstract class HeldRestoreSwitchContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  override val munitTimeout=2.minutes
  protected val config=PiecesCarryFixture.config
  protected val next=config.copy(embedding=config.embedding.copy(revision="held-switch-other-space"))
  protected def lane(a: SessionArchive): Lane
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture
  protected def ties(a: SessionArchive,generation: UUID,count: Int): Vector[Option[Int]]
  protected def contest(f: PublicationFixture,a: SessionArchive,trace: PiecesCarryFixture.Trace,c: Claim): Boolean
  private val direction=List(3d,4d,0d)
  protected def seal(l: Lane,id: UUID): Outcome.Prepared = {
    val p=new HeldRestoreWriter(l.preparation); var out=p.open(id); var steps=0
    while(out.isInstanceOf[Outcome.More] && steps<1000) { out=p.advance(out.asInstanceOf[Outcome.More].cursor,8); steps+=1 }
    val h=out.asInstanceOf[Outcome.Prepared]; assertEquals(new HeldRestoreWriter(l.preparation).open(id),h); h
  }
  protected final case class Plant(f: PublicationFixture,a: SessionArchive,l: Lane,id: UUID,job: Claim,incoming: UUID,chunks: Vector[Chunk],ordinals: Vector[Option[Int]],h: Outcome.Prepared) {
    def switch=new HeldRestoreSwitch(l)
    def read[A](work: HeldRestoreSwitch.Read => A): A=l.read(id,None)(work)
    def row=read(_.journal.current.get)
    def head=read(_.index.manifestHead(id.toString))
    def publishB(): Unit = {
      val c=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
      assert(a.publishProblems(c,rows(c,2,direction)))
    }
  }
  protected def plant(form: SpaceForm,n: Int,off: Boolean)(work: Plant => Unit): Unit=backend.use(config,form) { f =>
    val id=f.archive.ingest(Owner,request(n,None,0)).sessionId; val c=claim(f,config); val source=rows(c,2,direction); val chunks=Vector.newBuilder[Chunk]
    assert(f.withoutPreparation(f.archive.publishProblems(c,new ProblemRows {
      def parent=source.parent
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit)=source.passages(from)(write)
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit)=source.pieces(from,stored) { (at,page) => chunks++=page.map(_.chunk); write(at,page) }
    })))
    val g=f.archive.session(Owner,id).view.generationId.get; val ord=ties(f.archive,g,n)
    val incoming=f.archive.ingest(Owner,request(n+1,Some(c.snapshot.source),1)).jobId
    val a=f.startTransitionProfile(next)._1
    if(off) f.indexing(false)
    val l=lane(a); work(Plant(f,a,l,id,c,incoming,chunks.result(),ord,seal(l,id)))
  }
  private class Forward(val real: Lane) extends Lane {
    def preparation=real.preparation
    def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A=real.write(id)(work)
    def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A=real.read(id,ended)(work)
  }
  private def readonly(p: Plant): HeldRestoreSwitch=readonly(p.l)
  protected def readonly(l: Lane)=new HeldRestoreSwitch(new Forward(l) {
    override def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A=fail("replay entered the switching writer")
  })
  /** Run install and receipt recording, then abort before submission and propagate the supplied failure. */
  protected def abortSwitchBeforeSubmit[A](a: SessionArchive,real: Lane,id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A)
    (supplied: StorageFailure): Nothing = {
    val rollback=new IllegalStateException("roll back this switch")
    try real.write[Nothing](id) { (s,x) => work(s,x); throw rollback }
    catch { case e: IllegalStateException if e eq rollback => throw supplied }
  }
  private def lostAfterCommit(p: Plant,failure: Throwable,between: () => Unit): Lane=new Forward(p.l) {
    override def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = {
      real.write(id)(work); between(); throw failure
    }
  }
  private def unknown=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("disconnected"))
  private def query(index: RetrievalReads,id: UUID,reader: String,mode: RetrievalMode)=index.search(RetrievalQuery(SourceAdmission.Reader(reader),"finding",mode,
    Vector.empty,false,0,10,EpochSeconds.fromInstant(MemoryStore.start),None,Some(SourceIds.of(Set(id.toString)))),Option.when(mode==RetrievalMode.Semantic)(direction)).hits
  for((form,n) <- List(SpaceForm.Text -> 3,SpaceForm.Piece -> 3,SpaceForm.Piece -> 0) if backend.forms.contains(form)) test(s"$form/$n: switch retains the earlier bits and published metadata, without enabling or relabeling them") {
    plant(form,n,true) { p =>
      val f=p.f; val h=p.h; val b=h.row.seal.binding; val key=PiecesPreparationJournal.Key(p.id,b.source.generation)
      def unaffected=(f.archive.session(Owner,p.id).view,f.archive.statuses(Owner,0,100),f.transitionJob(p.incoming),f.transitionJob(p.job.jobId),f.readTransition { (j,pieces,heads,_) =>
        (j.history(key),heads.manifestHead(p.id.toString),pieces.admissionAccounts(None,16),pieces.admissionMemberships(None,16)) })
      assertEquals(b.fence.target.map(_.profile),Some(next.profile))
      val before=unaffected; val receipt=p.switch.install(h); assertEquals(unaffected,before)
      assertEquals(p.row,h.row.copy(receipt=Some(receipt))); assertEquals(readonly(p).install(h),receipt)
      p.read { v =>
        val actual=v.source.subject().asInstanceOf[HeldPiecesWork.Subject.Ready].binding
        assertEquals(actual,b.copy(fence=b.fence.copy(expected=Some(receipt.head))))
        val record=v.index.manifestRecords(None,16).find(_.source==p.id.toString).get
        assertEquals(record.head,receipt.head); assertEquals(record.incarnation,receipt.life); assertEquals(record.chunkCount,n)
        val attrs=SessionProjection.publishedAttributes(SessionProjection.Publication(b.source.generation,1,b.source.lineage,p.job.snapshot.metadata,p.chunks.flatMap(_.tags).distinct.toList)).sorted(using ProjectionAttribute.ordering)
        assertEquals(record.description.attributes,attrs)
        val expectedMode=if(form==SpaceForm.Piece) ManifestVectorForm.Float32 else ManifestVectorForm.Float16
        assertEquals(record.mode,ManifestMode.Vectors(SearchUnits.profile(IndexProfileCatalog.current(config).preferred),expectedMode))
        val page=v.index.publishedVectors(p.id.toString,receipt.head.pin,0,n,ReadDeadline.StoreDefault)(new HeldProof {
          def verify(a: HeldAccess)=a match { case HeldAccess.Export(held) => held.pin==record.head.pin && held.incarnation==record.incarnation && held.vectors==record.mode; case _ => false }
        })
        assertEquals(page.held.chunkCount,n); assertEquals(page.held.contentDigest,record.digest)
        val values=if(form==SpaceForm.Piece) direction else List(0.6f,0.8f,0f).map(x => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x)).toDouble)
        val want=p.chunks.zipWithIndex.map { (chunk,i) => PublishedVector(i,chunk.id.toString,HeldOrdinal.Legacy(p.ordinals(i)),values) }
        assertEquals(page.pieces,want)
        val parts=p.chunks.zip(want).map { (c,w) => RestorePiece(InputChunk.withSegments(c.id.toString,c.text,ChunkProvenance("piece",None,None,None),Vector(c.text,c.summary,c.tags.mkString(" "))),w.ordinal,Some(values)) }
        val expected=parts.foldLeft(StageProgress.Empty)(HeldProgress.append)
        assertEquals(record.digest,expected.digest)
        if(n>0) {
          val stored=v.index.manifestPieces(p.id.toString,receipt.head.pin,0,n)
          assertEquals(stored.foldLeft(StageProgress.Empty)((at,piece) => StageProgress.combine(at,piece.digest)),expected)
        }
        assertEquals(query(v.index,p.id,Owner,RetrievalMode.Lexical),Nil)
      }
      f.indexing(true)
      p.l.preparation.unit(p.id,false) { s => assertEquals(query(s.index,p.id,Owner,RetrievalMode.Semantic),Nil); assertEquals(query(s.index,p.id,"stranger",RetrievalMode.Lexical),Nil) }
      val a=f.startTransitionProfile(config)._1; val back=lane(a)
      val again=new HeldRestoreSwitch(back).install(h); assertEquals(again,receipt)
      back.preparation.unit(p.id,false)(s => assertEquals(query(s.index,p.id,Owner,RetrievalMode.Semantic).map(_.id),List.fill(n.min(1))(p.id.toString)))
    }
  }
  test("the installed child retains inherited slots at their original IDs") { backend.use(config,SpaceForm.Piece) { f =>
    val line=new PiecesCarryFixture.Line(f,config,direction,Vector(4,6),true)
    val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
    val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
    val a=f.startTransitionProfile(next)._1; val l=lane(a)
    val r=new HeldRestoreSwitch(l).install(seal(l,line.session)); assertEquals(r.binding.source.revisionBinding,child.revisionBinding.id)
    val rows=l.read(line.session,None)(v => v.index.publishedVectors(line.session.toString,r.head.pin,0,6,ReadDeadline.StoreDefault)(new HeldProof {
      def verify(access: HeldAccess)=access match { case HeldAccess.Export(h) => h.pin==r.head.pin && h.incarnation==r.life; case _ => false }
    }).pieces)
    assertEquals(rows,Vector.tabulate(6)(i => PublishedVector(i,ProblemPassages.pieceId(if(i<3) root.runId else child.runId,i.toLong).toString,HeldOrdinal.Legacy(Some(i)),direction)))
  }}
  test("a forged source mapping inside an otherwise exact attempt is a conflict, not a moved publication") { plant(SpaceForm.Piece,2,false) { p =>
    val r=p.h.row; val substituted=r.seal.request.copy(checkpoint=UUID.randomUUID.toString)
    val fake=new Outcome.Prepared(r.copy(seal=r.seal.copy(request=substituted),effective=substituted),p.h.token)
    assertEquals(intercept[DomainError](p.switch.install(fake)).code,"conflict"); assertEquals(p.row,r); assertEquals(p.head,None)
  }}
  test("an I/O failure in the port's import verifier is not proof of stale authority") { plant(SpaceForm.Piece,2,false) { p =>
    val failure=StorageFailure(StorageFailureClass.Fault,None,new RuntimeException("injected journal read failure"))
    val broken=new Forward(p.l) {
      override def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A=real.write(id) { (s,x) =>
        var verifying=false
        val traced=classOf[RetrievalUnit].cast(java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[RetrievalUnit]),(_,method,args) => {
          val in=Option(args).getOrElse(Array.empty[AnyRef]); if(method.getName=="restore") {
            val check=in(2).asInstanceOf[HeldProof]; in(2)=new HeldProof {
              def verify(a: HeldAccess): Boolean = { verifying=true; try check.verify(a) finally verifying=false }
            }
          }
          try method.invoke(s.index,in*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        }))
        work(new HeldRestoreWork.Scope {
          export s.{hasSourceLock,source,tags,ordinary,forgetEndedProof}
          def index=traced
          val journal=new HeldRestoreJournal.Journal {
            def current=if(verifying) throw failure else s.journal.current
            def anchor(life: Incarnation,version: String)=s.journal.anchor(life,version)
            def save(r: Row)=s.journal.save(r)
          }
        },x)
      }
    }
    assert(intercept[StorageFailure](new HeldRestoreSwitch(broken).install(p.h)) eq failure); assertEquals(p.row,p.h.row); assertEquals(p.head,None)
  }}
  for(field <- List("attempt","session")) test(s"a substituted cursor $field is not a stale preparation") { plant(SpaceForm.Piece,2,false) { p =>
    val r=p.h.row; val other=UUID.randomUUID()
    val fake=if(field=="attempt") r.cursor.copy(attempt=other) else r.cursor.copy(session=other)
    assertEquals(intercept[DomainError](p.switch.install(new Outcome.Prepared(r.copy(cursor=fake),p.h.token))).code,"conflict")
    assertEquals(p.row,r); assertEquals(p.head,None)
  }}
  test("reject partial and swapped handoffs; a consent cycle requires a newly proved attempt") { plant(SpaceForm.Piece,2,false) { p =>
    val h=p.h
    for(bad <- List(new Outcome.Prepared(h.row,RestoreToken(h.token.stage.copy(id=UUID.randomUUID.toString))),new Outcome.Prepared(h.row.copy(appended=StageProgress.Empty),h.token),
      new Outcome.Prepared(h.row.copy(effective=h.row.effective.copy(checkpoint="substituted")),h.token))) assertEquals(intercept[DomainError](p.switch.install(bad)).code,"conflict")
    p.f.indexing(false); p.f.indexing(true); assertEquals(intercept[DomainError](p.switch.install(h)).code,"stale-publication"); assertEquals(p.head,None)
    val p2=new HeldRestoreWriter(p.l.preparation); var step=p2.open(p.id); var i=0
    def partial=p.read(_.journal.current.filter(r => r.stage.nonEmpty && r.phase==HeldRestoreJournal.Phase.Append && r.cursor.attempt!=h.row.cursor.attempt))
    while(partial.isEmpty && step.isInstanceOf[Outcome.More] && i<1000) { step=p2.advance(step.asInstanceOf[Outcome.More].cursor,8); i+=1 }
    val unfinished=partial.get
    assertEquals(intercept[DomainError](p.switch.install(new Outcome.Prepared(unfinished,unfinished.stage.get))).code,"conflict")
    assertEquals(p.row,unfinished); assertEquals(p.head,None)
    val fresh=seal(p.l,p.id); assertNotEquals(fresh.token,h.token)
    assertEquals(fresh.token.stage.version,h.token.stage.version)
    val swapped=new Outcome.Prepared(fresh.row.copy(stage=Some(h.token)),h.token)
    assertEquals(intercept[DomainError](p.switch.install(swapped)).code,"conflict"); assertEquals(intercept[DomainError](p.switch.install(h)).code,"stale-publication")
    assertEquals(p.switch.install(fresh).at,fresh.row.cursor)
    assertEquals(intercept[DomainError](p.switch.install(h)).code,"stale-publication")
  }}
  for(commit <- List(false,true)) test(s"lost switch reply commit=$commit: observe both sides outside the failed scope, never repeat the write") { plant(SpaceForm.Piece,2,false) { p =>
    val supplied=unknown
    var completed=0
    var injected=0
    var observations=0
    val broken=if(commit) lostAfterCommit(p,supplied,() => ()) else new Forward(p.l) {
      override def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = {
        def step(s: HeldRestoreWork.Scope,xid: Option[String]): A = {
          val answer=work(s,xid); completed+=1; answer
        }
        try abortSwitchBeforeSubmit(p.a,real,id)(step)(supplied)
        catch { case e: StorageFailure =>
          // The strict failure argument exposes propagation after the step, not when the fixture first uses it.
          assertEquals(completed,1)
          assert(e eq supplied)
          injected+=1
          throw e
        }
      }
      override def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A = real.read(id,ended) { at =>
        val answer=work(at)
        if(injected!=0) observations+=1
        answer
      }
    }
    val s=new HeldRestoreSwitch(broken)
    if(commit) { val receipt=s.install(p.h); assertEquals(p.head,Some(receipt.head)); assertEquals(readonly(p).install(p.h),receipt) }
    else {
      val retry=intercept[StorageFailure](s.install(p.h)); assertEquals(retry.failureClass,StorageFailureClass.ConflictWithWriter); assert(retry.origin eq supplied)
      assertEquals(p.row,p.h.row); assertEquals(p.head,None); assertEquals(p.read(_.index.stageStatus(p.h.token.stage)).installed,None); p.switch.install(p.h)
      assertEquals(completed,1)
      assertEquals(injected,1)
      assertEquals(observations,1)
    }
  }}
  for(fault <- List("before receipt","in receipt","after receipt")) test(s"rollback $fault leaves the same port seal and no receipt") { plant(SpaceForm.Piece,2,false) { p =>
    val error=new IllegalStateException("injected failure")
    val broken=new Forward(p.l) {
      override def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A=real.write(id) { (s,x) =>
        val out=work(new HeldRestoreWork.Scope {
          export s.{hasSourceLock,index,source,tags,ordinary,forgetEndedProof}
          val journal=new HeldRestoreJournal.Journal {
            def current=s.journal.current
            def anchor(life: Incarnation,version: String)=s.journal.anchor(life,version)
            def save(r: Row): Unit = {
              assertEquals(s.index.manifestHead(id.toString),r.receipt.map(_.head)); if(fault=="before receipt") throw error
              s.journal.save(r); if(fault=="in receipt") throw error
            }
          }
        },x); assertEquals(s.journal.current.flatMap(_.receipt).map(_.head),s.index.manifestHead(id.toString)); throw error
      }
    }
    assert(intercept[IllegalStateException](new HeldRestoreSwitch(broken).install(p.h)) eq error)
    assertEquals(p.row,p.h.row); assertEquals(p.head,None); assertEquals(p.read(_.index.stageStatus(p.h.token.stage)),StageStatus(p.h.row.appended,p.h.row.verification,None))
    p.switch.install(p.h)
  }}
  test("replay needs the published identity and installed token, not a surviving source proof") { plant(SpaceForm.Piece,2,false) { p =>
    val receipt=p.switch.install(p.h)
    p.l.preparation.unit(p.id,true)(_.source.erase()); assertEquals(p.read(_.source.checkpoint()),None)
    assertEquals(readonly(p).install(p.h),receipt); assertEquals(p.head,Some(receipt.head))
  }}
  test("receipt alone over the original life and sealed token is neither committed nor a clean retry") { plant(SpaceForm.Piece,2,false) { p =>
    val failure=unknown
    val broken=new Forward(p.l) {
      override def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A =
        HeldMixedInstallFixture.receiptOnly(real,id,mixedInstall(p.a),failure)(work)
    }
    val recovery=new HeldMixedInstallFixture.Recovery(broken,failure)
    recovery.assertObserved(intercept[StorageFailure](new HeldRestoreSwitch(recovery).install(p.h)))
    val r=p.row.receipt.get; assertEquals(p.row,p.h.row.copy(receipt=Some(r))); assertEquals(p.head,None)
    assertEquals(p.read(_.index.incarnation(p.id.toString)),r.life); assertEquals(p.read(_.index.stageStatus(p.h.token.stage)).installed,None)
    assertEquals(intercept[DomainError](readonly(p).install(p.h)).code,"stale-publication")
    assertEquals(intercept[DomainError](new HeldRestoreWriter(p.l.preparation).open(p.id)).code,"conflict")
  }}
  test("an unavailable fresh observation is secondary to the original lost reply") { plant(SpaceForm.Piece,2,false) { p =>
    val failure=StorageFailure(StorageFailureClass.Unavailable,None,new RuntimeException("disconnected")); val secondary=unknown; var committed=false
    val broken=new Forward(lostAfterCommit(p,failure,() => committed=true)) {
      override def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A=if(committed) throw secondary else real.read(id,ended)(work)
    }
    val seen=intercept[StorageFailure](new HeldRestoreSwitch(broken).install(p.h)); assert(seen eq failure); assert(seen.getSuppressed.contains(secondary))
    assertEquals(p.head,Some(readonly(p).install(p.h).head))
  }}
  for(event <- List("head only","index purge","purge","successor","authority")) test(s"$event before observation cannot confirm the lost switch") { plant(SpaceForm.Piece,2,false) { p =>
    val failure=unknown; var written=Option.empty[Receipt]
    val broken=lostAfterCommit(p,failure,() => {
      written=p.row.receipt
      event match {
        case "head only" => HeldMixedInstallFixture.headOnly(p.l,p.h.row,written.get,mixedInstall(p.a))
        case "index purge" => p.f.verifyWrite((index,_) => index.purgeManifest(p.id.toString,written.get.life))
        case "purge" => p.f.purgeFilled(p.id)
        case "successor" => p.publishB()
        case _ => p.f.indexing(false); p.f.indexing(true)
      }
    })
    val recovery=Option.when(event=="head only")(new HeldMixedInstallFixture.Recovery(broken,failure))
    val seen=intercept[StorageFailure](new HeldRestoreSwitch(recovery.getOrElse(broken)).install(p.h))
    recovery match {
      case Some(r) => r.assertObserved(seen)
      case None => assert(seen eq failure)
    }
    assert(written.nonEmpty)
    event match {
      case "authority" => assertEquals(readonly(p).install(p.h),written.get)
      case "head only" => assertEquals(p.head,written.map(_.head)); assertEquals(p.row.receipt,None)
      case _ => assertNotEquals(p.head,written.map(_.head)); assertEquals(intercept[DomainError](p.switch.install(p.h)).code,"stale-publication")
    }
  }}
  for(heldFirst <- List(false,true)) test(s"competing ordinary publication, held first=$heldFirst") { plant(SpaceForm.Piece,2,false) { p =>
    val c=p.a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get; val trace=new PiecesCarryFixture.Trace(16)
    if(heldFirst) {
      var held=Option.empty[Receipt]; trace.committed=() => if(trace.sealedVersion && held.isEmpty) held=Some(p.switch.install(p.h))
      val error=intercept[StorageFailure](contest(p.f,p.a,trace,c)); assertEquals(error.failureClass,StorageFailureClass.ConflictWithWriter)
      assert(ProductCall.switchRace(error))
      assertEquals(p.head,held.map(_.head)); assert(held.nonEmpty); assertEquals(p.f.archive.session(Owner,p.id).view.generationId,Some(p.h.row.seal.binding.source.generation))
      assertEquals(p.f.transitionJob(c.jobId).state,chronicle.api.JobState.Running)
      assert(p.a.publishProblems(c,rows(c,2,direction)))
    } else {
      val overtaken=new Forward(p.l) {
        override def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = {
          assert(p.a.publishProblems(c,rows(c,2,direction))); real.write(id)(work)
        }
      }
      assertEquals(intercept[DomainError](new HeldRestoreSwitch(overtaken).install(p.h)).code,"stale-publication")
    }
    val point=p.head.get
    val candidate=p.f.archive.session(Owner,p.id).view.generationId.get
    val latest=p.read(_.ordinary(PiecesPreparationJournal.Key(p.id,candidate)).last)
    assertEquals(latest.receipt,Some(PiecesPreparationJournal.Receipt.Installed(point.pin))); assertEquals(p.f.transitionJob(c.jobId).state,chronicle.api.JobState.Complete)
    assertEquals(intercept[DomainError](p.switch.install(p.h)).code,"stale-publication"); assertEquals(p.head,Some(point))
  }}
}
