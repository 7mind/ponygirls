package chronicle

import java.util.UUID
import scala.concurrent.duration.*
import java.lang.reflect.{InvocationTargetException,Proxy}
import ponygirls.retrieval.*
import chronicle.api.Chunk
import PiecesPreparationContract.{Owner,Fixture as PublicationFixture,request,claim,rows}
import HeldRestorePreparation.{Outcome,Cursor}
import HeldRestoreJournal.{Row,Phase}

private[chronicle] abstract class HeldRestorePreparationContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  override val munitTimeout=2.minutes
  private[chronicle] final def heldBackend=backend
  private[chronicle] def lane(a: SessionArchive): HeldRestoreWork.Lane
  private[chronicle] def maintenance(a: SessionArchive): Unit
  protected def damagePosting(a: SessionArchive,chunk: UUID): Unit
  protected def ordinals(a: SessionArchive,generation: UUID,count: Int): Vector[Option[Int]]
  private[chronicle] val config=PiecesCarryFixture.config
  private[chronicle] val next=config.copy(embedding=config.embedding.copy(revision="restore-same-width"))
  private val direction=List(0.6251234,-0.75,0.0)
  private[chronicle] final case class Plant(id: UUID,g: UUID,job: Claim,chunks: Vector[Chunk]) {
    def key=PiecesPreparationJournal.Key(id,g)
    def pairs=SessionProjection.publishedAttributes(SessionProjection.Publication(g,1,None,job.snapshot.metadata,chunks.flatMap(_.tags).distinct.toList)).sorted(using ProjectionAttribute.ordering)
  }
  private[chronicle] def plant(f: PublicationFixture,n: Int,v: List[Double]=direction,labels: Int=3): Plant = {
    val id=f.archive.ingest(Owner,request(n,None,0)).sessionId; val c=claim(f,config)
    val made=Vector.newBuilder[Chunk]; val actual=rows(c,labels,v)
    assert(f.withoutPreparation(f.archive.publishProblems(c,new ProblemRows {
      def parent=actual.parent
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit)=actual.passages(from)(write)
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit)=actual.pieces(from,stored) { (at,page) => made++=page.map(_.chunk); write(at,page) }
    })))
    Plant(id,f.archive.session(Owner,id).view.generationId.get,c,made.result())
  }
  private[chronicle] def fixture(test: (PublicationFixture,Plant,SessionArchive,HeldRestoreWork.Lane) => Unit,count: Int=2): Unit = backend.use(config,SpaceForm.Piece) { f =>
    val h=plant(f,count); val a=f.startTransitionProfile(next)._1; test(f,h,a,lane(a))
  }
  private[chronicle] def saved(l: HeldRestoreWork.Lane,id: UUID)=l.unit(id,false)(_.journal.current)
  private def durable(l: HeldRestoreWork.Lane,id: UUID) = l.unit(id,false)(s =>
    (s.journal.current,s.source.checkpoint(),s.index.incarnation(id.toString)))
  private[chronicle] def drive(p: HeldRestorePreparation,initial: Outcome,width: Int)(stop: Outcome => Boolean): Outcome = {
    var out=initial; var i=0
    while(!stop(out) && out.isInstanceOf[Outcome.More] && i<10000) { out=p.advance(out.asInstanceOf[Outcome.More].cursor,width); i+=1 }
    assert(i<10000); out
  }
  private[chronicle] def at(id: UUID,real: HeldRestoreWork.Lane,phase: Phase): Row = {
    val p=new HeldRestoreWriter(real)
    drive(p,p.open(id),16) {
      case Outcome.More(Cursor.Preparing(cursor)) => saved(real,id).exists(r => r.phase==phase && r.cursor==cursor)
      case _ => false
    }; val row=saved(real,id).get
    assertEquals(row.phase,phase); row
  }
  private def unknown=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("disconnected"))
  /** Apply the step in its real scope and propagate the armed pre-submit failure after scope exit. */
  protected def abortPreparationBeforeSubmit[A](a: SessionArchive,real: HeldRestoreWork.Lane,id: UUID,proofWrite: Boolean)
    (action: HeldRestoreWork.Scope => A)(simulated: => StorageFailure): Nothing =
    real.unit[Nothing](id,proofWrite) { s => action(s); throw simulated }
  private final class LoseBeforeSubmit(a: SessionArchive,real: HeldRestoreWork.Lane,afterAbort: UUID => Unit = _ => ()) extends HeldRestoreWork.Lane {
    private var completed=0
    private var requests=0
    private var observations=0
    private var aborted=false
    def unit[A](id: UUID,writing: Boolean)(action: HeldRestoreWork.Scope => A): A =
      if(aborted) real.unit(id,writing) { s => observations+=1; action(s) }
      else {
        val supplied=unknown
        val error=intercept[StorageFailure] {
          abortPreparationBeforeSubmit(a,real,id,writing) { s =>
            val answer=action(s); completed+=1; answer
          } {
            // Apply the step in its open unit before asking for the failure that aborts submission.
            requests+=1
            assertEquals(completed,1)
            supplied
          }
        }
        assert(error eq supplied)
        afterAbort(id)
        aborted=true
        throw error
      }

    def assertRecovered(): Unit = {
      assertEquals(completed,1)
      assertEquals(requests,1)
      assertEquals(observations,1)
    }
  }
  private[chronicle] def loseAfterCommit(real: HeldRestoreWork.Lane,after: () => Unit=() => (),supplied: => StorageFailure=unknown): HeldRestoreWork.Lane = new HeldRestoreWork.Lane {
    var fault=true
    def unit[A](id: UUID,writing: Boolean)(action: HeldRestoreWork.Scope => A): A = {
      val answer=real.unit(id,writing)(action)
      if(fault) { fault=false; after(); throw supplied }; answer
    }
  }
  /** The joined call can verify several real pages before it returns the first completed seal. */
  private def loseFinalSealReply(real: HeldRestoreWork.Lane,supplied: StorageFailure)
    (after: Outcome.Prepared => Unit)(observe: HeldRestoreWork.Lane): HeldRestoreWork.Lane = new HeldRestoreWork.Lane {
    private var lost=false
    def unit[A](id: UUID,writing: Boolean)(action: HeldRestoreWork.Scope => A): A =
      if(lost) observe.unit(id,writing)(action)
      else {
        val answer=real.unit(id,writing)(action)
        answer match {
          case done: Outcome.Prepared => lost=true; after(done); throw supplied
          case _ => answer
        }
      }
  }
  private def dark(index: RetrievalReads,id: UUID): Unit = for(reader <- List(Owner,"b")) {
    val admitted=SourceAdmission.Reader(reader); val among=Some(SourceIds.of(Set(id.toString))); val now=EpochSeconds.fromInstant(MemoryStore.start)
    val q=RetrievalQuery(admitted,"finding",RetrievalMode.Lexical,Vector.empty,false,0,10,now,None,among)
    assertEquals(index.search(q,None).hits,Nil); assertEquals(index.search(q.copy(mode=RetrievalMode.Semantic),Some(direction)).hits,Nil)
    assertEquals(index.facets(FacetsQuery(RetrievalScope(admitted,Vector.empty,false,now,among),ValueCorpus.Publications,
      Vector(FacetField(0,SessionProjection.Keys.publishedTag.key,5)),ValuesBudget.Unrestricted)),Nil)
    assertEquals(index.manifestHead(id.toString),None)
  }
  private[chronicle] def sealedCheckpoint(f: PublicationFixture,end: Outcome.Prepared,progress: StageProgress,count: Int): Unit = {
    assertEquals(end.row.appended.next,count)
    assert(end.row.verification.exists(_.sealedVersion))
    if(backend.pieceCountSealCursor) assertEquals(end.row.verification,Some(SealProgress(count,true)))
    assertEquals(f.readIndex((i,_) => i.stageStatus(end.token.stage)),StageStatus(progress,end.row.verification,None))
  }
  private def captured(real: HeldRestoreWork.Lane)(see: (String,Array[AnyRef]) => Unit): HeldRestoreWork.Lane = new HeldRestoreWork.Lane {
    def unit[A](id: UUID,writing: Boolean)(work: HeldRestoreWork.Scope => A): A = real.unit(id,writing) { s =>
      val forwarding=classOf[RetrievalUnit].cast(Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[RetrievalUnit]),(_,method,args) => {
        val in=Option(args).getOrElse(Array.empty[AnyRef]); see(method.getName,in)
        try method.invoke(s.index,in*) catch { case e: InvocationTargetException => throw e.getCause }
      }))
      work(new HeldRestoreWork.Scope { def forgetEndedProof(r: Row)=s.forgetEndedProof(r); def hasSourceLock=s.hasSourceLock; def tags=s.tags; def index=forwarding; def source=s.source; def journal=s.journal; def ordinary=s.ordinary })
    }
  }
  for(kind <- List("identical","different","split")) test(s"lost description begin and a contested $kind page") { backend.use(config,SpaceForm.Piece) { f =>
    val h=plant(f,145,labels=146); val real=lane(f.startTransitionProfile(next)._1)
    val before=at(h.id,real,Phase.Description)
    var physical: Option[AnyRef]=None; var committed=Option.empty[Row]
    val broken=loseAfterCommit(real,() => {
      val r=saved(real,h.id).get; committed=Some(r); assert(r.pairs.count>0); assertEquals(r.stage,None)
      val remaining=h.pairs.drop(r.pairs.count); assert(remaining.size>1)
      val offer=kind match {
        case "identical" => remaining
        case "different" => remaining.updated(remaining.size-1,remaining.last.copy(value=AttributeValue(remaining.last.value.value+"-other")))
        case _ => remaining.take(1)
      }
      assertEquals(f.verifyWrite((index,_) => index.appendDescription(r.description.get,r.pairs.count,offer)),r.pairs.count+offer.size)
      physical=Some(f.readTransition((_,_,_,drafts) => drafts))
    })
    def advance()=new HeldRestoreWriter(broken).advance(Cursor.Preparing(before.cursor),1)
    if(kind=="identical") { assert(advance().isInstanceOf[Outcome.More]); assertEquals(saved(real,h.id).get.pairs.count,h.pairs.size) }
    else { assertEquals(intercept[RetrievalError](advance()).code,"conflict"); assertEquals(saved(real,h.id),committed) }
    assertEquals(Some(f.readTransition((_,_,_,drafts) => drafts)),physical)
  }}
  for(form <- backend.forms; width <- List(1,9)) test(s"$form width $width: reproduce the exact earlier publication and stop uninstalled") {
    backend.use(config,form) { f =>
      if(form==SpaceForm.Text) plant(f,4,List(3,4,0).map(_.toDouble))
      val h=plant(f,4); val ties=ordinals(f.archive,h.g,4); val a=f.startTransitionProfile(next)._1
      a.ingest(Owner,request(5,Some(h.job.snapshot.source),1)); if(width==1) f.indexing(false)
      val real=lane(a); val initial=f.readTransition((j,i,heads,_) => (j.history(h.key),heads.manifestHead(h.id.toString),i.admissionAccounts(None,16),i.admissionMemberships(None,16)))
      val job=f.transitionJob(h.job.jobId); val pieces=Vector.newBuilder[RestorePiece]; val pairs=Vector.newBuilder[ProjectionAttribute]
      val traced=captured(real) { (name,args) => name match {
        case "restorePart" => pieces++=args(1).asInstanceOf[RestorePart.Chunks].pieces
        case "appendDescription" => pairs++=args(2).asInstanceOf[Vector[ProjectionAttribute]]
        case "restore" | "installStage" | "stagePart" | "setAdmissionEnabled" | "setAdmissionMembership" => fail(s"unexpected $name")
        case _ => ()
      }}
      val p=new HeldRestoreWriter(traced)
      val end=drive(p,p.open(h.id),width) { _ =>
        real.unit(h.id,false)(s => dark(s.index,h.id))
        assertEquals(f.readTransition((j,i,heads,_) => (j.history(h.key),heads.manifestHead(h.id.toString),i.admissionAccounts(None,16),i.admissionMemberships(None,16))),initial)
        assertEquals(f.transitionJob(h.job.jobId),job); false
      }.asInstanceOf[Outcome.Prepared]
      val values=if(form==SpaceForm.Piece) direction.map(_.toFloat.toDouble) else List(0.6f,0.8f,0f).map(x => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x)).toDouble)
      val wanted=h.chunks.zip(ties).map { (ch,o) => RestorePiece(InputChunk.withSegments(ch.id.toString,ch.text,ChunkProvenance("piece",None,None,None),
        Vector(ch.text,ch.summary,ch.tags.mkString(" "))),HeldOrdinal.Legacy(o),Some(values)) }
      assertEquals(pieces.result(),wanted); assertEquals(pairs.result(),h.pairs)
      val progress=wanted.foldLeft(StageProgress.Empty)(HeldProgress.append); assertEquals(end.row.appended,progress)
      assertEquals(end.row.seal.binding.profile,IndexProfileCatalog.current(config).preferred)
      assertEquals(end.row.effective.held.contentDigest,progress.digest); assertEquals(end.row.seal.binding.source.revisionBinding,h.job.revisionBinding.id)
      assertEquals(new HeldRestoreWriter(real).open(h.id),end)
      sealedCheckpoint(f,end,progress,wanted.size)
    }
  }
  for(commit <- List(false,true)) test(s"commit=$commit: every restore checkpoint recovers under a new worker including the last pair page and both seal pages") {
    fixture({ (f,h,a,real) =>
      val p=new HeldRestoreWriter(real); var out=p.open(h.id); var partial=false; var sawLast=false; var i=0
      while(out.isInstanceOf[Outcome.More] && i<200) {
        val cursor=out.asInstanceOf[Outcome.More].cursor
        val prev=saved(real,h.id)
        out=cursor match {
          case _: Cursor.Proof => p.advance(cursor,128)
          case Cursor.Target(b) if b.fence.incarnation.live => p.advance(cursor,128)
          case _ if commit => new HeldRestoreWriter(loseAfterCommit(real)).advance(cursor,128)
          case _ =>
            val before=durable(real,h.id)
            val fault=new LoseBeforeSubmit(a,real,id => assertEquals(durable(real,id),before))
            val answer=new HeldRestoreWriter(fault).advance(cursor,128)
            fault.assertRecovered()
            answer
        }
        i+=1
        val r=saved(real,h.id)
        sawLast ||= r.exists(x => x.pairs.count==h.pairs.size && x.phase==Phase.Pairs)
        partial ||= r.exists(_.verification.exists(v => v.checked>0 && !v.sealedVersion))
        if(prev!=r && r.exists(x => x.phase==Phase.Append || x.phase==Phase.Sealed || x.phase==Phase.Pairs)) maintenance(a)
      }
      val end=out.asInstanceOf[Outcome.Prepared]; assert(partial && sawLast); sealedCheckpoint(f,end,end.row.appended,h.chunks.size)
      assertEquals(new HeldRestoreWriter(real).open(h.id),out); assertEquals(f.joined((j,_) => j.history(h.key)),Vector.empty)
    },129)
  }
  test("consent cycles invalidate the old work; collected stage is replaced only by its entire token") { fixture({ (f,h,a,real) =>
    val old=at(h.id,real,Phase.Append); val token=old.stage.get; f.indexing(false); f.indexing(true)
    val p=new HeldRestoreWriter(real); assertEquals(p.advance(Cursor.Preparing(old.cursor),5),Outcome.Stale)
    val next=at(h.id,real,Phase.Description); assertNotEquals(next.seal.attempt,old.seal.attempt)
    assertEquals(next.effective.target.version,old.effective.target.version); assertEquals(next.effective.target.replaces,Some(token.stage))
    maintenance(a); assertEquals(intercept[RetrievalError](f.readIndex((i,_) => i.stageStatus(token.stage))).code,"stale-claim")
    val written=drive(p,p.open(h.id),2)(_ => false).asInstanceOf[Outcome.Prepared]; assertNotEquals(written.token,token)
    assertEquals(written.row.effective.target.replaces,Some(token.stage)); assertEquals(written.row.appended.digest,old.effective.held.contentDigest)
  })}
  for(kind <- List("identical","different","split")) test(s"rolled-back description begin and a contested $kind page") { fixture({ (f,h,a,l) =>
    val before=at(h.id,l,Phase.Description); val target=before.effective.target
    val offer=kind match {
      case "identical" => h.pairs
      case "different" => h.pairs.updated(0,SessionProjection.Keys.publishedBranch.pair("other"))
      case _ => h.pairs.take(1)
    }
    var competed=false
    val fault=new LoseBeforeSubmit(a,l,id => {
      assertEquals(saved(l,id),Some(before))
      f.verifyWrite { (i,_) =>
        val token=i.beginDescription(DescriptionSpec(target.source,target.incarnation,DescriptionTarget.Install(target.version,target.expected,target.owners),
          target.description.request,ManifestDescription(Vector.empty,Set.empty,true,false,None),h.pairs.size))
        assertEquals(token,target.description); assertEquals(i.appendDescription(token,0,offer),offer.size)
      }
      competed=true
    })
    def resume()=new HeldRestoreWriter(fault).advance(Cursor.Preparing(before.cursor),1)
    if(kind=="identical") { assert(resume().isInstanceOf[Outcome.More]); assertEquals(saved(l,h.id).get.pairs.count,h.pairs.size) }
    else {
      assertEquals(intercept[RetrievalError](resume()).code,"conflict"); assertEquals(saved(l,h.id),Some(before))
      assertEquals(intercept[RetrievalError](new HeldRestoreWriter(l).advance(Cursor.Preparing(before.cursor),1)).code,"conflict")
      assertEquals(saved(l,h.id),Some(before))
    }
    assert(competed)
    fault.assertRecovered()
  })}
  test("a replacement-bearing begin probe refuses another predecessor differing only in token ID") { fixture({ (f,h,_,l) =>
    val old=at(h.id,l,Phase.Append).stage.get.stage; f.indexing(false); f.indexing(true)
    val before=at(h.id,l,Phase.Begin); assertEquals(before.effective.target.replaces,Some(old))
    val wrong=old.copy(id=UUID.randomUUID().toString)
    val altered=captured(l) { (name,args) => if(name=="beginRestore") {
      val offered=args(0).asInstanceOf[RestoreSpec]; val probe=args(2).asInstanceOf[HeldProof]
      val bad=offered.copy(target=offered.target.copy(replaces=Some(wrong)))
      assert(probe.verify(HeldAccess.Import(offered))); assert(!probe.verify(HeldAccess.Import(bad))); args(0)=bad
    }}
    def port=f.readTransition((_,i,_,drafts) => (PiecesSwitch.point(i,h.id.toString),drafts))
    val prior=port
    assertEquals(intercept[RetrievalError](new HeldRestoreWriter(altered).advance(Cursor.Preparing(before.cursor),1)).code,"conflict")
    assertEquals(port,prior); assertEquals(saved(l,h.id),Some(before)); assertEquals(l.unit(h.id,false)(_.journal.anchor(old.incarnation,old.version)),Some(old))
    val next=at(h.id,l,Phase.Append); assertEquals(next.effective,before.effective); assertNotEquals(next.stage,Some(RestoreToken(old)))
  })}
  test("purge at a nonzero nonfinal append offset invalidates both cursor and token") { fixture({ (f,h,_,l) =>
    val p=new HeldRestoreWriter(l); val start=at(h.id,l,Phase.Append)
    val cursor=p.advance(Cursor.Preparing(start.cursor),1).asInstanceOf[Outcome.More].cursor
    val part=saved(l,h.id).get; assert(part.appended.next>0 && part.appended.next<part.seal.binding.count)
    val t=part.stage.get.stage; assertEquals(f.readIndex((i,_) => i.stageStatus(t)).appended,part.appended)
    f.purgeFilled(h.id); val life=f.verifyWrite { (i,_) =>
      val absent=i.incarnation(h.id.toString); i.createIncarnation(h.id.toString,absent)(!absent.live)
    }; assertNotEquals(life,t.incarnation)
    assertEquals(p.advance(cursor,1),Outcome.Stale); assertEquals(intercept[RetrievalError](f.readIndex((i,_) => i.stageStatus(t))).code,"stale-claim")
    assertEquals(f.readIndex((i,_) => PiecesSwitch.point(i,h.id.toString)),PiecesSwitch.IndexPoint(life,None)); assertEquals(saved(l,h.id),Some(part))
  },129)}
  test("resume from a generated-tag seek after losing the final nonempty description page acknowledgement") {
    backend.use(config,SpaceForm.Piece) { f =>
      val h=plant(f,145,labels=146); val a=f.startTransitionProfile(next)._1; val l=lane(a)
      val prefix=at(h.id,l,Phase.Pairs); val p=new HeldRestoreWriter(l)
      assert(prefix.pairs.count>0 && prefix.pairs.count<h.pairs.size); assert(prefix.seek.exists(_.fixed.isEmpty))
      val pages=Vector.newBuilder[Vector[ProjectionAttribute]]
      val replay=captured(loseAfterCommit(l)) { (name,args) => if(name=="appendDescription") pages+=args(2).asInstanceOf[Vector[ProjectionAttribute]] }
      val worker=new HeldRestoreWriter(replay); val committed=worker.advance(Cursor.Preparing(prefix.cursor),3)
      val offered=pages.result(); assertEquals(offered,Vector.fill(2)(h.pairs.drop(prefix.pairs.count)))
      val last=saved(l,h.id).get; assertEquals(last.pairs.count,h.pairs.size)
      assertEquals(drive(p,committed,2)(_ => false).asInstanceOf[Outcome.Prepared].row.pairs,last.seal.pairs)
    }
  }
  test("late creator cannot revive purged source; stable damaged posting leaves only a reusable empty life") { fixture({ (f,h,a,real) =>
    val p=new HeldRestoreWriter(real); val absent=p.open(h.id).asInstanceOf[Outcome.More].cursor
    val live=p.advance(absent,1); val point=f.readIndex((i,_) => PiecesSwitch.point(i,h.id.toString)); assert(point.life.live && point.head.isEmpty)
    damagePosting(a,h.chunks.last.id); assertEquals(drive(p,live,1)(_ => false),Outcome.Omitted(h.id,h.g,HeldPiecesProof.Reason.Posting))
    assertEquals(saved(real,h.id),None); assertEquals(f.readIndex((i,_) => PiecesSwitch.point(i,h.id.toString)),point)
    f.purgeFilled(h.id); assertEquals(p.open(h.id),Outcome.Absent); assertEquals(p.advance(absent,1),Outcome.Stale)
    assert(!f.readIndex((i,_) => i.incarnation(h.id.toString)).live)
  })}
  test("missing source and same-space annotation cannot create; prior profile omission requires reconciliation first") {
    backend.use(config,SpaceForm.Piece) { f => val h=plant(f,1); val a=f.startTransitionProfile(config.copy(annotation=config.annotation.copy(model="same-space")))._1
      val p=new HeldRestoreWriter(lane(a)); assertEquals(p.open(UUID.randomUUID()),Outcome.Absent); assertEquals(p.open(h.id),Outcome.SameSpace)
      assert(!f.readIndex((i,_) => i.incarnation(h.id.toString)).live)
    }
    val (catalog,old)=PiecesPreparationContract.alternate(config)
    backend.withAlternate(config,catalog) { f =>
      f.retarget(old.profile,1); val id=f.archive.ingest(Owner,request(1,None,0)).sessionId; val c=f.archive.claim(Set(old.profile),ClaimScope.Owner(Owner),300).get
      assert(f.archive.publishProblems(c,rows(c,1,direction))); val key=PiecesPreparationJournal.Key(id,f.archive.session(Owner,id).view.generationId.get)
      def state=f.joined((j,i) => (j.history(key),PiecesSwitch.point(i,id.toString))); val before=state
      assertEquals(before._1.last.reason,Some(PiecesPreparationJournal.Reason.Profile)); assertEquals(new HeldRestoreWriter(lane(f.archive)).open(id),Outcome.Reconcile(key)); assertEquals(state,before)
    }
  }
  test("a publication without description pairs exhausts at begin and still seals") { backend.use(config,SpaceForm.Piece) { f =>
    val req=request(0,None,0); val metadata=req.metadata.copy(project=None,gitBranch=None,startedAt=None,tags=Nil)
    val id=f.archive.ingest(Owner,req.copy(metadata=metadata)).sessionId; val c=claim(f,config)
    assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,0,direction))))
    val l=lane(f.startTransitionProfile(next)._1); val p=new HeldRestoreWriter(l); val r=at(id,l,Phase.Description)
    assertEquals(r.seal.pairs.count,0)
    val continued=p.advance(Cursor.Preparing(r.cursor),1); val begun=saved(l,id).get
    assertEquals(begun.phase,Phase.Begin); assertEquals(begun.description,Some(r.seal.request.target.description)); assertEquals(begun.pairs,r.seal.pairs)
    val done=drive(p,continued,1)(_ => false).asInstanceOf[Outcome.Prepared]
    sealedCheckpoint(f,done,StageProgress.Empty,0)
  }}
  test("zero pieces still require the sealed earlier-space header") { fixture({ (f,h,_,l) =>
    val p=new HeldRestoreWriter(l); val r=drive(p,p.open(h.id),2)(_ => false).asInstanceOf[Outcome.Prepared]
    assertEquals(r.row.appended,StageProgress.Empty); assertEquals(r.row.pairs.count,h.pairs.size)
    sealedCheckpoint(f,r,StageProgress.Empty,0)
  },0)}
  for(phase <- List(Phase.Pairs,Phase.Verify,Phase.Sealed)) test(s"purge at $phase fences old worker without touching a recreated life") { fixture({ (f,h,_,real) =>
    val before=at(h.id,real,phase); f.purgeFilled(h.id)
    val recreated=f.verifyWrite { (i,_) => val absent=i.incarnation(h.id.toString); i.createIncarnation(h.id.toString,absent)(!absent.live) }
    val p=new HeldRestoreWriter(real); assertEquals(p.advance(Cursor.Preparing(before.cursor),1),Outcome.Stale); assertEquals(p.open(h.id),Outcome.Absent)
    assertEquals(f.readIndex((i,_) => i.incarnation(h.id.toString)),recreated); before.stage.foreach(t => assertEquals(intercept[RetrievalError](f.readIndex((i,_) => i.stageStatus(t.stage))).code,"stale-claim"))
  })}
  test("substituting NULL, non-slot, dense or a same-width vector in the offered leaf cannot advance either checkpoint") { fixture({ (f,h,_,l) =>
    val r=at(h.id,l,Phase.Append); def status=f.readIndex((i,_) => i.stageStatus(r.stage.get.stage)); val before=status
    val substitutes=List[RestorePiece => RestorePiece](_.copy(ordinal=HeldOrdinal.Legacy(None)),_.copy(ordinal=HeldOrdinal.Legacy(Some(37))),
      _.copy(ordinal=HeldOrdinal.Dense),_.copy(components=Some(List(-1d,0d,0d))))
    for(change <- substitutes) {
      val altered=captured(l) { (name,args) => if(name=="restorePart") {
        val offered=args(1).asInstanceOf[RestorePart.Chunks]; assertEquals(offered.pieces.head.ordinal,HeldOrdinal.Legacy(Some(0)))
        args(1)=offered.copy(pieces=offered.pieces.updated(0,change(offered.pieces.head)))
      }}
      assertEquals(intercept[DomainError](new HeldRestoreWriter(altered).advance(Cursor.Preparing(r.cursor),3)).code,"conflict")
      assertEquals(status,before); assertEquals(saved(l,h.id),Some(r))
    }
  })}
  test("handoff probes reject substitutions, expire with the joint borrow and recheck changed standing") { fixture({ (f,h,_,l) =>
    val p=new HeldRestoreWriter(l); val done=drive(p,p.open(h.id),3)(_ => false).asInstanceOf[Outcome.Prepared]
    val fresh=done.row.effective; val t=fresh.target; val held=fresh.held
    val other=ManifestMode.Vectors(SearchUnits.profile(IndexProfileCatalog.current(next).preferred),held.vectors.form)
    val wrong=StageToken(t.description.namespace,t.source,t.incarnation,t.version,done.token.stage.id)
    val requests=List(fresh.copy(checkpoint="other"),fresh.copy(held=held.copy(source=t.source)),fresh.copy(held=held.copy(namespace=t.description.namespace)),
      fresh.copy(target=t.copy(source="other")),fresh.copy(target=t.copy(incarnation=t.incarnation.copy(epoch=t.incarnation.epoch+1))),
      fresh.copy(target=t.copy(description=t.description.copy(namespace=SessionProjection.headsNamespace))),fresh.copy(target=t.copy(owners=Set("b"))),
      fresh.copy(target=t.copy(mode=other)),fresh.copy(target=t.copy(replaces=Some(wrong))))
    val escaped=l.unit(h.id,false)(s => p.withPrepared(s,done) { (proof,authority) =>
      assertEquals(authority(),Some(t.authority)); assert(proof.verify(HeldAccess.Import(fresh)))
      requests.foreach(r => assert(!proof.verify(HeldAccess.Import(r)))); assert(!proof.verify(HeldAccess.Export(held))); proof
    })
    val before=saved(l,h.id)
    for(bad <- requests) {
      intercept[RetrievalError] { l.unit(h.id,false) { s => p.withPrepared(s,done) { (proof,authority) =>
        s.index.beginRestore(bad)(authority(),proof)
      }}}
      assertEquals(saved(l,h.id),before)
    }
    intercept[IllegalStateException](escaped.verify(HeldAccess.Import(fresh)))
    val target=done.row.seal.binding.fence.target.get; f.retarget(target.profile,target.epoch+1)
    assertEquals(intercept[DomainError](l.unit(h.id,false)(s => p.withPrepared(s,done)((_,_) => ()))).code,"stale-publication")
    assertEquals(p.advance(Cursor.Preparing(done.row.cursor),1),Outcome.Stale)
  })}
  test("lost final seal reply plus a superseding publication preserves uncertainty") { fixture({ (f,h,a,l) =>
    val r=at(h.id,l,Phase.Verify); val supplied=unknown
    val writer=new HeldRestoreWriter(loseFinalSealReply(l,supplied) { done =>
      sealedCheckpoint(f,done,done.row.appended,h.chunks.size)
      a.ingest(Owner,request(3,Some(h.job.snapshot.source),1)); val c=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
      assert(a.publishProblems(c,rows(c,2,direction)))
    }(l))
    assert(intercept[StorageFailure](drive(writer,Outcome.More(Cursor.Preparing(r.cursor)),3)(_ => false)) eq supplied)
    assertEquals(new HeldRestoreWriter(l).advance(Cursor.Preparing(r.cursor),3),Outcome.Stale)
    assert(f.readIndex((i,_) => i.manifestHead(h.id.toString)).forall(_.pin.id!=r.stage.get.stage.id))
  })}
  test("fresh observation failure after seal cannot turn an unknown into success") { fixture({ (f,h,_,l) =>
    val r=at(h.id,l,Phase.Verify); val u=unknown
    val unavailable=new HeldRestoreWork.Lane {
      def unit[A](id: UUID,writing: Boolean)(action: HeldRestoreWork.Scope => A): A =
        throw StorageFailure(StorageFailureClass.Unavailable,None,new RuntimeException("not observable"))
    }
    var committed=Option.empty[Outcome.Prepared]
    val p=new HeldRestoreWriter(loseFinalSealReply(l,u)(done => committed=Some(done))(unavailable))
    assert(intercept[StorageFailure](drive(p,Outcome.More(Cursor.Preparing(r.cursor)),2)(_ => false)) eq u)
    val reopened=new HeldRestoreWriter(l).open(h.id)
    assert(reopened.isInstanceOf[Outcome.Prepared])
    val done=committed.get; assertEquals(reopened,done)
    sealedCheckpoint(f,done,done.row.appended,h.chunks.size)
  })}
  test("journal failure after real restore append rolls back both participants") { fixture({ (f,h,_,l) =>
    val r=at(h.id,l,Phase.Append); def index=f.readIndex((i,_) => i.stageStatus(r.stage.get.stage)); val before=index
    val crash=new IllegalStateException("checkpoint fault"); val p=new HeldRestoreWriter(new HeldRestoreWork.Lane {
      def unit[A](id: UUID,writing: Boolean)(work: HeldRestoreWork.Scope => A)=l.unit(id,writing) { s =>
        val j=new HeldRestoreJournal.Journal {
          def current=s.journal.current
          def anchor(life: Incarnation,version: String)=s.journal.anchor(life,version)
          def save(row: Row): Unit={ s.journal.save(row); throw crash }
        }
        work(new HeldRestoreWork.Scope { def forgetEndedProof(r: Row)=s.forgetEndedProof(r); def hasSourceLock=s.hasSourceLock; def tags=s.tags; def index=s.index; def journal=j; def ordinary=s.ordinary; def source=s.source })
      }
    }); assert(intercept[IllegalStateException](p.advance(Cursor.Preparing(r.cursor),1)) eq crash)
    assertEquals(index,before); assertEquals(saved(l,h.id),Some(r))
  })}
  test("caught restore refusal is sticky and rolls back an earlier write to the same journal") { fixture({ (f,h,_,l) =>
    val r=at(h.id,l,Phase.Append); val token=r.stage.get; val t=token.stage
    val status=f.readIndex((i,_) => i.stageStatus(t))
    val retired=r.copy(cursor=r.cursor.copy(sequence=Math.incrementExact(r.cursor.sequence)),phase=Phase.Retired)
    var caughtSealRefusal=false
    val e=intercept[RetrievalError] { l.unit(h.id,false) { s =>
      s.journal.save(retired)
      assertEquals(s.journal.current,Some(retired))
      val sealRefusal=intercept[RetrievalError](s.index.sealRestore(token,r.appended,0)(None,new HeldProof { def verify(a: HeldAccess)=false }))
      assertEquals(sealRefusal.code,"stale-claim")
      caughtSealRefusal=true
    }}
    assert(caughtSealRefusal); assertEquals(e.code,"stale-claim")
    assertEquals(saved(l,h.id),Some(r)); assertEquals(f.readIndex((i,_) => i.stageStatus(t)),status)
    assertEquals(l.unit(h.id,false)(_.journal.anchor(t.incarnation,t.version)),Some(t))
  })}
  test("two workers offered the same prefix cannot skip or allocate a second stage") { fixture({ (_,h,_,l) =>
    val row=at(h.id,l,Phase.Begin); val gate=new java.util.concurrent.CountDownLatch(1)
    def contender()=UploadHooks.started("contending-restore") {
      assert(gate.await(UploadHooks.patience.toSeconds,java.util.concurrent.TimeUnit.SECONDS))
      try Some(new HeldRestoreWriter(l).advance(Cursor.Preparing(row.cursor),1)) catch {
        case e: StorageFailure if e.failureClass==StorageFailureClass.ConflictWithWriter => None
      }
    }._2
    val a=contender(); val b=contender(); gate.countDown(); val results=List(a,b).map(UploadHooks.outcome)
    assertEquals(results.flatten.count(_.isInstanceOf[Outcome.More]),1)
    val after=saved(l,h.id).get; assertEquals(after.appended,StageProgress.Empty); assertEquals(after.cursor.sequence,row.cursor.sequence+1)
    val p=new HeldRestoreWriter(l); assertEquals(drive(p,p.open(h.id),1)(_ => false).asInstanceOf[Outcome.Prepared].token,after.stage.get)
  })}
  test("an occupied head is neither cleared nor prepared over, even on a metadata-only change") { fixture({ (f,h,_,l) =>
    val p=new HeldRestoreWriter(l); val prior=at(h.id,l,Phase.Begin)
    val head=f.verifyWrite { (i,_) =>
      val id=h.id.toString; val life=i.incarnation(id); val owner=Set(Owner); val header=ManifestDescription(Vector.empty,Set.empty,true,false,None)
      val root=i.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install("neighbor",None,owner),"independent",header,0))
      val auth=ManifestAuthority("ordinary",None); val token=i.beginStage(StageSpec(id,life,"neighbor",None,auth,ponygirls.retrieval.lexical.LexicalRule.id,
        ManifestMode.WordsOnly,0,root,owner,Some(Owner),None,StageProgress.Empty.digest,None))(Some(auth))
      assert(i.sealStage(token,StageProgress.Empty,0)(Some(auth)).sealedVersion); i.installStage(token)(Some(auth)); i.manifestHead(id).get
    }
    assertEquals(p.open(h.id),Outcome.Occupied); assertEquals(p.advance(Cursor.Preparing(prior.cursor),2),Outcome.Stale)
    f.verifyWrite((i,_) => i.describeManifest(h.id.toString,head,ManifestDescription(Vector(SessionProjection.Keys.publishedTag.pair("fresh")),Set.empty,true,false,None)))
    val changed=f.readIndex((i,_) => i.manifestHead(h.id.toString)).get
    assertEquals(changed.pin,head.pin); assertNotEquals(changed.metadataRevision,head.metadataRevision); assertEquals(p.open(h.id),Outcome.Occupied)
    assertEquals(p.advance(Cursor.Preparing(prior.cursor),2),Outcome.Stale); assertEquals(saved(l,h.id),Some(prior))
  })}
  test("stable omission does not discard another writer's unassigned description on the reused empty life") { fixture({ (f,h,a,l) =>
    val p=new HeldRestoreWriter(l); val before=p.open(h.id).asInstanceOf[Outcome.More].cursor
    val opened=p.advance(before,2); val d=f.verifyWrite { (i,_) =>
      val life=i.incarnation(h.id.toString)
      i.beginDescription(DescriptionSpec(h.id.toString,life,DescriptionTarget.Install("other",None,Set(Owner)),"other-writer",
        ManifestDescription(Vector.empty,Set.empty,true,false,None),1))
    }
    damagePosting(a,h.chunks.last.id); assertEquals(drive(p,opened,1)(_ => false),Outcome.Omitted(h.id,h.g,HeldPiecesProof.Reason.Posting))
    assertEquals(f.verifyWrite((i,_) => i.appendDescription(d,0,Vector(SessionProjection.Keys.publishedTag.pair("other")))),1)
    assertEquals(saved(l,h.id),None)
  })}
  test("replacing an unassigned old description cannot retire another source's description") { backend.use(config,SpaceForm.Piece) { f =>
    val h=plant(f,1); val neighbor=plant(f,1); val l=lane(f.startTransitionProfile(next)._1); val p=new HeldRestoreWriter(l)
    p.advance(p.open(neighbor.id).asInstanceOf[Outcome.More].cursor,1)
    val old=at(h.id,l,Phase.Pairs).description.get
    val independent=f.verifyWrite { (i,_) =>
      val id=neighbor.id.toString; val life=i.incarnation(id); assert(life.live)
      i.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install("other",None,Set(Owner)),old.request,ManifestDescription(Vector.empty,Set.empty,true,false,None),1))
    }
    f.indexing(false); f.indexing(true); val fresh=at(h.id,l,Phase.Pairs)
    assertNotEquals(fresh.description,Some(old)); assertEquals(fresh.effective.target.replaces,None)
    val pair=Vector(SessionProjection.Keys.publishedProject.pair("other"))
    assertEquals(intercept[RetrievalError](f.verifyWrite((i,_) => i.appendDescription(old,0,pair))).code,"stale-claim")
    assertEquals(f.verifyWrite((i,_) => i.appendDescription(independent,0,pair)),1)
  }}
  test("disabled owner without stored target retains neither a fabricated target epoch nor an implicit grant") {
    backend.use(config,SpaceForm.Piece) { f => val h=plant(f,1); val off=next.copy(users=next.users.map(u => u.copy(enabled=u.id!=Owner)))
      val a=f.startTransitionProfile(off)._1; clearDisabledTarget(a); val l=lane(a); val p=new HeldRestoreWriter(l)
      val result=drive(p,p.open(h.id),2)(_ => false).asInstanceOf[Outcome.Prepared]
      assertEquals(result.row.seal.binding.fence.target,None); assert(!result.row.seal.binding.fence.enabled)
      l.unit(h.id,false)(s => dark(s.index,h.id))
    }
  }
  protected def clearDisabledTarget(a: SessionArchive): Unit
}

