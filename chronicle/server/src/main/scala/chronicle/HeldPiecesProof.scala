package chronicle

import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.RuleId

/** Internal, jobless maintenance of one Chronicle publication. Nothing here creates a target incarnation,
  * stages or installs an index version, or grants consent. A seal is data, never a capability. */
private[chronicle] trait HeldPiecesProof {
  import HeldPiecesProof.*
  /** Open from live authority, resume the one matching attempt, or replace its stale checkpoint atomically. */
  def open(session: UUID): Outcome
  /** One bounded transaction, conditional on exactly the supplied checkpoint. A stale worker cannot replace it. */
  def advance(cursor: HeldPiecesJournal.Cursor,rows: Int): Outcome
  /** Read-only borrow. A later writer must borrow on its own guarded transaction, not carry this borrow over. */
  def withSeal[A](seal: Seal)(work: Reading => A): A
}

private[chronicle] object HeldPiecesProof {
  /** The legacy namespace identifies a Chronicle source lifetime, not a pieces-index creation. firstRevision
    * is the immutable binding of revision one. The published revision may be older than the head. */
  final case class Source(session: UUID,firstRevision: UUID,owner: String,generation: UUID,revision: Int,
    revisionBinding: UUID,lineage: Option[SessionProjection.LineagePin])
  /** Keep a retained target (including its epoch) distinct from enablement. None means no stored target,
    * not a made-up epoch. The expected ManifestHead binds the metadata revision as well as the version pin. */
  final case class Fence(enabled: Boolean,target: Option[OwnerTarget],consent: ChronicleIndexing.Eligibility,
    deployment: String,incarnation: Incarnation,expected: Option[ManifestHead])
  /** The registered Chronicle profile includes the original policy, annotation descriptor and verified space.
    * Its retrieval projection uses Chronicle's projection policy, not the current model or annotation policy. */
  final case class Binding(source: Source,profile: IndexProfile,form: ManifestVectorForm,rule: RuleId,count: Int,fence: Fence)
  final case class Pairs(count: Int,digest: String)
  /** The exact E13 mapping and canonical pair commitment. Restoring must first materialize those pairs, not
    * infer description authority from a token. Neither the checkpoint identity nor this value is live proof. */
  final case class Seal(attempt: UUID,binding: Binding,pairs: Pairs,request: RestoreSpec)

  enum Reason { case Profile, Form, Revision, Lineage, Coverage, Posting, Identity, Vector, Count, Piece, Attributes }
  enum Outcome {
    case Absent, SameSpace, Stale
    case More(cursor: HeldPiecesJournal.Cursor)
    case Omitted(session: UUID,generation: UUID,reason: Reason)
    case Proven(seal: Seal)
  }
  /** A borrow is valid only on its callback thread and until return. Import validation re-reads the sealed
    * checkpoint and live fence when invoked. Export is not supported. A borrow can materialize one page, then the caller must
    * release it before reading another; live proof probes do not spend a page. Pages are immutable values; never
    * retain a database cursor or an executable proof to use in another transaction. */
  trait Reading extends HeldProof {
    def pieces(first: Int,rows: Int): Vector[RestorePiece]
    /** Strictly after a canonical pair (None starts at the beginning); empty means exhaustion. */
    def attributes(after: Option[ProjectionAttribute],rows: Int): Vector[ProjectionAttribute]
  }
}

