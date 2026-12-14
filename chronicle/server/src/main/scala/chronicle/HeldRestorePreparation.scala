package chronicle

import java.util.UUID
import ponygirls.retrieval.RestoreToken

/** Internal, one session at a time. Opening resolves current Chronicle authority; advancing never
  * silently changes subjects. Each call ends its joint unit before returning. No outcome is a receipt. */
private[chronicle] trait HeldRestorePreparation {
  import HeldRestorePreparation.*
  def open(session: UUID): Outcome
  def advance(cursor: Cursor,rows: Int): Outcome
}

private[chronicle] object HeldRestorePreparation {
  val ForwardBasis="/forward-posting-admission"
  enum Cursor {
    case Target(binding: HeldPiecesProof.Binding)
    case Proof(at: HeldPiecesJournal.Cursor)
    case Start(seal: HeldPiecesProof.Seal)
    case Preparing(at: HeldRestoreJournal.Cursor)
  }
  enum Outcome {
    case Absent, SameSpace, Occupied, Stale
    case Reconcile(key: PiecesPreparationJournal.Key)
    case Omitted(session: UUID,generation: UUID,reason: HeldPiecesProof.Reason)
    /** Terminal for this attempt; the durable phase names the refusal. Only open can start a new proof. */
    case Rejected(at: HeldRestoreJournal.Cursor,reason: HeldRestoreJournal.Refusal)
    case More(cursor: Cursor)
    /** Exact journal binding and port-verified but uninstalled token. A subsequent switch must still
      * authenticate this whole record and live authority together on its OWN joined transaction. */
    case Prepared(row: HeldRestoreJournal.Row,token: RestoreToken)
  }
}

/** Store scopes share the publication locks, the held checkpoint and the retrieval transaction. */
private[chronicle] object HeldRestoreWork {
  import ponygirls.retrieval.*
  trait TagSeek {
    def locate(b: HeldPiecesProof.Binding,tag: String): String
    def read(b: HeldPiecesProof.Binding,locator: String): Option[String]
  }
  trait Scope {
    def hasSourceLock: Boolean
    def tags: TagSeek
    def index: RetrievalUnit
    def source: HeldPiecesWork.View
    def ordinary: PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt]
    def journal: HeldRestoreJournal.Journal
    def forgetEndedProof(r: HeldRestoreJournal.Row): Unit
  }
  /** Called after retiring the exact token and writing its terminal row, in the same joined unit.
    * Never invalidate another prover's checkpoint, even if its generation and digest happen to agree. */
  def forgetEnded(r: HeldRestoreJournal.Row,source: HeldPiecesWork.View,journal: HeldRestoreJournal.Journal)(erase: => Unit): Unit = {
    Check(r.phase==HeldRestoreJournal.Phase.ContentChanged && journal.current.contains(r) &&
      source.checkpoint().exists(p => p.done && p.cursor.attempt==r.seal.attempt && p.cursor.session==r.cursor.session),
      "conflict","ended restore does not own this source proof")
    erase
  }
  trait Lane { def unit[A](session: UUID,proofWrite: Boolean)(work: Scope => A): A }
}

