package chronicle

import cats.effect.IO
import izumi.functional.bio.{Error2,F}
import java.util.UUID
import ponygirls.retrieval.*
import HeldPiecesWork.Subject
import PiecesPreparationJournal.{Attempt,Key,Origin,Receipt,State}

/** Dark pieces-only walk. A pass has no side queue: finish (or report a continuation for)
  * one bounded turn before seeking the next key. Another process can start at the beginning;
  * only Chronicle's journals and the independently read index point decide where it resumes. */
private[chronicle] object HeldFillWalk {
  enum MissingAuthority { case SourceRow, PublishedPointer }
  enum Result {
    case OrdinaryCurrent, RestoredCurrent, Installed, NoPublication, Detached
    case UnprovedAdmission(source: UUID,reason: HeldPiecesProof.Reason)
    case HeldOmission(reason: HeldPiecesProof.Reason)
    case OrdinaryOmission(reason: PiecesPreparationJournal.Reason)
    case OrdinaryHold(why: PiecesFill.Hold)
    case UnfencedWork(source: UUID,reason: MissingAuthority)
    case Unreadable(key: Key)
    case Rejected(at: HeldRestoreJournal.Cursor,why: HeldRestoreJournal.Refusal)
    case MoreWork, Busy, Moved, ConflictingPoint
  }
  trait Lane {
    def seek(after: Option[UUID],limit: Int): List[UUID]
    def inheritedAdmission(binding: HeldPiecesProof.Binding): Boolean
    def reading: HeldSearchVerify.Lane
    def switch: HeldRestoreSwitch.Lane
    def reconciliation: HeldOmissionReconcile.Lane
    def ordinary(id: UUID): PiecesFill.Outcome
    def cleanup(id: UUID,seen: Seen): Unit
    def detach(row: SearchFill.Source,point: PiecesSwitch.IndexPoint): Unit
  }
  final case class Seen(row: Option[SearchFill.Source],point: PiecesSwitch.IndexPoint,proof: Option[HeldPiecesWork.Row],restore: Option[HeldRestoreJournal.Row])
  enum Action {
    case End(result: Result)
    case Reconcile(key: Key)
    case Prepare, Tombstone
  }
  final case class Decision(seen: Seen,cleanup: Boolean,action: Action)
  private def check(ok: Boolean): Unit = if(!ok) throw DomainError("held-walk-conflict","inconsistent held work")

  private def bound(a: Attempt,b: HeldPiecesProof.Binding): Boolean = {
    val s=b.source; val x=a.binding
    a.key==Key(s.session,s.generation) && s.owner==x.owner && s.revision==x.revision && s.revisionBinding==x.revisionBinding &&
      x.profile==b.profile.profile && x.count==b.count && ((x.origin==Origin.PublishedFill)==x.pointer.contains(s.generation))
  }
  private def recorded(a: Attempt,b: HeldPiecesProof.Binding,pin: ManifestPin): Boolean = {
    val id=b.source.session.toString
    a.state==State.Sealed && bound(a,b) && a.version.contains(pin.version) && a.binding.indexed.exists(x =>
      x.incarnation.live && x.form==b.form && a.reason.isEmpty && a.pairs==x.pairCount &&
        a.description.contains(DescriptionToken(SessionProjection.piecesNamespace,id,x.incarnation,a.request)) && a.appended==StageProgress(b.count,x.digest) &&
        a.stage.contains(StageToken(SessionProjection.piecesNamespace,id,x.incarnation,pin.version,pin.id)))
  }
  // The receipt of an earlier, fenced life when a damaged posting leaves no binding to compare: its own tokens only.
  private def historical(a: Attempt,id: UUID,g: UUID,pin: ManifestPin): Boolean =
    a.state==State.Sealed && a.key==Key(id,g) && a.version.contains(pin.version) && a.binding.indexed.exists(x =>
      x.incarnation.live && a.reason.isEmpty && a.pairs==x.pairCount &&
        a.description.contains(DescriptionToken(SessionProjection.piecesNamespace,id.toString,x.incarnation,a.request)) &&
        a.stage.contains(StageToken(SessionProjection.piecesNamespace,id.toString,x.incarnation,pin.version,pin.id)))
  private def posting(s: Subject,g: UUID): Boolean = s==Subject.Bad(g,HeldPiecesProof.Reason.Posting)
  // Reconstruct the fresh mapping rather than treating an editable target or a version prefix
  // as the identity of this attempt. This authenticates neither page content nor an installation.
  private def maps(id: UUID,r: HeldRestoreJournal.Row): Boolean = {
    val seal=r.seal; val b=seal.binding
    val at=HeldPiecesJournal.Cursor(id,r.cursor.attempt,0,HeldPiecesJournal.Phase.Seal)
    val content=StageProgress(b.count,seal.request.held.contentDigest)
    val evidence=HeldPiecesWork.Row(at,b.source.generation,"",0L,content,seal.pairs,"",0,true,None)
    b.source.session==id && r.cursor.session==id && b.fence.incarnation.live && b.fence.expected.isEmpty &&
      seal==HeldPiecesWork.seal(b,evidence) && r.effective==seal.request.copy(target=seal.request.target.copy(replaces=r.effective.target.replaces))
  }
  def decision(l: Lane,id: UUID): Decision = l.reading.read(HeldSearchVerify.Step.Header) { at =>
    val row=at.source(id); val g=row.filterNot(_.tombstone).flatMap(_.published)
    val pt=PiecesSwitch.point(at.index,id.toString)
    at.borrow(id) { (source,journal) =>
      val restore=journal.current; val proof=source.checkpoint(); val s=source.subject()
      val ready=s match {case Subject.Ready(b,_,_) => Some(b); case _ => None}
      val seen=Seen(row,pt,proof,restore)
      val pending=restore.filter(r => r.receipt.isEmpty && !r.ended)
      val installed=restore.filter(r => r.receipt.exists(v => g.contains(v.binding.source.generation) || g.contains(r.seal.binding.source.generation)))
      // A receipt's pre-install proof is intentionally historical: its fence no longer matches
      // the live head. Never turn its obsolete fingerprint into a cleanup request.
      val obsoleteProof=proof.exists(p => !restore.exists(r => r.receipt.nonEmpty && r.cursor.attempt==p.cursor.attempt) && (s match {
        case Subject.Ready(b,meta,layout) => p.generation!=b.source.generation || p.basis!=HeldPiecesWork.fingerprint(b,meta)+layout
        case Subject.Bad(gen,why) => p.generation!=gen || !p.omission.contains(why) || p.basis!=why.toString
        case _ => true
      }))
      val clean=pending.exists(r => !ready.contains(r.seal.binding)) || obsoleteProof
      val action=g match {
        // No source guard is available here. A proof without a restore header has no
        // independently readable epoch; never infer that it belongs to a different life.
        case None if pt.life.live && (restore.exists(r => !r.ended && r.effective.target.incarnation==pt.life) ||
            proof.exists(p => !restore.exists(_.cursor.attempt==p.cursor.attempt))) =>
          Action.End(Result.UnfencedWork(id,if(row.isEmpty) MissingAuthority.SourceRow else MissingAuthority.PublishedPointer))
        case None if row.exists(_.tombstone) && pt.life.live && restore.exists(_.effective.target.incarnation!=pt.life) =>
          Action.End(Result.ConflictingPoint) // The prior life was fenced. No purge of a new, unrelated life.
        case None if row.exists(_.tombstone) && pt.life.live => Action.Tombstone
        case None => Action.End(if(pt.head.isEmpty) Result.NoPublication else Result.ConflictingPoint)
        case Some(generation) =>
          val key=Key(id,generation); val ordinary=at.ordinary(key)
          // Claimed drafts are never converted into jobless work, including a sealed draft with no receipt.
          val receipt=ordinary.reverseIterator.find(_.receipt.nonEmpty)
          (installed,receipt.flatMap(a => a.receipt.map(a -> _))) match {
            case (Some(r),old) if pt.head.nonEmpty =>
              val b=ready.getOrElse(throw DomainError("held-walk-conflict","unreadable restored publication"))
              check(b.source.session==id && b.source.generation==generation && old.forall {
                case (a,Receipt.Installed(pin)) => recorded(a,b,pin) && a.binding.indexed.exists(_.incarnation.epoch<pt.life.epoch)
                case _ => false
              })
              val v=r.receipt.get
              check(maps(id,r) && v.token.stage.id==v.head.pin.id && v.binding.fence.incarnation==pt.life)
              ManifestPublicationAuthority.restored(ManifestPublicationAuthority.Live(b.source,b.profile,b.form,b.count),pt.life,pt.head.get,journal,at.index)
              val trusted= !l.inheritedAdmission(b) || (s match {
                case Subject.Ready(_,fixed,layout) if layout.endsWith(HeldRestorePreparation.ForwardBasis) => proof.exists(p => p.done && p.omission.isEmpty &&
                  p.generation==generation && p.cursor.session==id && p.cursor.attempt==r.seal.attempt &&
                  p.basis==HeldPiecesWork.fingerprint(r.seal.binding,fixed)+layout && HeldPiecesWork.seal(r.seal.binding,p)==r.seal)
                case _ => false
              })
              Action.End(if(trusted) Result.RestoredCurrent else Result.UnprovedAdmission(id,HeldPiecesProof.Reason.Posting))
            case (Some(_),_) => Action.End(Result.ConflictingPoint)
            case (_,Some((_,_: Receipt.NotIndexed))) => Action.Reconcile(key)
            case (_,Some((a,Receipt.Installed(pin)))) =>
              val valid=ready.exists(b => b.source.session==id && b.source.generation==generation && recorded(a,b,pin))
              if(valid && pt.head.exists(_.pin==pin) && a.binding.indexed.exists(_.incarnation==pt.life) &&
                  at.index.stageStatus(a.stage.get)==StageStatus(a.appended,Some(SealProgress(a.checked,true)),Some(pin))) Action.End(Result.OrdinaryCurrent)
              else if((valid || posting(s,generation) && historical(a,id,generation,pin)) && pt.head.isEmpty && a.binding.indexed.exists(_.incarnation.epoch<pt.life.epoch)) Action.Prepare
              else Action.End(Result.ConflictingPoint)
            case _ if pt.head.nonEmpty => Action.End(Result.ConflictingPoint)
            case _ if ordinary.exists(a => a.open && a.binding.origin!=Origin.PublishedFill) => Action.End(Result.Moved)
            case _ => Action.Prepare
          }
      }
      Decision(seen,clean,action)
    }
  }

  /** Called after taking the existing preparation guards. The store rereads the source row and
    * physical checkpoint at that point. No purge here; an epoch change already fenced the token. */
  def retire(id: UUID,seen: Seen,live: Option[SearchFill.Source],s: HeldRestoreWork.Scope): Unit = {
    if(live!=seen.row || PiecesSwitch.point(s.index,id.toString)!=seen.point || s.source.checkpoint()!=seen.proof || s.journal.current!=seen.restore)
      PublicationPieces.stale()
    val sub=s.source.subject()
    val staleRow=seen.restore.filter(r => r.receipt.isEmpty && !r.ended && !(sub match {
      case Subject.Ready(b,_,_) => b==r.seal.binding
      case _ => false
    }))
    staleRow.foreach { r =>
      val t=r.effective.target; val b=r.seal.binding
      check(maps(id,r) && b.fence.incarnation==t.incarnation &&
        r.description.forall(_==t.description) && r.stage.forall(_ => r.description.nonEmpty))
      r.stage.foreach(v => check(s.journal.anchor(t.incarnation,t.version).contains(v.stage)))
      if(t.incarnation==seen.point.life) {
        // A missing/unpublished PG source has no preparation source lock. Only the tombstone
        // authority can detach a live incarnation; do not retire anything under this observation.
        if(!s.hasSourceLock || live.forall(x => x.tombstone || x.published.isEmpty)) PublicationPieces.stale()
        r.stage match {
          case Some(restore) =>
            val token=restore.stage
            check(token==StageToken(t.description.namespace,t.source,t.incarnation,t.version,token.id) &&
              !seen.point.head.exists(_.pin==ManifestPin(t.version,token.id)))
            // Port refuses installed or pinned stages under its own guard; collected is idempotent.
            s.index.abandonStage(token)
          case None => r.description.foreach(s.index.abandonDescription) // refuses an assigned description
        }
      }
      // Same joined commit as the exact abandonment. Retain the full stage as the CAS
      // anchor but never use a sealed header as evidence that retirement is still pending.
      s.journal.save(r.copy(cursor=r.cursor.copy(sequence=Math.incrementExact(r.cursor.sequence)),phase=HeldRestoreJournal.Phase.Retired))
    }
    seen.proof.foreach { p =>
      val belongs=seen.restore.exists(r => r.cursor.attempt==p.cursor.attempt && r.receipt.nonEmpty)
      val current=sub match {
        case Subject.Ready(b,fixed,layout) => p.generation==b.source.generation && p.basis==HeldPiecesWork.fingerprint(b,fixed)+layout
        case Subject.Bad(g,why) => p.generation==g && p.omission.contains(why) && p.basis==why.toString
        case _ => false
      }
      if(!belongs && !current) s.source.erase()
    }
  }

  type Failure = WalkFailure | HeldPiecesWork.Invalid | HeldSearchVerify.InconsistentJournal
  final case class Opening[F[+_,+_]](outcome: HeldRestorePreparation.Outcome,
    advance: (HeldRestorePreparation.Cursor,Int) => F[Failure,HeldRestorePreparation.Outcome])
  trait Steps[F[+_,+_]] {
    def seek(after: Option[UUID],limit: Int): F[WalkFailure,List[UUID]]
    def observe(id: UUID): F[Failure,Decision]
    def detach(row: SearchFill.Source,point: PiecesSwitch.IndexPoint): F[Failure,Unit]
    def cleanup(id: UUID,seen: Seen): F[Failure,Unit]
    def settle(key: Key): F[Failure,HeldOmissionReconcile.Outcome]
    def open(id: UUID): F[Failure,Opening[F]]
    def install(prepared: HeldRestorePreparation.Outcome.Prepared): F[Failure,Unit]
    def ordinary(id: UUID): F[Failure,PiecesFill.Outcome]
    def omission(id: UUID,g: UUID,why: HeldPiecesProof.Reason): F[Failure,(HeldPiecesProof.Outcome,Boolean)]
  }
  private val AdvanceRows=128
  private def turn[F[+_,+_]: Error2](steps: Steps[F],id: UUID,advances: Int): F[Failure,Result] = {
    import HeldRestorePreparation.Outcome as O
    def settle(key: Key): F[Failure,Result] = steps.settle(key).map {
      case HeldOmissionReconcile.Outcome.Settled(_,why,_,_) => Result.OrdinaryOmission(why)
      case HeldOmissionReconcile.Outcome.StalePublication => Result.Unreadable(key)
      case HeldOmissionReconcile.Outcome.ConflictingPoint => Result.ConflictingPoint
    }
    def confirm(expected: Result,result: Result): F[Failure,Result] = steps.observe(id).map(_.action match {
      case Action.End(`expected`) => result
      case Action.End(Result.ConflictingPoint) => Result.ConflictingPoint
      case _ => Result.Moved
    })
    def prepare(seen: Seen): F[Failure,Result] = steps.open(id).flatMap { opened =>
      def advance(out: O,left: Int): F[Failure,Result] = out match {
        case O.More(cursor) if left>0 => opened.advance(cursor,AdvanceRows).flatMap(advance(_,left-1))
        case _: O.More => F.pure(Result.MoreWork)
        case p: O.Prepared => steps.install(p) *> confirm(Result.RestoredCurrent,Result.Installed)
        case O.Reconcile(k) => settle(k)
        case O.SameSpace => steps.ordinary(id).flatMap {
          case PiecesFill.Outcome.Installed => confirm(Result.OrdinaryCurrent,Result.Installed)
          case PiecesFill.Outcome.AlreadyInstalled => confirm(Result.OrdinaryCurrent,Result.OrdinaryCurrent)
          case PiecesFill.Outcome.NotIndexed(_) => seen.row.flatMap(_.published).fold(F.pure(Result.Moved))(g => settle(Key(id,g)))
          case PiecesFill.Outcome.Held(why) => F.pure(Result.OrdinaryHold(why))
          case _ => F.pure(Result.Moved)
        }
        case O.Omitted(_,g,why) => steps.omission(id,g,why).map {
          case (HeldPiecesProof.Outcome.Omitted(`id`,`g`,`why`),unproved) => if(unproved) Result.UnprovedAdmission(id,why) else Result.HeldOmission(why)
          case _ => Result.Moved
        }
        case O.Absent | O.Stale => F.pure(Result.Moved)
        case O.Occupied => F.pure(Result.ConflictingPoint)
        case O.Rejected(at,why) => F.pure(Result.Rejected(at,why))
      }
      advance(opened.outcome,advances)
    }
    steps.observe(id).flatMap { d =>
      def cleanup: F[Failure,Unit] = F.when(d.cleanup)(steps.cleanup(id,d.seen))
      d.action match {
        case Action.End(r: Result.UnfencedWork) => F.pure(r)
        case Action.End(r: Result.UnprovedAdmission) => F.pure(r)
        case Action.End(Result.ConflictingPoint) => F.pure(Result.ConflictingPoint)
        case Action.Tombstone => steps.detach(d.seen.row.get,d.seen.point).as(Result.Detached)
        case Action.End(result) => cleanup.as(result)
        case Action.Reconcile(k) => cleanup *> settle(k)
        case Action.Prepare => cleanup *> prepare(d.seen)
      }
    }
  }
  // open can refuse a bad header before it enters the proof producer. Persist the exact
  // omission under the ordinary preparation admission, never an old reason at a moved point.
  def recordOmission(l: Lane,id: UUID,g: UUID,why: HeldPiecesProof.Reason): (HeldPiecesProof.Outcome,Boolean) = {
    var admissionUnproved=false
    val p=new HeldPiecesProducer(new HeldPiecesWork.Store {
      def unit[A](session: UUID,writing: Boolean)(work: HeldPiecesWork.View => A): A = l.switch.preparation.unit(session,writing) { s =>
        if(!s.hasSourceLock || s.index.manifestHead(id.toString).nonEmpty) PublicationPieces.stale()
        val subject=s.source.subject()
        val life=s.index.incarnation(id.toString)
        // A proven installation in a fenced, earlier life is historical. It is not a
        // current receipt and cannot invalidate this later proof's observed omission.
        if(!s.ordinary(Key(id,g)).forall(a => a.receipt.forall {
          case Receipt.Installed(pin) => subject match {
            case Subject.Ready(b,_,_) => recorded(a,b,pin) && a.binding.indexed.exists(_.incarnation.epoch<life.epoch)
            case bad => posting(bad,g) && historical(a,id,g,pin) && a.binding.indexed.exists(_.incarnation.epoch<life.epoch)
          }
          case _ => false
        })) PublicationPieces.stale()
        subject match {
          case Subject.Bad(`g`,`why`) => ()
          case Subject.Ready(b,_,_) if b.source.generation==g && s.source.checkpoint().exists(_.omission.contains(why)) =>
            admissionUnproved=l.inheritedAdmission(b) && why==HeldPiecesProof.Reason.Posting
          case _ => PublicationPieces.stale()
        }
        work(s.source)
      }
    })
    (p.open(id),admissionUnproved)
  }
  final case class Limits(sources: Int,advances: Int,revisits: Int) {
    require(sources>0 && sources<=128 && advances>0 && revisits>=0)
  }
  /** Materialized exclusive continuation only. Incomplete source turns are delivered to report;
    * a new pass (including one after process loss) discovers those subjects from the journals. */
  final case class Page(after: Option[UUID],complete: Boolean)
  def page(l: Lane,after: Option[UUID],limits: Limits)(report: (UUID,Result) => Unit): IO[Page] =
    SearchWalkModule.heldPage(l,after,limits,report)
  def run(l: Lane,pageSize: Int,steps: Int,revisits: Int)(report: (UUID,Result) => Unit): IO[Boolean] =
    SearchWalkModule.heldFill(l,Limits(pageSize,steps,revisits),report)

  def next[F[+_,+_]: Error2](steps: Steps[F],after: Option[UUID],limits: Limits)(report: (UUID,Result) => F[Nothing,Unit]): F[Failure,Page] = {
    def one(id: UUID,left: Int): F[Failure,Result] = turn(steps,id,limits.advances).catchAll {
      case e: HeldPiecesWork.Invalid if e.reason==HeldPiecesProof.Reason.Posting && e.getSuppressed.isEmpty => F.pure(Result.UnprovedAdmission(id,e.reason))
      case _: HeldSearchVerify.InconsistentJournal => F.pure(Result.ConflictingPoint)
      case e: DomainError if e.getSuppressed.isEmpty && Set("projection","held-walk-conflict","conflict")(e.code) => F.pure(Result.ConflictingPoint)
      case e: RetrievalError if Set("conflict","stale-claim")(e.code) && e.getSuppressed.isEmpty => F.pure(Result.ConflictingPoint)
      case e: DomainError if e.code=="stale-publication" && e.getSuppressed.isEmpty => F.pure(Result.Moved)
      case e if SearchFillWalk.piecesBusy(e) => F.pure(Result.Busy)
      case e => F.fail(e)
    }.flatMap { r => if(left>0 && (r==Result.Moved || r==Result.Busy || r==Result.MoreWork || r.isInstanceOf[Result.Unreadable])) one(id,left-1) else F.pure(r) }
    steps.seek(after,limits.sources).flatMap { ids =>
      val keys=after.toList++ids
      if(ids.size>limits.sources || keys.zip(keys.drop(1)).exists((x,y) => x.toString>=y.toString)) F.fail(DomainError("non-advancing-seek","held fill directory did not advance"))
      else F.foldLeft(ids)(true) { (done,id) => one(id,limits.revisits).flatMap { r =>
        report(id,r).as(done && (r match {
          case Result.Busy | Result.Moved | Result.MoreWork | Result.ConflictingPoint | _: Result.UnprovedAdmission | _: Result.Rejected | _: Result.Unreadable | _: Result.UnfencedWork => false
          case _ => true
        }))
      }}.map(ok => Page(Option.when(ids.size==limits.sources)(ids.last),ok))
    }
  }
  trait Walk[F[+_,+_]] {
    def run(limits: Limits,report: (UUID,Result) => F[Nothing,Unit]): F[Failure,Boolean]
  }
  final class Impl[F[+_,+_]: Error2](steps: Steps[F]) extends Walk[F] {
    def run(limits: Limits,report: (UUID,Result) => F[Nothing,Unit]): F[Failure,Boolean] = {
      def loop(after: Option[UUID],complete: Boolean): F[Failure,Boolean] = next(steps,after,limits)(report).flatMap { p =>
        val ok=complete && p.complete
        p.after.fold(F.pure(ok))(k => loop(Some(k),ok))
      }
      loop(None,true)
    }
  }
}