private[chronicle] final class HeldPiecesProducer(store: HeldPiecesWork.Store) extends HeldPiecesProof {
  import HeldPiecesProof.*
  import HeldPiecesJournal.*
  import HeldPiecesWork.*
  import scala.util.control.NonFatal
  private val maxRows=128
  private def bound(rows: Int): Int = { Check(rows>0,"invalid","a proof page must have a positive width"); rows.min(maxRows) }
  private def outcome(subject: Subject,row: Row): Outcome = row.omission.map(Outcome.Omitted(row.cursor.session,row.generation,_)).getOrElse {
    if(!row.done) Outcome.More(row.cursor) else subject match {
      case Subject.Ready(binding,_,_) => Outcome.Proven(seal(binding,row))
      case _ => Outcome.Stale
    }
  }
  private def write(session: UUID)(decide: (View,Subject,Option[Row]) => Either[Outcome,Row]): Outcome = {
    var transition=Option.empty[(Subject,Option[Row],Option[Row],Outcome)]
    try store.unit(session,true) { v =>
      val source=v.subject(); val before=v.checkpoint()
      decide(v,source,before) match {
        case Left(answer @ (Outcome.Absent | Outcome.SameSpace)) if before.nonEmpty =>
          if(v.subject()!=source) Outcome.Stale else {
            transition=Some((source,before,None,answer)); v.erase(); answer
          }
        case Left(answer) => answer
        case Right(after) =>
          if(v.subject()!=source) Outcome.Stale else {
            val answer=outcome(source,after)
            transition=Some((source,before,Some(after),answer)); v.save(after); answer
          }
      }
    } catch { case NonFatal(f) if transition.nonEmpty && StorageFailure.classOf(f).exists(k =>
        k==StorageFailureClass.OutcomeUnknown || k==StorageFailureClass.Unavailable) =>
      val (source,before,after,answer)=transition.get
      val observed=try store.unit(session,false)(v => (v.subject(),v.checkpoint())) catch {
        case NonFatal(read) => if(read ne f) f.addSuppressed(read); throw f
      }
      if(observed==(source,after)) answer
      else if(observed==(source,before)) throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,f)
      else throw f
    }
  }
  def open(session: UUID): Outcome = write(session) { (_,subject,before) =>
    def start(generation: UUID,basis: String,reason: Option[Reason]): Either[Outcome,Row] = before match {
      case Some(r) if r.generation==generation && r.basis==basis => Left(outcome(subject,r))
      case _ => Right(Row(Cursor(session,UUID.randomUUID(),0,Phase.Intervals),generation,basis,0L,StageProgress.Empty,
        EmptyPairs,"",0,false,reason))
    }
    subject match {
      case Subject.Absent => Left(Outcome.Absent)
      case Subject.SameSpace => Left(Outcome.SameSpace)
      case Subject.Bad(g,why) => start(g,why.toString,Some(why))
      case Subject.Ready(b,fixed,layout) => start(b.source.generation,fingerprint(b,fixed)+layout,None)
    }
  }
  def advance(cursor: Cursor,rows: Int): Outcome = {
    val n=bound(rows)
    write(cursor.session) { (v,subject,before) => (subject,before) match {
      case (Subject.Ready(b,fixed,layout),Some(r)) if r.cursor==cursor && r.basis==fingerprint(b,fixed)+layout && !r.done && r.omission.isEmpty =>
        def next(phase: Phase)=r.copy(cursor=cursor.copy(sequence=Math.incrementExact(cursor.sequence),phase=phase))
        try Right(cursor.phase match {
          case Phase.Intervals => v.intervals(b,r.interval,n).fold(next(Phase.Content))(end => next(Phase.Intervals).copy(interval=end))
          case Phase.Content =>
            val page=v.pieces(b,r.content.next,n)
            val end=r.content.next.toLong+page.size
            requireFact(end<=b.count && page.size<=n && (page.nonEmpty || end==b.count),Reason.Coverage)
            next(if(end==b.count) Phase.Attributes else Phase.Content).copy(content=page.foldLeft(r.content)(HeldProgress.append))
          case Phase.Attributes =>
            val tags=v.tags(b,r.tag,n+1).iterator.buffered
            var at=r.fixed; var mark=r.tag; var digest=r.pairs; var used=0
            while(used<n && (at<fixed.size || tags.hasNext)) {
              val compared=if(at==fixed.size) 1 else if(!tags.hasNext) -1 else ProjectionAttribute.ordering.compare(fixed(at),tags.head._1)
              val pair=if(compared>0) tags.head._1 else fixed(at)
              if(compared<=0) at+=1
              if(compared>=0) mark=tags.next()._2
              digest=pairFold(digest,pair); used+=1
            }
            next(if(at==fixed.size && !tags.hasNext) Phase.Seal else Phase.Attributes).copy(fixed=at,tag=mark,pairs=digest)
          case Phase.Seal => requireFact(r.content.next==b.count,Reason.Coverage); next(Phase.Seal).copy(done=true)
        }) catch { case e: Invalid => Right(next(cursor.phase).copy(content=StageProgress.Empty,pairs=EmptyPairs,tag="",omission=Some(e.reason))) }
      case _ => Left(Outcome.Stale)
    }}
  }
  def withSeal[A](expected: Seal)(work: Reading => A): A = store.unit(expected.binding.source.session,false)(borrow(_,expected)(work))
  /** Also used on a view opened by the successor in its own already guarded transaction. No nested unit. */
  private[chronicle] def borrow[A](v: View,expected: Seal)(work: Reading => A): A = {
    import ponygirls.retrieval.*
    val thread=Thread.currentThread(); var open=true
    def scope(): Unit = if(Thread.currentThread()!=thread || !open) throw new IllegalStateException("expired proof borrow")
    var served=false
    def onePage(): Unit = { scope(); Check(!served,"invalid","release the held borrow between pages"); served=true }
    def current(): Option[Subject.Ready] = { scope(); v.subject() match {
      case s @ Subject.Ready(b,meta,layout) if b==expected.binding && v.checkpoint().exists(r => r.done && r.omission.isEmpty &&
        r.basis==fingerprint(b,meta)+layout && seal(b,r)==expected) => Some(s)
      case _ => None
    }}
    def requireCurrent(): Subject.Ready = current().getOrElse(PublicationPieces.stale())
    try {
      requireCurrent()
      work(new HeldPiecesProof.Reading {
        def verify(access: HeldAccess): Boolean = { scope(); expected.binding.fence.incarnation.live && access==HeldAccess.Import(expected.request) && current().nonEmpty }
        def pieces(first: Int,rows: Int): Vector[RestorePiece] = {
          onePage(); val b=requireCurrent().binding; Check(first>=0 && first<=b.count,"invalid","invalid proof offset")
          val page=v.pieces(b,first,bound(rows)); requireCurrent(); page
        }
        def attributes(after: Option[ProjectionAttribute],rows: Int): Vector[ProjectionAttribute] = {
          onePage(); val s=requireCurrent(); val n=bound(rows); val key=SessionProjection.Keys.publishedTag.key
          val tags=after match {
            case Some(p) if p.key.value>key.value => Vector.empty
            case _ => v.afterTag(s.binding,after.filter(_.key==key).map(_.value.value),n)
          }
          val page=(s.fixed.filter(p => after.forall(ProjectionAttribute.ordering.lt(_,p)))++tags).distinct.sorted(using ProjectionAttribute.ordering).take(n)
          requireCurrent(); page
        }
      })
    } finally open=false
  }
}