private[chronicle] final class HeldRestoreWriter(lane: HeldRestoreWork.Lane) extends HeldRestorePreparation {
  import HeldRestorePreparation.*
  import Outcome.*
  import HeldRestoreJournal.{Row,Phase}
  import HeldPiecesProof.{Binding,Seal}
  import HeldPiecesWork.Subject
  import HeldRestoreWork.Scope
  import ponygirls.retrieval.*
  import scala.util.control.NonFatal

  private def check(ok: Boolean): Unit = Check(ok,"conflict","held restore checkpoint does not match the index")
  private def ready(s: Scope,id: UUID): Either[Outcome,Binding] = if(!s.hasSourceLock) Left(Absent) else s.source.subject() match {
    case Subject.Absent => Left(Absent)
    case Subject.SameSpace => Left(SameSpace)
    case found =>
      val g=found match {
        case Subject.Bad(g,_) => g
        case Subject.Ready(b,_,_) => b.source.generation
        case _ => throw new IllegalStateException
      }
      val key=PiecesPreparationJournal.Key(id,g)
      if(s.ordinary(key).exists(_.receipt.exists(_.isInstanceOf[PiecesPreparationJournal.Receipt.NotIndexed]))) Left(Reconcile(key))
      else found match {
        case Subject.Bad(_,reason) => Left(Omitted(id,g,reason))
        case Subject.Ready(b,_,_) => if(b.fence.expected.nonEmpty) Left(Occupied) else Right(b)
        case _ => throw new IllegalStateException
      }
  }
  /** Check even an existing checkpoint against a live, empty target, in the very unit in which ADH
    * opens/advances. Its own recovery will start another such unit, never borrow a committing view. */
  private final class Refusal(val result: Outcome) extends RuntimeException(null,null,true,false)
  private def producer(binding: Option[Binding]): HeldPiecesProducer = new HeldPiecesProducer(new HeldPiecesWork.Store {
    def unit[A](id: UUID,writing: Boolean)(work: HeldPiecesWork.View => A): A = lane.unit(id,writing) { s =>
      val b=ready(s,id).fold(r => throw new Refusal(r),identity)
      if(!b.fence.incarnation.live || binding.exists(_!=b)) throw new Refusal(Stale)
      val result=work(s.source)
      if(ready(s,id)!=Right(b)) PublicationPieces.stale()
      result
    }
  })
  private def proof(result: => HeldPiecesProof.Outcome): Outcome = try result match {
    case HeldPiecesProof.Outcome.More(at) => More(Cursor.Proof(at))
    case HeldPiecesProof.Outcome.Proven(seal) => More(Cursor.Start(seal))
    case HeldPiecesProof.Outcome.Omitted(id,g,why) => Omitted(id,g,why)
    case HeldPiecesProof.Outcome.Stale => Stale
    case HeldPiecesProof.Outcome.Absent => Absent
    case HeldPiecesProof.Outcome.SameSpace => SameSpace
  } catch { case r: Refusal if r.getSuppressed.isEmpty => r.result }
  private def identityOf(r: Row): Unit = {
    val t=r.effective.target; val d=t.description
    check(r.cursor.session==r.seal.binding.source.session && r.cursor.attempt==r.seal.attempt &&
      t.source==r.cursor.session.toString && t.incarnation==r.seal.binding.fence.incarnation &&
      d.namespace==SessionProjection.piecesNamespace && d.source==t.source && d.incarnation==t.incarnation &&
      r.description.forall(_==d) && r.stage.forall(_ => r.description.contains(d)))
    for(token <- r.stage.map(_.stage).toList++t.replaces)
      check(token.namespace==d.namespace && token.source==t.source && token.incarnation==t.incarnation && token.version==t.version)
  }
  private def exactStatus(s: Scope,r: Row): Unit = r.stage.foreach { t =>
    check(s.index.stageStatus(t.stage)==StageStatus(r.appended,r.verification,None))
  }
  private def result(r: Row): Outcome = if(r.phase==Phase.Sealed) Prepared(r,r.stage.get) else More(Cursor.Preparing(r.cursor))
  private def current(s: Scope,r: Row): Unit = {
    identityOf(r); check(r.receipt.isEmpty && s.journal.current.contains(r)); exactStatus(s,r)
    val t=r.effective.target
    check(s.journal.anchor(t.incarnation,t.version)==r.stage.map(_.stage).orElse(t.replaces))
  }
  def open(session: UUID): Outcome = {
    val found=lane.unit(session,false)(s => ready(s,session))
    found match {
      case Left(out) => out
      case Right(b) if !b.fence.incarnation.live => More(Cursor.Target(b))
      case Right(b) => proof(producer(Some(b)).open(session)) match {
        case More(Cursor.Start(seal)) => guarded(session) { (s,_) => borrow(s,seal) { _ =>
          s.journal.current.filter(_.seal==seal).map(r => {current(s,r); result(r)}).getOrElse(More(Cursor.Start(seal)))
        }}
        case other => other
      }
    }
  }
  private def borrow[A](s: Scope,seal: Seal)(work: HeldPiecesProof.Reading => A): A = {
    if(ready(s,seal.binding.source.session)!=Right(seal.binding) || !seal.binding.fence.incarnation.live) PublicationPieces.stale()
    producer(None).borrow(s.source,seal)(work)
  }
  private final case class Witness(subject: Subject,proof: Option[HeldPiecesWork.Row],journal: Option[Row],ordinary: Vector[PiecesPreparationJournal.Attempt],status: Option[StageStatus])
  private def observe(s: Scope,id: UUID): Witness = {
    val sub=if(s.hasSourceLock) s.source.subject() else Subject.Absent; val row=s.journal.current
    val ordinary=sub match {
      case Subject.Ready(b,_,_) => s.ordinary(PiecesPreparationJournal.Key(id,b.source.generation))
      case Subject.Bad(g,_) => s.ordinary(PiecesPreparationJournal.Key(id,g))
      case _ => Vector.empty
    }
    val proof=s.source.checkpoint()
    val status=row.flatMap(r => r.stage.flatMap { t =>
      val current= !r.ended && proof.exists(_.cursor.attempt==r.seal.attempt) && (sub match {
        case Subject.Ready(b,_,_) => r.seal.binding==b
        case _ => false
      })
      if(current) Some(s.index.stageStatus(t.stage)) else {
        // A fresh proof can supersede an abandoned AND physically collected predecessor. For this
        // retirement the CAS witness is the complete journal anchor, not liveness of the old leaf.
        // A missing/mismatched anchor is a conflict; no storage or port refusal is caught here.
        identityOf(r)
        check(s.journal.anchor(t.stage.incarnation,t.stage.version).contains(t.stage)); None
      }
    })
    Witness(sub,proof,row,ordinary,status)
  }
  private def guarded(id: UUID)(work: (Scope,() => Unit) => Outcome): Outcome = {
    var before=Option.empty[Witness]; var after=Option.empty[(Witness,Outcome)]
    try lane.unit(id,false) { s =>
      val out=work(s,() => before=Some(observe(s,id)))
      if(before.nonEmpty) after=Some(observe(s,id) -> out)
      out
    } catch {
      case e: DomainError if e.code=="stale-publication" && e.getSuppressed.isEmpty => Stale
      case NonFatal(e) if before.nonEmpty && e.getSuppressed.isEmpty && StorageFailure.classOf(e).exists(k => k==StorageFailureClass.OutcomeUnknown || k==StorageFailureClass.Unavailable) =>
        var compared=false
        var nextPage=Option.empty[Row]
        try {
          val recovered=lane.unit(id,false) { s =>
            val seen=observe(s,id)
            // Do not infer the contents of an unassigned description from its journal. Let the port
            // compare the identical request/page. This one reconciliation has no recursive retry.
            if(after.exists(_._1==seen)) {
              compared=true
              val out=after.get._2
              (before.get.journal,seen.journal) match {
                case (Some(prior),Some(recorded)) if prior.cursor.attempt==recorded.cursor.attempt && prior.cursor!=recorded.cursor =>
                  if(recorded.phase==Phase.ContentChanged) {
                    // The same atomic end invalidated the proof. Requiring its borrow now would turn
                    // the exact committed after-state into a stale refusal on a lost acknowledgement.
                    check(seen.proof.isEmpty && prior.phase==Phase.Verify && prior.stage==recorded.stage)
                    out
                  } else borrow(s,recorded.seal) { read =>
                    current(s,recorded)
                    val replay=transition(s,prior,recorded,read)
                    check(replay==recorded)
                    if(prior.phase==Phase.Description && recorded.pairs.count<recorded.seal.pairs.count) nextPage=Some(recorded)
                    out
                  }
                case _ => out // exact target creation or the journal's allocation of a fresh attempt
              }
            } else if(before.contains(seen)) {
              compared=true
              work(s,() => ())
            } else throw e
          }
          nextPage.fold(recovered) { recorded =>
            // Replaying the combined begin already spent its one sealed page. Check any peer offer at
            // the next unwritten offset in a fresh joint unit, only from the same committed checkpoint.
            compared=false
            lane.unit(id,false) { s =>
              if(!after.exists(_._1==observe(s,id))) throw e
              compared=true
              borrow(s,recorded.seal)(read => step(s,recorded,read,() => ()))
            }
          }
        } catch { case NonFatal(o) if !compared || StorageFailure.classOf(o).nonEmpty =>
          if(o ne e) e.addSuppressed(o); throw e
        }

    }
  }
  def advance(cursor: Cursor,rows: Int): Outcome = {
    Check(rows>0,"invalid","a restore page must have a positive width")
    cursor match {
      case Cursor.Proof(at) => proof(producer(None).advance(at,rows))
      case Cursor.Target(b) if b.fence.incarnation.live => proof(producer(Some(b)).open(b.source.session))
      case Cursor.Target(b) => guarded(b.source.session) { (s,mark) =>
        val id=b.source.session
        if(ready(s,id)!=Right(b)) Stale else {
          mark(); val opened=s.index.createIncarnation(id.toString,b.fence.incarnation)(ready(s,id)==Right(b))
          val live=b.copy(fence=b.fence.copy(incarnation=b.fence.incarnation.copy(live=true)))
          if(opened!=live.fence.incarnation || ready(s,id)!=Right(live)) PublicationPieces.stale()
          More(Cursor.Target(live))
        }
      }
      case Cursor.Start(seal) => guarded(seal.binding.source.session) { (s,mark) => borrow(s,seal) { read =>
        val t=seal.request.target; val prior=s.journal.current
        prior.filter(_.seal==seal) match {
          case Some(r) => current(s,r); result(r)
          case None =>
            check(read.verify(HeldAccess.Import(seal.request)) && t.replaces.isEmpty)
            mark()
            prior.foreach { old =>
              identityOf(old)
              old.stage.foreach(token => check(s.journal.anchor(token.stage.incarnation,token.stage.version).contains(token.stage)))
              if(!old.ended) old.stage match {
              case Some(token) => s.index.abandonStage(token.stage)
              case None => old.description.foreach(s.index.abandonDescription)
            }}
            val replaces=s.journal.anchor(t.incarnation,t.version)
            val effective=seal.request.copy(target=t.copy(replaces=replaces))
            val r=Row(HeldRestoreJournal.Cursor(seal.binding.source.session,seal.attempt,0),seal,effective,Phase.Description,None,HeldPiecesWork.EmptyPairs,None,None,StageProgress.Empty,None,None)
            s.journal.save(r); if(!read.verify(HeldAccess.Import(seal.request))) PublicationPieces.stale(); result(r)
        }
      }}
      case Cursor.Preparing(at) => guarded(at.session) { (s,mark) => s.journal.current match {
        case Some(r) if r.phase==Phase.Retired => Stale
        case Some(r) if r.cursor==at && r.phase==Phase.ContentChanged => Rejected(at,HeldRestoreJournal.Refusal.ContentChanged)
        case Some(r) if r.cursor==at => borrow(s,r.seal)(read => step(s,r,read,mark))
        case _ => Stale
      }}
    }
  }
  // Only ADH's resumable *proof* accepts a caller's width. Exact restore replays, including a
  // worker reopened with a different proof width, must offer the same page at a committed seek.
  private val restoreRows=128
  private def step(s: Scope,r: Row,read: HeldPiecesProof.Reading,mark: () => Unit): Outcome = {
    current(s,r)
    if(r.phase==Phase.Sealed) return result(r)
    mark()
    if(r.phase==Phase.Verify && r.appended.next==r.seal.binding.count && r.appended.digest!=r.seal.request.held.contentDigest) {
      // This is the fold actually accepted by the port (checked by current), never a rehash of
      // earlier source leaves. A later source repair cannot make this particular attempt seal.
      if(!read.verify(HeldAccess.Import(r.seal.request))) PublicationPieces.stale()
      val ended=r.copy(cursor=r.cursor.copy(sequence=Math.incrementExact(r.cursor.sequence)),phase=Phase.ContentChanged)
      s.index.abandonStage(r.stage.get.stage)
      s.journal.save(ended); s.forgetEndedProof(ended)
      if(ready(s,r.cursor.session)!=Right(r.seal.binding)) PublicationPieces.stale()
      return Rejected(ended.cursor,HeldRestoreJournal.Refusal.ContentChanged)
    }
    val next=transition(s,r,r,read)
    s.journal.save(next); current(s,next)
    if(!read.verify(HeldAccess.Import(r.seal.request))) PublicationPieces.stale()
    result(next)
  }
  /** Handoff on the switching writer's already-joined scope. The seal remains data outside this
    * callback; neither callback argument is an install receipt. No new transaction is opened here. */
  def withPrepared[A](s: Scope,h: Outcome.Prepared)(work: (HeldProof,() => Option[ManifestAuthority]) => A): A = {
    val r=h.row
    borrow(s,r.seal) { read =>
      current(s,r)
      check(r.receipt.isEmpty && r.phase==Phase.Sealed && r.stage.contains(h.token) && r.verification.exists(_.sealedVersion) &&
        r.appended==StageProgress(r.seal.binding.count,r.seal.request.held.contentDigest))
      val probe=mapping(s,r,read); work(probe,() => Option.when(probe.verify(HeldAccess.Import(r.effective)))(r.effective.target.authority))
    }
  }
  private def mapping(s: Scope,at: Row,read: HeldPiecesProof.Reading): HeldProof = {
    val spec=at.effective; val t=spec.target; val fresh=at.seal.request
    check(fresh.target.replaces.isEmpty && spec==fresh.copy(target=fresh.target.copy(replaces=t.replaces)))
    new HeldProof {
      def verify(access: HeldAccess): Boolean = {
        // Check the ADH borrow's lifetime/thread even for a rejected substitution. Before touching
        // any other journal, validate the corresponding exact FRESH request, never modified input.
        read.verify(HeldAccess.Import(fresh)) && access==HeldAccess.Import(spec) && s.journal.current.contains(at) &&
          s.journal.anchor(t.incarnation,t.version)==at.stage.map(_.stage).orElse(t.replaces)
      }
    }
  }
  /** Compare at the journal that is actually current (the prior row or the exact committed successor).
    * In the latter case the operation is an exact replay and must return the same whole row. */
  private def transition(s: Scope,r: Row,at: Row,read: HeldPiecesProof.Reading): Row = {
    val spec=r.effective; val t=spec.target; val fresh=r.seal.request
    check(at.effective==spec && at.seal==r.seal)
    val verified=mapping(s,at,read)
    def live = read.verify(HeldAccess.Import(fresh)) && s.journal.current.contains(at)
    def authority = Option.when(live)(t.authority)
    // The port maps a nonfatal proof throw to stale-claim. Keep a storage failure distinct from a
    // definitely stale fence; the enclosing joined writer must see it, not report a named omission.
    var failed=Option.empty[Throwable]
    val verifier=new HeldProof {
      def verify(access: HeldAccess): Boolean = try verified.verify(access) catch { case NonFatal(e) => failed=Some(e); throw e }
    }
    def imported[A](call: => A): A = try call catch { case NonFatal(e) if failed.nonEmpty => throw failed.get }
    if(!live) PublicationPieces.stale()
    val progress=r.phase match {
      case Phase.Description | Phase.Pairs =>
        // Begin returns the same token on creation and replay. Compare (or write) the first
        // deterministic page before saving either the token or its prefix.
        val described=if(r.phase==Phase.Description) {
          val token=s.index.beginDescription(DescriptionSpec(t.source,t.incarnation,DescriptionTarget.Install(t.version,t.expected,t.owners),
            t.description.request,ManifestDescription(Vector.empty,Set.empty,true,false,None),r.seal.pairs.count))
          check(token==t.description); r.copy(description=Some(token),phase=Phase.Pairs)
        } else r
        val fixed=s.source.subject() match {
          case HeldPiecesWork.Subject.Ready(b,pairs,_) if b==r.seal.binding => pairs
          case _ => PublicationPieces.stale()
        }
        val b=r.seal.binding
        def digest(p: ProjectionAttribute)=HeldPiecesWork.pairFold(HeldPiecesWork.EmptyPairs,p).digest
        val after=r.seek.map { loc =>
          val pair=loc.fixed.fold(s.tags.read(b,loc.tag).map(SessionProjection.Keys.publishedTag.pair))(fixed.lift)
          pair.filter(p => digest(p)==loc.digest).getOrElse(PublicationPieces.stale())
        }
        val offered=read.attributes(after,restoreRows)
        if(offered.isEmpty) { check(r.pairs==r.seal.pairs); described.copy(phase=Phase.Begin) }
        else {
          val page=budget(offered)(p => 256L+size(p.key.value)+size(p.value.value))
          check(page.distinct.sorted(using ProjectionAttribute.ordering)==page && after.forall(ProjectionAttribute.ordering.lt(_,page.head)))
          val chain=page.foldLeft(r.pairs)(HeldPiecesWork.pairFold)
          check(chain.count<=r.seal.pairs.count && s.index.appendDescription(t.description,r.pairs.count,page)==chain.count)
          val last=page.last; val i=fixed.indexOf(last)
          val locator=if(i>=0) HeldRestoreJournal.Seek(Some(i),"",digest(last)) else {
            check(last.key==SessionProjection.Keys.publishedTag.key)
            HeldRestoreJournal.Seek(None,s.tags.locate(b,last.value.value),digest(last))
          }
          described.copy(pairs=chain,seek=Some(locator))
        }
      case Phase.Begin =>
        check(r.pairs==r.seal.pairs && r.description.contains(t.description))
        val token=imported(s.index.beginRestore(spec)(authority,verifier))
        check(token.stage==StageToken(t.description.namespace,t.source,t.incarnation,t.version,token.stage.id))
        r.copy(stage=Some(token),phase=if(t.chunkCount==0) Phase.Verify else Phase.Append)
      case Phase.Append =>
        val page=budget(read.pieces(r.appended.next,restoreRows))(p => 256L+p.components.fold(0L)(_.size.toLong*32)+
          32L*(size(p.chunk.text)+p.chunk.segments.iterator.map(size).sum))
        check(page.nonEmpty && page.forall(p => p.ordinal.isInstanceOf[HeldOrdinal.Legacy] && p.components.nonEmpty))
        val next=page.foldLeft(r.appended)(HeldProgress.append)
        check(imported(s.index.restorePart(r.stage.get,RestorePart.Chunks(r.appended.next,page))(authority,verifier))==next)
        check(next.next<=t.chunkCount)
        r.copy(appended=next,phase=if(next.next==t.chunkCount) Phase.Verify else Phase.Append)
      case Phase.Verify =>
        check(r.appended==StageProgress(t.chunkCount,t.contentDigest))
        val before=r.verification.fold(0)(_.checked)
        val v=imported(s.index.sealRestore(r.stage.get,r.appended,before)(authority,verifier))
        check(v.checked>before || (v.sealedVersion && v.checked==before))
        r.copy(verification=Some(v),phase=if(v.sealedVersion) Phase.Sealed else Phase.Verify)
      case _ => PublicationPieces.stale()
    }
    val next=progress.copy(cursor=r.cursor.copy(sequence=Math.incrementExact(r.cursor.sequence)))
    if(!live) PublicationPieces.stale()
    next
  }
  private def size(text: String): Long = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong
  /** A byte target selects shorter pages, never a new singleton limit. The port judges that leaf. */
  private def budget[A](items: Vector[A])(charge: A => Long): Vector[A] = {
    var bytes=0L
    items.takeWhile { item => val first=bytes==0; bytes+=charge(item); first || bytes<=4L*1024*1024 }
  }
}