/** The cases that assert physical absence of collected rows. Only stores that reclaim mix this in. */
private[chronicle] trait PhysicallyReclaimedHeldRestoreCases extends munit.FunSuite { self: HeldRestorePreparationContract =>
  /** Complete any physical collection still needed for this exact stage after ordinary maintenance. */
  protected def completePhysicalCollection(a: SessionArchive,token: StageToken): Unit
  protected def firstPart(a: SessionArchive,token: StageToken): () => Boolean
  private def backend=heldBackend
  test("a physically collected restore leaf retains its exact replacement anchor, then the next cycle names only its successor") { fixture({ (f,h,a,l) =>
    val old=at(h.id,l,Phase.Verify); val t=old.stage.get.stage; val present=firstPart(a,t); assert(present())
    // The consent changes invalidate authority; the named retirement and the ordinary collector are
    // separate committed steps. Read the actual old payload address, not just its retired status.
    f.indexing(false); f.indexing(true); val fresh=at(h.id,l,Phase.Description)
    assertEquals(fresh.effective.target.replaces,Some(t)); maintenance(a)
    completePhysicalCollection(a,t); assert(!present())
    assertEquals(saved(l,h.id),Some(fresh)); assertEquals(l.unit(h.id,false)(_.journal.anchor(t.incarnation,t.version)),Some(t))
    val next=at(h.id,l,Phase.Append); val assigned=next.stage.get.stage; assertNotEquals(assigned,t)
    assertEquals(l.unit(h.id,false)(_.journal.anchor(t.incarnation,t.version)),Some(assigned))
    f.indexing(false); f.indexing(true); assertEquals(at(h.id,l,Phase.Description).effective.target.replaces,Some(assigned))
  })}
  test("abandonment and physical collection before fresh binding preserve the exact predecessor") { fixture({ (f,h,a,l) =>
    val old=at(h.id,l,Phase.Verify); val token=old.stage.get.stage; val present=firstPart(a,token); assert(present())
    f.indexing(false); f.indexing(true)
    f.verifyWrite((i,_) => i.abandonStage(token)); maintenance(a)
    completePhysicalCollection(a,token); assert(!present())
    assertEquals(saved(l,h.id),Some(old)); assertEquals(l.unit(h.id,false)(_.journal.anchor(token.incarnation,token.version)),Some(token))
    val fresh=at(h.id,l,Phase.Append); assertEquals(fresh.effective.target.replaces,Some(token)); assertNotEquals(fresh.stage,old.stage)
  })}
  /** Install a supported historical state, then lend a storage-only substitution and its undo. */
  protected def changeHeldLeaf(a: SessionArchive,id: UUID): () => (() => Unit)
  for(lost <- List(false,true)) test(s"restoring original evidence cannot repair the persisted append fold, lost end reply=$lost") {
    backend.use(config,backend.heldEvidenceForm) { f =>
      val h=plant(f,129); val change=changeHeldLeaf(f.archive,h.chunks.head.id)
      val a=f.startTransitionProfile(next)._1; val l=lane(a); val p=new HeldRestoreWriter(l)
      val old=at(h.id,l,Phase.Append); val token=old.stage.get.stage; val original=old.seal.request.held.contentDigest
      val undo=change()
      val continued=try p.advance(Cursor.Preparing(old.cursor),3) finally undo()
      val mid=saved(l,h.id).get; val port=f.readIndex((i,_) => i.stageStatus(token))
      assert(mid.appended.next>0 && mid.appended.next<h.chunks.size); assertEquals(port,StageStatus(mid.appended,None,None))
      val present=firstPart(a,token); assert(present()); val resumed=new HeldRestoreWriter(l); assertEquals(resumed.open(h.id),continued)
      val verifying=drive(resumed,continued,3) { _ => saved(l,h.id).exists(_.phase==Phase.Verify) }
      val full=saved(l,h.id).get; assertEquals(full.appended.next,h.chunks.size); assertNotEquals(full.appended.digest,original)
      val last=if(lost) new HeldRestoreWriter(loseAfterCommit(l)) else resumed
      val rejected=last.advance(verifying.asInstanceOf[Outcome.More].cursor,1)
      val ended=saved(l,h.id).get
      assertEquals(rejected,Outcome.Rejected(ended.cursor,HeldRestoreJournal.Refusal.ContentChanged)); assertEquals(ended.phase,Phase.ContentChanged)
      assertEquals(ended.appended,full.appended); assertEquals(ended.stage,old.stage)
      assertEquals(resumed.advance(Cursor.Preparing(ended.cursor),2),rejected)
      assertEquals(resumed.advance(Cursor.Preparing(full.cursor),2),Outcome.Stale)
      assertEquals(resumed.advance(Cursor.Start(old.seal),2),Outcome.Stale)
      assertEquals(intercept[RetrievalError](f.readIndex((i,_) => i.stageStatus(token))).code,"stale-claim")
      assertEquals(f.readIndex((i,_) => i.manifestHead(h.id.toString)),None)
      maintenance(a)
      completePhysicalCollection(a,token); assert(!present())
      assertEquals(saved(l,h.id),Some(ended)); assertEquals(l.unit(h.id,false)(_.journal.anchor(token.incarnation,token.version)),Some(token))
      val fresh=drive(resumed,resumed.open(h.id),16)(_ => false).asInstanceOf[Outcome.Prepared]
      assertNotEquals(fresh.row.seal.attempt,old.seal.attempt); assertNotEquals(fresh.token.stage,token)
      assertEquals(fresh.token.stage.incarnation,token.incarnation); assertEquals(fresh.row.effective.target.replaces,Some(token))
      assertEquals(fresh.row.appended.digest,original)
      sealedCheckpoint(f,fresh,fresh.row.appended,h.chunks.size)
    }
  }
}
