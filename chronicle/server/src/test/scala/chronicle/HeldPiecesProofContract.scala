package chronicle

import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*
import chronicle.api.Chunk
import HeldPiecesProof.*
import Outcome.*
import PiecesPreparationContract.{Owner,Fixture as PublicationFixture,request,claim,rows}

private[chronicle] object HeldPiecesProofContract {
  enum EvidenceDamage(val label: String) {
    case MissingDisabledTarget extends EvidenceDamage("missing-disabled-target")
    case MissingPosting extends EvidenceDamage("missing-posting")
    case WrongVectorProvenance extends EvidenceDamage("foreign-reference")
    case ForeignVectorOwner extends EvidenceDamage("foreign-owner")
    case MissingVector extends EvidenceDamage("missing-vector")
    case MissingProfile extends EvidenceDamage("missing-profile")
    case WrongDescriptor extends EvidenceDamage("wrong-descriptor")
  }
}

private[chronicle] abstract class HeldPiecesProofContract(backend: PiecesPreparationContract.Backend) extends munit.FunSuite {
  import HeldPiecesProofContract.EvidenceDamage
  import EvidenceDamage.*
  private enum ReplyLoss { case BeforeSubmit, AfterCommit }
  override val munitTimeout=2.minutes
  protected val config=PiecesCarryFixture.config
  protected val next=config.copy(embedding=config.embedding.copy(revision="same-width-successor"))
  protected def store(a: SessionArchive): HeldPiecesWork.Store
  protected def change(a: SessionArchive,session: UUID,generation: UUID,piece: UUID,damage: String): () => Unit
  /** Mutate physical evidence in the selected form; do not make the reader return an omission. */
  protected def damageEvidence(a: SessionArchive,form: SpaceForm,session: UUID,generation: UUID,piece: UUID,damage: EvidenceDamage): () => Unit =
    change(a,session,generation,piece,damage.label)
  /** Run the checkpoint write in the real scope, then fail before submission, never after a request
    * has been sent. Recovery and subsequent reads use the original store. */
  protected def abortProofBeforeSubmit[A](a: SessionArchive,real: HeldPiecesWork.Store,id: UUID)(action: HeldPiecesWork.View => A)
    (simulated: => StorageFailure): Nothing = real.unit[Nothing](id,true) { v => action(v); throw simulated }

  private final class AbortedProof(a: SessionArchive,real: HeldPiecesWork.Store,simulated: () => StorageFailure) extends HeldPiecesWork.Store {
    private var writes=0
    private var observations=0
    private var requests=0
    private var injected=Option.empty[StorageFailure]

    def unit[A](id: UUID,writing: Boolean)(action: HeldPiecesWork.View => A): A =
      if(writing) {
        val supplied=simulated()
        try abortProofBeforeSubmit(a,real,id) { v =>
          val answer=action(v); writes+=1; answer
        } {
          // Complete the checkpoint action in the open unit before asking for the pre-submit failure.
          requests+=1
          assertEquals(writes,1)
          supplied
        } catch { case e: StorageFailure =>
          assert(e eq supplied)
          injected=Some(e); throw e
        }
      } else {
        val answer=real.unit(id,false)(action)
        if(injected.nonEmpty) observations+=1
        answer
      }

    def assertRollback(work: => Any): Unit = {
      writes=0; observations=0; requests=0; injected=None
      val retry=intercept[StorageFailure](work)
      assertEquals(writes,1)
      assertEquals(requests,1)
      assertEquals(observations,1)
      assertEquals(retry.failureClass,StorageFailureClass.ConflictWithWriter)
      assert(injected.exists(retry.origin eq _))
    }
  }
  protected def ties(a: SessionArchive,generation: UUID): Vector[Option[Int]]
  protected val offered=List(0.6251234,-0.75,0.0)
  protected final case class Plant(id: UUID,generation: UUID,job: Claim,chunks: Vector[Chunk])
  protected def plant(f: PublicationFixture,count: Int,direction: List[Double]=offered): Plant = {
    val id=f.archive.ingest(Owner,request(count,None,0)).sessionId; val c=claim(f,config)
    val actual=rows(c,3,direction)
    val written=Vector.newBuilder[Chunk]
    val observed=new ProblemRows {
      def parent=actual.parent
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit)=actual.passages(from)(write)
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit =
        actual.pieces(from,stored) { (at,page) => written++=page.map(_.chunk); write(at,page) }
    }
    assert(f.withoutPreparation(f.archive.publishProblems(c,observed)))
    Plant(id,f.archive.session(Owner,id).view.generationId.get,c,written.result())
  }
  protected def finish(p: HeldPiecesProof,id: UUID,n: Int): Outcome = {
    var result=p.open(id); var left=500
    while(result.isInstanceOf[More] && left>0) { result=p.advance(result.asInstanceOf[More].cursor,n); left-=1 }
    assert(left>0,"fixture did not finish its finite proof"); result
  }
  protected def proof(p: HeldPiecesProof,id: UUID,n: Int): Seal = finish(p,id,n) match {
    case Proven(s) => s
    case other => fail(s"no seal: $other")
  }
  protected def stale(work: => Any): Unit = assertEquals(intercept[DomainError](work).code,"stale-publication")
  protected def scenario(count: Int,form: SpaceForm)(run: (PublicationFixture,Plant,SessionArchive,HeldPiecesProducer) => Unit): Unit = backend.use(config,form) { f =>
    val held=plant(f,count); val a=f.startTransitionProfile(next)._1; run(f,held,a,new HeldPiecesProducer(store(a)))
  }
  protected def create(f: PublicationFixture,id: UUID): Incarnation = f.verifyWrite((i,_) => i.createIncarnation(id.toString,i.incarnation(id.toString))(true))
  private def state(f: PublicationFixture,h: Plant)=f.readTransition((j,i,heads,drafts) =>
    (j.history(PiecesPreparationJournal.Key(h.id,h.generation)),PiecesSwitch.point(i,h.id.toString),PiecesSwitch.point(heads,h.id.toString),
     i.admissionAccounts(None,16),i.admissionMemberships(None,16),heads.admissionAccounts(None,16),heads.admissionMemberships(None,16),drafts))
  /** Stop after the first actual content commit, not just after opening. */
  protected def prefix(p: HeldPiecesProof,real: HeldPiecesWork.Store,id: UUID): HeldPiecesJournal.Cursor = {
    var result=p.open(id); var left=64
    while(result.isInstanceOf[More] && result.asInstanceOf[More].cursor.phase!=HeldPiecesJournal.Phase.Content && left>0) {
      result=p.advance(result.asInstanceOf[More].cursor,1); left-=1
    }
    assert(left>0); val after=p.advance(result.asInstanceOf[More].cursor,1).asInstanceOf[More].cursor
    assertEquals(real.unit(id,false)(_.checkpoint().map(_.content.next)),Some(1)); after
  }
  private def expected(chunk: Chunk,ordinal: Option[Int],values: List[Double]): RestorePiece = RestorePiece(
    InputChunk.withSegments(chunk.id.toString,chunk.text,ChunkProvenance("piece",None,None,None),Vector(chunk.text,chunk.summary,chunk.tags.mkString(" "))),HeldOrdinal.Legacy(ordinal),Some(values))

  for(form <- backend.forms) test(s"$form: original registry, published attributes, winner bits and explicit ties at two page widths") {
    backend.use(config,form) { f =>
      val winner=List(3.0,4.0,0.0)
      if(form==SpaceForm.Text) plant(f,4,winner)
      val h=plant(f,4); val ranks=ties(f.archive,h.generation)
      val a=f.startTransitionProfile(next)._1
      a.ingest(Owner,request(5,Some(h.job.snapshot.source),1))
      val p=new HeldPiecesProducer(store(a)); val before=state(f,h); val job=f.transitionJob(h.job.jobId)
      val values=if(form==SpaceForm.Piece) offered.map(_.toFloat.toDouble) else List(0.6f,0.8f,0f).map(x => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x)).toDouble)
      val want=h.chunks.zip(ranks).map((chunk,ordinal) => expected(chunk,ordinal,values)); val content=want.foldLeft(StageProgress.Empty)(HeldProgress.append)
      val attributes=SessionProjection.publishedAttributes(SessionProjection.Publication(h.generation,1,None,h.job.snapshot.metadata,h.chunks.flatMap(_.tags).distinct.toList)).sorted(using ProjectionAttribute.ordering)
      for(n <- List(1,3)) {
        if(n==3) { f.indexing(false); f.indexing(true) }
        val s=proof(p,h.id,n)
        assertEquals(s.binding.profile,IndexProfileCatalog.current(config).preferred)
        assertEquals(s.binding.source.revisionBinding,h.job.revisionBinding.id)
        assertEquals(s.request.held.vectors.profile,SearchUnits.profile(IndexProfileCatalog.current(config).preferred))
        assertEquals(s.request.held.vectors.form,if(form==SpaceForm.Piece) ManifestVectorForm.Float32 else ManifestVectorForm.Float16)
        assertEquals(s.request.held.owners,Set(Owner)); assertEquals(s.request.held.admissionOwner,Some(Owner))
        assertEquals(s.request.held.chunkCount,want.size); assertEquals(s.request.held.contentDigest,content.digest)
        assertEquals((0 until want.size by n).toVector.flatMap(at => p.withSeal(s)(_.pieces(at,n))),want)
        val pairs=Iterator.unfold(Option.empty[ProjectionAttribute])(after => {
          val page=p.withSeal(s)(_.attributes(after,n)); page.lastOption.map(last => (page,Some(last)))
        }).flatten.toVector
        assertEquals(pairs,attributes)
        def digest(value: String): String = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        val committed=attributes.foldLeft(digest("chronicle-held-pairs-v1")) { (before,pair) =>
          import io.circe.Json
          digest(Json.arr(Json.fromString(before),Json.fromString(pair.key.value),Json.fromString(pair.value.value)).noSpaces)
        }
        assertEquals(s.pairs,Pairs(attributes.size,committed))
      }
      assertEquals(state(f,h),before); assertEquals(f.transitionJob(h.job.jobId),job)
    }
  }
  test("an empty named publication still binds its header and pairs with indexing off or its owner disabled") {
    val form=backend.heldEvidenceForm
    scenario(0,form) { (f,h,_,p) =>
      f.indexing(false)
      val s=proof(p,h.id,1); assert(!s.binding.fence.consent.enabled)
      assertEquals(s.request.held.chunkCount,0); assertEquals(s.request.held.contentDigest,StageProgress.Empty.digest)
      assertEquals(s.request.held.owners,Set(Owner)); assertEquals(s.binding.profile.profile,h.job.profile)
      assert(p.withSeal(s)(_.attributes(None,100)).contains(SessionProjection.Keys.publishedProject.pair("project of revision 1")))
      val disabled=f.startTransitionProfile(next.copy(users=next.users.map(u => u.copy(enabled=u.id!=Owner))))._1
      val other=proof(new HeldPiecesProducer(store(disabled)),h.id,2)
      assert(!other.binding.fence.enabled); assertEquals(other.request.held.vectors,s.request.held.vectors)
      val restoreTarget=damageEvidence(disabled,form,h.id,h.generation,h.generation,MissingDisabledTarget)
      try {
        val without=proof(new HeldPiecesProducer(store(disabled)),h.id,2)
        assertEquals(without.binding.fence.target,None); assert(!without.binding.fence.enabled)
      } finally restoreTarget()
    }
  }
  test("only the exact request in a live callback can use a proof; creation, detach and recreate invalidate it") {
    scenario(2,SpaceForm.Piece) { (f,h,_,p) =>
      val absent=proof(p,h.id,2); assert(!absent.binding.fence.incarnation.live); create(f,h.id)
      stale(p.withSeal(absent)(_ => ()))
      val s=proof(p,h.id,2); val r=s.request; val t=r.target
      val saved=p.withSeal(s) { view =>
        assert(view.verify(HeldAccess.Import(r)))
        for(bad <- List(r.copy(checkpoint=UUID.randomUUID().toString),r.copy(target=t.copy(version="other")),
          r.copy(held=r.held.copy(namespace="substitute")),r.copy(held=r.held.copy(admissionOwner=None)),r.copy(target=t.copy(owners=Set("b"))),
          r.copy(target=t.copy(description=t.description.copy(namespace=SessionProjection.headsNamespace))),
          r.copy(target=t.copy(expected=Some(ManifestHead(ManifestPin("other","pin"),"metadata")))))) assert(!view.verify(HeldAccess.Import(bad)))
        assert(!view.verify(HeldAccess.Export(r.held)))
        val other=java.util.concurrent.Executors.newSingleThreadExecutor()
        try assert(other.submit(new java.util.concurrent.Callable[Boolean] { def call()=try { view.verify(HeldAccess.Import(r)); false } catch { case _: IllegalStateException => true } }).get(5,java.util.concurrent.TimeUnit.SECONDS))
        finally other.shutdownNow()
        view
      }
      intercept[IllegalStateException](saved.verify(HeldAccess.Import(r))); intercept[IllegalStateException](saved.pieces(0,1))
      f.verifyWrite((i,_) => i.purgeManifest(h.id.toString,i.incarnation(h.id.toString))); create(f,h.id)
      stale(p.withSeal(s)(_ => ())); assertNotEquals(proof(p,h.id,2).binding.fence.incarnation,s.binding.fence.incarnation)
      f.purgeFilled(h.id); assertEquals(p.open(h.id),Absent); stale(p.withSeal(s)(_ => ()))
    }
  }
  test("policy cycles and target epochs fence a prefix and a sealed request") {
    scenario(2,SpaceForm.Piece) { (f,h,a,p) =>
      val c=prefix(p,store(a),h.id)
      f.indexing(false); f.indexing(true); assertEquals(p.advance(c,1),Stale)
      val s=proof(p,h.id,1); val target=s.binding.fence.target.get; f.retarget(target.profile,target.epoch+1)
      stale(p.withSeal(s)(_ => ())); assertNotEquals(proof(p,h.id,1).attempt,s.attempt)
    }
  }
  test("a changed annotation alone is not an earlier embedding space") { backend.use(config,SpaceForm.Piece) { f =>
    val h=plant(f,1); val a=f.startTransitionProfile(config.copy(annotation=config.annotation.copy(model="same-space-annotation")))._1
    assertEquals(new HeldPiecesProducer(store(a)).open(h.id),SameSpace)
  }}
  test("an existing claimed profile omission neither authorizes nor prevents independent held proof") {
    val (catalog,old)=PiecesPreparationContract.alternate(config)
    backend.withAlternate(config,catalog) { f =>
      f.retarget(old.profile,1); val id=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val job=f.archive.claim(Set(old.profile),ClaimScope.Owner(Owner),300).get
      assert(f.archive.publishProblems(job,rows(job,1,offered))); val gen=f.archive.session(Owner,id).view.generationId.get
      val key=PiecesPreparationJournal.Key(id,gen); val history=f.joined((j,_) => j.history(key)); assertEquals(history.last.reason,Some(PiecesPreparationJournal.Reason.Profile))
      val s=proof(new HeldPiecesProducer(store(f.archive)),id,1); assertEquals(s.binding.profile,old); assertEquals(f.joined((j,_) => j.history(key)),history)
    }
  }
  /** Revision two leaves the source's birth binding unchanged when the published binding is replaced. */
  protected def withChild(run: (PublicationFixture,PiecesCarryFixture.Line,SessionArchive,HeldPiecesProducer) => Unit): Unit =
    backend.use(config,SpaceForm.Piece) { f =>
      val line=new PiecesCarryFixture.Line(f,config,offered,Vector(4,6),true)
      val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
      val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
      val a=f.startTransitionProfile(next)._1; run(f,line,a,new HeldPiecesProducer(store(a)))
    }
  protected def replaceRevisionBinding(a: SessionArchive,id: UUID,revision: Int,replacement: UUID): Unit
  test("only the published revision binding changes after a page and after a seal") { withChild { (f,line,a,p) =>
    val real=store(a); val id=line.session; create(f,id)
    val mark=prefix(p,real,id); val before=real.unit(id,false)(_.checkpoint())
    val replacement=UUID.randomUUID(); replaceRevisionBinding(a,id,2,replacement)
    assertEquals(p.advance(mark,1),Stale); assertEquals(real.unit(id,false)(_.checkpoint()),before)
    val s=proof(p,id,1); assertEquals(s.binding.source.revisionBinding,replacement)
    assert(p.withSeal(s)(_.verify(HeldAccess.Import(s.request))))
    replaceRevisionBinding(a,id,2,UUID.randomUUID()); stale(p.withSeal(s)(_ => ()))
  }}
  test("inherited slots retain their origin's IDs and their logical order") { backend.use(config,SpaceForm.Piece) { f =>
    val line=new PiecesCarryFixture.Line(f,config,offered,Vector(4,6),true)
    val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
    val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
    val a=f.startTransitionProfile(next)._1; val p=new HeldPiecesProducer(store(a)); val s=proof(p,line.session,2)
    val actual=Vector(0,2,4).flatMap(at => p.withSeal(s)(_.pieces(at,2)))
    assertEquals(actual.map(_.chunk.id),(0 until 6).map(i => ProblemPassages.pieceId(if(i<3) root.runId else child.runId,i.toLong).toString).toVector)
    assertEquals(actual.map(_.ordinal),(0 until 6).map(i => HeldOrdinal.Legacy(Some(i))).toVector)
  }}
  for((damage,why) <- List(MissingPosting -> Reason.Posting,WrongVectorProvenance -> Reason.Vector,ForeignVectorOwner -> Reason.Vector,MissingVector -> Reason.Vector,
    MissingProfile -> Reason.Profile,WrongDescriptor -> Reason.Profile)) test(s"${damage.label} omits only named content without a usable prefix") {
    val form=backend.heldEvidenceForm
    scenario(3,form) { (f,h,a,p) =>
      val undo=damageEvidence(a,form,h.id,h.generation,h.chunks.last.id,damage)
      try {
      assertEquals(finish(p,h.id,1),Omitted(h.id,h.generation,why)); assertEquals(finish(p,h.id,2),Omitted(h.id,h.generation,why))
      val before=state(f,h); assert(before._1.isEmpty && before._2.head.isEmpty && before._3.head.nonEmpty)
      } finally undo()
    }
  }
  test("an extra tail cannot seal") { scenario(1,SpaceForm.Piece) { (f,h,_,p) =>
    f.addFillTail(PiecesPreparationJournal.Key(h.id,h.generation)); assertEquals(finish(p,h.id,1),Omitted(h.id,h.generation,Reason.Coverage))
  }}
  test("consent cycles invalidate a live target seal without authorizing substitution of a stage") { scenario(2,SpaceForm.Piece) { (f,h,_,p) =>
    create(f,h.id); val s=proof(p,h.id,1); val old=s.request
    assert(p.withSeal(s)(_.verify(HeldAccess.Import(old))))
    f.indexing(false); f.indexing(true); stale(p.withSeal(s)(_ => ()))
    val fresh=proof(p,h.id,1); assertNotEquals(fresh.attempt,s.attempt)
    assertEquals(fresh.request.held.contentDigest,old.held.contentDigest); assertEquals(fresh.request.target.version,old.target.version)
    val t=fresh.request.target
    val substituted=fresh.request.copy(target=t.copy(replaces=Some(StageToken(t.description.namespace,t.source,t.incarnation,t.version,UUID.randomUUID().toString))))
    p.withSeal(fresh) { read => assert(read.verify(HeldAccess.Import(fresh.request))); assert(!read.verify(HeldAccess.Import(substituted))) }
    stale(p.withSeal(fresh.copy(request=substituted))(_ => ()))
  }}
  test("a payload scan must release its borrow between pages") { scenario(3,SpaceForm.Piece) { (_,h,_,p) =>
    val s=proof(p,h.id,1)
    p.withSeal(s) { read =>
      assertEquals(read.pieces(0,1).map(_.chunk.id),Vector(h.chunks.head.id.toString))
      assertEquals(intercept[DomainError](read.pieces(1,1)).code,"invalid")
    }
    assertEquals(p.withSeal(s)(_.pieces(1,1)).map(_.chunk.id),Vector(h.chunks(1).id.toString))
  }}
  test("an unavailable fresh observation cannot hide the original unknown acknowledgement") { scenario(2,SpaceForm.Piece) { (_,h,a,p) =>
    val real=store(a); val unknown=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("connection remains unavailable"))
    val broken=new HeldPiecesProducer(new HeldPiecesWork.Store {
      def unit[A](id: UUID,writing: Boolean)(action: HeldPiecesWork.View => A): A = {
        if(writing) real.unit(id,true)(action)
        throw unknown
      }
    })
    assert(intercept[StorageFailure](broken.open(h.id)) eq unknown)
    assertEquals(proof(p,h.id,1).binding.source.generation,h.generation)
  }}
  test("the import probe checks authority at invocation, not only at scope entry") { scenario(1,SpaceForm.Piece) { (f,h,_,p) =>
    create(f,h.id); val s=proof(p,h.id,1); val target=s.binding.fence.target.get
    p.withSeal(s) { read =>
      assert(read.verify(HeldAccess.Import(s.request)))
      // PG uses another connection. Memory arranges a changed authority on the owner thread under the lock.
      f.retarget(target.profile,target.epoch+1)
      assert(!read.verify(HeldAccess.Import(s.request))); stale(read.pieces(0,1))
    }
  }}
  test("a stable gap leaves the head alone and does not obstruct the next fitting publication") {
    scenario(2,SpaceForm.Piece) { (f,h,a,p) =>
      val undo=damageEvidence(a,SpaceForm.Piece,h.id,h.generation,h.chunks.last.id,MissingPosting)
      val before=state(f,h)
      try assertEquals(finish(p,h.id,1),Omitted(h.id,h.generation,Reason.Posting)) finally undo()
      assertEquals(state(f,h),before)
      val c=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
      assert(a.publishProblems(c,rows(c,2,offered))); val gen=f.archive.session(Owner,h.id).view.generationId.get
      assertNotEquals(gen,h.generation); assertEquals(p.open(h.id),SameSpace)
      val pin=f.readIndex((i,_) => i.manifestHead(h.id.toString).get.pin)
      assert(f.joined((j,_) => j.history(PiecesPreparationJournal.Key(h.id,gen))).exists(_.receipt.contains(PiecesPreparationJournal.Receipt.Installed(pin))))
    }
  }
  test("changing only installed metadata fences both an outstanding cursor and an exact old seal") {
    backend.use(config,SpaceForm.Piece) { f =>
      val h=plant(f,2); assertEquals(f.fill(h.id,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Installed)
      val real=store(f.startTransitionProfile(next)._1); val p=new HeldPiecesProducer(real); val c=prefix(p,real,h.id)
      def describe(marker: String): Unit = f.verifyWrite { (i,_) =>
        val record=i.manifestRecords(None,8).find(_.source==h.id.toString).get
        i.describeManifest(h.id.toString,record.head,record.description.copy(attributes=Vector(SessionProjection.Keys.publishedTag.pair(marker))))
      }
      describe("preflight"); assertEquals(p.advance(c,1),Stale)
      val s=proof(p,h.id,1); describe("after seal"); val current=state(f,h)._2.head
      assertEquals(current.map(_.pin),s.binding.fence.expected.map(_.pin)); assertNotEquals(current,s.binding.fence.expected)
      stale(p.withSeal(s)(_ => ()))
    }
  }
  for(movement <- List("publication","tombstone","incarnation","target epoch")) test(s"$movement invalidates a committed content prefix") {
    scenario(3,SpaceForm.Piece) { (f,h,a,p) =>
      if(movement=="incarnation") create(f,h.id)
      val real=store(a); val mark=prefix(p,real,h.id); val before=real.unit(h.id,false)(_.checkpoint())
      movement match {
        case "publication" => val c=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get; assert(a.publishProblems(c,rows(c,2,offered)))
        case "tombstone" => f.purgeFilled(h.id)
        case "incarnation" => f.verifyWrite((i,_) => i.purgeManifest(h.id.toString,i.incarnation(h.id.toString))); create(f,h.id)
        case _ => f.retarget(next.profile,12345L)
      }
      assertEquals(p.advance(mark,1),Stale); assertEquals(real.unit(h.id,false)(_.checkpoint()),before)
      movement match {
        case "publication" => assertEquals(p.open(h.id),SameSpace); assertEquals(real.unit(h.id,false)(_.checkpoint()),None)
        case "tombstone" => assertEquals(p.open(h.id),Absent); assertEquals(real.unit(h.id,false)(_.checkpoint()),None)
        case _ => assertNotEquals(proof(p,h.id,1).attempt,mark.attempt)
      }
    }
  }
  test("a fitting successor supersedes the exact published witness; a newer head alone did not") {
    scenario(2,SpaceForm.Piece) { (f,h,a,p) =>
      val s=proof(p,h.id,1); val key=PiecesPreparationJournal.Key(h.id,h.generation)
      val before=f.joined((j,_) => j.history(key)); val c=a.claim(Set(next.profile),ClaimScope.Owner(Owner),300).get
      assert(a.publishProblems(c,rows(c,2,offered))); assertEquals(p.open(h.id),SameSpace); stale(p.withSeal(s)(_ => ()))
      assertEquals(f.joined((j,_) => j.history(key)),before)
    }
  }
  test("a rolled-back replacement leaves the prior checkpoint; a mixed lost-reply observation stays unknown") {
    scenario(3,SpaceForm.Piece) { (f,h,a,p) =>
      val real=store(a); val original=p.open(h.id).asInstanceOf[More].cursor
      f.indexing(false); f.indexing(true)
      val aborted=new AbortedProof(a,real,() => StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("aborted replacement")))
      val stopped=new HeldPiecesProducer(aborted)
      aborted.assertRollback(stopped.open(h.id))
      assertEquals(real.unit(h.id,false)(_.checkpoint().map(_.cursor)),Some(original))
      val replaced=p.open(h.id).asInstanceOf[More].cursor; assertEquals(p.advance(original,1),Stale)
      val supplied=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("peer advanced before observation"))
      val lost=new HeldPiecesProducer(new HeldPiecesWork.Store {
        def unit[A](id: UUID,writing: Boolean)(action: HeldPiecesWork.View => A): A = {
          val result=real.unit(id,writing)(action)
          if(writing) {
            val later=p.open(id).asInstanceOf[More].cursor; assert(p.advance(later,1)!=Stale)
            throw supplied
          }; result
        }
      })
      assert(intercept[StorageFailure](lost.advance(replaced,1)) eq supplied)
      assertEquals(proof(p,h.id,2).binding.source.generation,h.generation)
    }
  }
  test("overlapping provers advance a cursor at most once") { scenario(3,SpaceForm.Piece) { (_,h,a,p) =>
    import java.util.concurrent.{Callable,CountDownLatch,Executors,TimeUnit}
    val real=store(a); val cursor=p.open(h.id).asInstanceOf[More].cursor
    val written=new CountDownLatch(1); val second=new CountDownLatch(1); val pool=Executors.newFixedThreadPool(2)
    val first=new HeldPiecesProducer(new HeldPiecesWork.Store {
      def unit[A](id: UUID,writing: Boolean)(action: HeldPiecesWork.View => A): A = real.unit(id,writing) { v =>
        val result=action(v); written.countDown(); assert(second.await(5,TimeUnit.SECONDS)); result
      }
    })
    try {
      val one=pool.submit(new Callable[Outcome] { def call()=first.advance(cursor,1) })
      assert(written.await(5,TimeUnit.SECONDS))
      val two=pool.submit(new Callable[Boolean] { def call()={
        second.countDown()
        try p.advance(cursor,1)==Stale catch { case s: StorageFailure if s.failureClass==StorageFailureClass.ConflictWithWriter => true }
      }})
      val advanced=one.get(10,TimeUnit.SECONDS); assert(two.get(10,TimeUnit.SECONDS)); assertEquals(p.open(h.id),advanced)
      assertEquals(proof(p,h.id,1).binding.count,h.chunks.size)
    } finally { pool.shutdownNow(); pool.awaitTermination(5,TimeUnit.SECONDS) }
  }}
  test("shared held-row conversion encodes absent and non-slot ties without inventing those rows in memory") {
    scenario(1,SpaceForm.Piece) { (_,h,_,p) =>
      val s=proof(p,h.id,1); val chunk=h.chunks.head; val components=offered.map(_.toFloat.toDouble)
      val bits=PublicationPieces.VectorBits.Piece(offered.iterator.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)).toVector)
      val dense=StageProgress.append(StageProgress.Empty,expected(chunk,Some(0),components).chunk,Some(components))
      for(ordinal <- List(None,Some(0),Some(17))) {
        val actual=HeldPiecesWork.piece(s.binding,chunk,chunk.id,ordinal,bits)
        assertEquals(actual,expected(chunk,ordinal,components)); assertNotEquals(HeldProgress.append(StageProgress.Empty,actual),dense)
      }
    }
  }
  test("unavailability before a page does not certify bad evidence") { scenario(1,SpaceForm.Piece) { (_,h,a,p) =>
    val real=store(a); val c=p.open(h.id).asInstanceOf[More].cursor
    val supplied=StorageFailure(StorageFailureClass.Unavailable,None,new RuntimeException("database unavailable"))
    val broken=new HeldPiecesProducer(new HeldPiecesWork.Store {
      def unit[A](id: UUID,writing: Boolean)(work: HeldPiecesWork.View => A): A =
        if(writing) throw supplied else real.unit(id,false)(work)
    })
    assert(intercept[StorageFailure](broken.advance(c,1)) eq supplied)
    assertEquals(p.open(h.id),More(c)); assertEquals(proof(p,h.id,1).binding.count,1)
  }}
  for(count <- List(0,3)) test(s"$count pieces: one checkpoint decides lost replies at every boundary without side effects") {
    scenario(count,SpaceForm.Piece) { (f,h,a,_) =>
      val real=store(a); var loss=ReplyLoss.BeforeSubmit
      def lost(): StorageFailure=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("simulated lost acknowledgement"))
      val aborted=new AbortedProof(a,real,() => lost())
      val fault=new HeldPiecesWork.Store {
        def unit[A](id: UUID,writing: Boolean)(action: HeldPiecesWork.View => A): A = loss match {
          case ReplyLoss.BeforeSubmit => aborted.unit(id,writing)(action)
          case ReplyLoss.AfterCommit =>
            val answer=real.unit(id,writing)(action)
            if(writing) throw lost()
            answer
        }
      }
      val p=new HeldPiecesProducer(fault); val snap=state(f,h); val job=f.transitionJob(h.job.jobId)
      def rollback(work: => Any): Unit = { loss=ReplyLoss.BeforeSubmit; aborted.assertRollback(work); assertEquals(state(f,h),snap) }
      rollback(p.open(h.id)); loss=ReplyLoss.AfterCommit; var result=p.open(h.id); var steps=0
      while(result.isInstanceOf[More] && steps<100) {
        val c=result.asInstanceOf[More].cursor; val peer=new HeldPiecesProducer(real)
        assertEquals(peer.open(h.id),result); rollback(p.advance(c,1)); assertEquals(peer.open(h.id),result)
        loss=ReplyLoss.AfterCommit; result=p.advance(c,1); assertEquals(peer.advance(c,1),Stale); assertEquals(peer.open(h.id),result)
        assertEquals(state(f,h),snap); assertEquals(f.transitionJob(h.job.jobId),job); steps+=1
      }
      assert(result.isInstanceOf[Proven]); assertEquals(state(f,h),snap)
    }
  }
}
