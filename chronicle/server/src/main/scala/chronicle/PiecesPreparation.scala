package chronicle

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{HexFormat, UUID}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** Prepare before (not during) the legacy switch. Each checkpoint owns one publication/index/journal transaction.
  * The candidate preflight carries materialized pages, scalar seeks and proofs, never a borrowed view. */
private[chronicle] object PiecesPreparation {
  import PiecesPreparationJournal.*

  val WorkingRows=256
  private val WorkingBytes=4L*1024*1024
  private val PairEnvelope=128L
  private val PieceEnvelope=512L
  private val LexicalExpansion=6L
  private val ComponentCharge=24L
  private val TagKey=SessionProjection.Keys.publishedTag.key
  private val Header=ManifestDescription(Vector.empty,Set.empty,true,false,None)

  trait Lane {
    def unit[A](work: Scope => A): A
    def carrySlots: Int = PiecesCarry.WorkingSlots
    /** The narrower legacy staging guard, checked anew after rolling back a refused preparation. */
    def requireStaging(): Unit
  }
  final case class Scope(reader: PublicationPieces,index: RetrievalUnit,profile: RetrievalProfile,catalog: IndexProfileCatalog,
    journal: Journal,authorized: () => Boolean) {
    def matchesSpace(profileId: String): Boolean = PiecesPreparation.matchesSpace(catalog,profile,profileId)
  }
  def matchesSpace(catalog: IndexProfileCatalog,profile: RetrievalProfile,profileId: String): Boolean =
    catalog.find(profileId).exists(_.embedding==profile.space)

  /** Each callback borrows one joined archive, journal and pieces snapshot. Materialize its results
    * before returning; do not retain views, nest units, or use a read snapshot as write authority.
    * The write lane rechecks the witnesses under its publication guards. */
  trait CandidateLane extends Lane {
    def readCandidate[A](work: CandidateRead => A): A
  }
  /** `latest` includes the latest inert marker, and `authorized` tests the candidate's claim,
    * revision binding, target and indexing preference in the same snapshot as the other reads. */
  final case class CandidateRead(reader: PublicationPieces,index: RetrievalReads,profile: RetrievalProfile,catalog: IndexProfileCatalog,
    latest: Key => Option[Attempt],authorized: () => Boolean)

  trait PublishedLane extends Lane {
    def read[A](work: PublicationPieces => A): A
  }
  private final case class Plan(read: PublicationPieces.Plan,binding: Binding,skip: Option[Reason])
  private enum Tags { case Seek(after: Option[String]); case Done }
  private final case class Cursor(first: Int,after: Option[ProjectionAttribute],tags: Tags) {
    def advance(page: Vector[ProjectionAttribute]): Cursor = copy(first=first+page.size,after=page.lastOption.orElse(after))
  }
  private val Start=Cursor(0,None,Tags.Seek(None))
  final case class Prepared(attempt: Attempt,indexPoint: Option[PiecesSwitch.IndexPoint])
  private final case class Continued(cursor: Cursor,checkpoint: Attempt,terminal: Option[Prepared])
  private enum Page { case Pairs, Leaf, Carry }
  private final case class SampleCapacity(error: RetrievalError) extends RuntimeException(error)
  private final case class Capacity(binding: Binding,page: Page,rows: Int,error: RetrievalError) extends RuntimeException(error)
  private final case class WriteRefusal(plan: Plan,before: Incarnation,error: RetrievalError) extends RuntimeException(error)
  private final class Whole extends RuntimeException(null,null,false,false)

  private final case class Subject(key: Key,owner: String,metadata: api.Metadata,revision: Int,fill: Boolean)
  private final case class Witness(read: PublicationPieces.Plan,profile: RetrievalProfile,latest: Option[Attempt],
    parent: Option[(Key,Option[Attempt])],point: PiecesSwitch.IndexPoint) {
    def requirePlan(reader: PublicationPieces,deployed: RetrievalProfile,authorized: () => Boolean): Unit = {
      if(deployed!=profile || !authorized()) PublicationPieces.stale()
      reader.recheck(read)
    }
    def requireJournal(held: Option[Attempt],lookup: Key => Option[Attempt]): Unit =
      if(held!=latest || parent.exists((key,receipt) => lookup(key)!=receipt)) PublicationPieces.stale()
    def requirePoint(index: RetrievalReads,expected: PiecesSwitch.IndexPoint): Unit =
      if(PiecesSwitch.point(index,read.target.session.toString)!=expected) PublicationPieces.stale()
  }
  private final case class Candidate(lane: CandidateLane,witness: Witness) {
    def page[A](key: Key)(work: CandidateRead => A): A = lane.readCandidate { scope =>
      witness.requirePlan(scope.reader,scope.profile,scope.authorized)
      witness.requireJournal(scope.latest(key),scope.latest)
      witness.requirePoint(scope.index,witness.point)
      work(scope)
    }
    def committed(checkpoint: Attempt): Candidate = {
      val next=if(checkpoint.description.nonEmpty) witness.point.copy(life=witness.point.life.copy(live=true)) else witness.point
      copy(witness=witness.copy(latest=Some(checkpoint),point=next))
    }
  }
  private final case class Entrance(candidate: Candidate,binding: Binding,skip: Option[Reason],
    form: Option[ManifestVectorForm],parent: Option[PiecesCarry.Proven],heldCarry: Boolean)

  def prepare(claim: Claim,candidate: UUID,lane: CandidateLane,countLimit: Int): Option[Attempt] = {
    val key=Key(claim.sessionId,candidate)
    val subject=Subject(key,claim.owner,claim.snapshot.metadata,claim.revision,false)
    try {
      val (initial,pinned)=candidatePreflight(claim,subject,lane,countLimit)
      Some(prepare(subject,lane,initial,Some(pinned)).attempt)
    } catch {
      case error: DomainError if error.code=="stale-publication" =>
        requireClean(error)
        try { lane.requireStaging(); None } catch {
          case scala.util.control.NonFatal(check) if !clean(check) => throw unclean(check)
        }
      case error: RetrievalError => requireClean(error); throw storageFailure(error)
    }
  }

  def preparePublished(read: PublicationPieces.Plan,metadata: api.Metadata,binding: Binding,lane: PublishedLane,
    countLimit: Int,profile: RetrievalProfile,point: PiecesSwitch.IndexPoint,previous: Option[Attempt]): Option[Prepared] = {
    val key=Key(read.target.session,read.publication.generation)
    Check(binding.origin==Origin.PublishedFill && binding.basis==read.basis && binding.count==read.count && binding.indexed.isEmpty,
      "internal","invalid published pieces preparation binding")
    val subject=Subject(key,binding.owner,metadata,binding.revision,true)
    val preflight=try Some(publishedPreflight(subject,read,binding,lane,countLimit,profile,point,previous)) catch {
      case _: PublicationPieces.NotDense => None
    }
    preflight.map(initial => prepare(subject,lane,initial,None))
  }

  private def prepare(subject: Subject,lane: Lane,initial: (Plan,Cursor),pinned: Option[Candidate]): Prepared = {
    val (plan,start)=initial
    val metadata=attributes(subject)
    var current=Option.empty[Continued]
    var candidate=pinned
    var pairLimit=WorkingRows
    var leafLimit=WorkingRows
    val carrySlots=lane.carrySlots
    Check(carrySlots>0 && carrySlots<=PiecesCarry.WorkingSlots,"internal","invalid carried append working bound")
    var carryLimit=carrySlots
    var refused=Option.empty[Binding]
    while(!current.exists(_.terminal.nonEmpty)) {
      val seek=current.fold(start)(_.cursor)
      val offered=candidate.flatMap { held =>
        val prior=resumable(subject,plan,held.witness.latest,refused)
        val pairs=prior.fold(0)(_.pairs)
        Option.when(refusal(plan,refused).isEmpty && prior.forall(_.state==State.Preparing) && plan.binding.indexed.exists(_.pairCount>pairs)) {
          candidatePairs(held,subject.key,metadata,resumeCursor(subject,seek,pairs),pairLimit)
        }
      }
      try {
        val next=lane.unit(scope => step(scope,subject,metadata,plan,seek,pairLimit,leafLimit,carryLimit,refused,candidate.map(_.witness),offered))
        current=Some(next)
        candidate=candidate.map(_.committed(next.checkpoint))
      } catch {
        // A joint refusal dooms that entire unit. Never retry a page in the failed scope.
        case failed: WriteRefusal =>
          // Only an observed movement explains a CAS refusal; conflict at the unchanged point is a fault.
          val changed=observeRefusal(failed) {
            candidate.get.lane.readCandidate { scope =>
              if(!scope.authorized()) PublicationPieces.stale()
              scope.reader.recheck(failed.plan.read)
              val source=subject.key.session.toString
              val indexed=failed.plan.binding.indexed.get
              val at=PiecesSwitch.point(scope.index,source)
              at.head!=indexed.expected || (at.life!=indexed.incarnation && at.life!=failed.before)
            }
          }
          if(changed) throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,failed.error)
          throw failed.error
        case failed @ Capacity(binding,page,rows,error) =>
          requireClean(failed)
          (page,rows) match {
            case (Page.Carry,1) => throw error
            case (Page.Carry,n) => carryLimit=n/2
            case (_,1) => refused=Some(binding)
            case (Page.Pairs,n) => pairLimit=n/2
            case (Page.Leaf,n) => leafLimit=n/2
          }
      }
    }
    current.get.terminal.get
  }

  // A port can attach cleanup failure to the inner refusal or the unit can attach it to our wrapper.
  @scala.annotation.tailrec
  private def clean(error: Throwable): Boolean =
    if(error.getSuppressed.nonEmpty) false else {
      val cause=error.getCause
      if(cause==null || (cause eq error)) true else clean(cause)
    }
  private def unclean(error: Throwable): StorageFailure = StorageFailure(StorageFailureClass.Fault,None,error)
  private def requireClean(error: Throwable): Unit = if(!clean(error)) throw unclean(error)
  // Returning a committed snapshot can itself fail, without any suppressed exception.
  private def failedClose(error: Throwable): Boolean = StorageFailure.reported(error) match {
    case ponygirls.runtime.JdbcFailure("database-close-failed",_) => true
    case _ => false
  }
  private def observeRefusal[A](refusal: Throwable)(read: => A): A = {
    requireClean(refusal)
    try read catch { case scala.util.control.NonFatal(failure) if !clean(failure) || failedClose(failure) =>
      if(failure ne refusal) failure.addSuppressed(refusal)
      throw unclean(failure)
    }
  }

  private[chronicle] def storageFailure(error: RetrievalError): StorageFailure = {
    val kind=error match {
      case RetrievalError("unavailable",_,Some(UnavailableReason.DeadlineExceeded)) => StorageFailureClass.DeadlineExceeded
      case RetrievalError("unavailable",_,Some(UnavailableReason.CapacityExceeded)) => StorageFailureClass.UnitTooLarge
      case RetrievalError("unavailable",_,_) => StorageFailureClass.Unavailable
      // CAS/replay conflicts, invalid input, config, incomplete generation, or an unexplained stale token are faults,
      // not a writer-contention retry. Adapter StorageFailures (including unknown outcome) already speak our contract.
      case _ => StorageFailureClass.Fault
    }
    StorageFailure(kind,None,error)
  }

  private def attributes(subject: Subject): Vector[ProjectionAttribute] =
    SessionProjection.publishedAttributes(SessionProjection.Publication(subject.key.candidate,subject.revision,None,subject.metadata,Nil))
      .sorted(using ProjectionAttribute.ordering)

  private def mergePairs(fixedPairs: Iterator[ProjectionAttribute],generated: Iterator[String]): Iterator[ProjectionAttribute] = {
    val order=ProjectionAttribute.ordering
    val fixed=fixedPairs.buffered
    val tags=generated.map(SessionProjection.Keys.publishedTag.pair).buffered
    Iterator.unfold(()) { _ =>
      if(!fixed.hasNext && !tags.hasNext) None
      else {
        val p=if(!tags.hasNext || (fixed.hasNext && order.lteq(fixed.head,tags.head))) {
          val p=fixed.next()
          if(tags.hasNext && tags.head==p) tags.next()
          p
        } else tags.next()
        Some((p,()))
      }
    }
  }

  private def fixedAfter(metadata: Vector[ProjectionAttribute],after: Option[ProjectionAttribute]): Iterator[ProjectionAttribute] =
    metadata.iterator.filter(p => after.forall(ProjectionAttribute.ordering.lt(_,p)))
  private def tagAfter(after: Option[ProjectionAttribute]): Option[String] = after.filter(_.key==TagKey).map(_.value.value)

  private final case class PairOffer(at: Cursor,items: Vector[ProjectionAttribute],after: Tags,done: Boolean) {
    def advanced(page: Vector[ProjectionAttribute]): Cursor = {
      val seek=at.advance(page)
      if(page.size==items.size) seek.copy(tags=after) else seek
    }
  }

  /** A removed tag still advances the examined seek. Do not advance it past a partly emitted page:
    * the exclusive pair seek alone excludes the accepted prefix of that page. */
  private def offer(reader: PublicationPieces,plan: PublicationPieces.Plan,metadata: Vector[ProjectionAttribute],
    at: Cursor,limit: Int): PairOffer = {
    val tags=at.tags match {
      case Tags.Done => PublicationPieces.TagPage(Vector.empty,None)
      case Tags.Seek(examined) =>
        val after=List(examined,tagAfter(at.after)).flatten.maxOption(using TextOrder.codePoints)
        val page=reader.tags(plan,after,limit)
        Check(page.next.forall(t => after.forall(TextOrder.codePoints.lt(_,t))),"internal","candidate tag seek did not advance")
        page
    }
    val end=tags.next.map(SessionProjection.Keys.publishedTag.pair)
    val fixed=fixedAfter(metadata,at.after).takeWhile(p => end.forall(ProjectionAttribute.ordering.lteq(p,_)))
    val all=mergePairs(fixed,tags.tags.iterator)
    val items=all.take(limit).toVector
    val complete = !all.hasNext
    val next=if(complete) tags.next.fold(Tags.Done)(t => Tags.Seek(Some(t))) else at.tags
    PairOffer(at,items,next,complete && next==Tags.Done)
  }

  private def candidatePairs(candidate: Candidate,key: Key,metadata: Vector[ProjectionAttribute],from: Cursor,limit: Int): PairOffer = {
    def read(at: Cursor): PairOffer = candidate.page(key)(scope => offer(scope.reader,candidate.witness.read,metadata,at,limit))
    var offered=read(from)
    while(offered.items.isEmpty) {
      Check(!offered.done,"internal","empty description page before the declared count")
      offered=read(offered.advanced(Vector.empty))
    }
    offered
  }

  /** Every examined tag of a published generation survives. Do not fetch a second tag page while
    * merging the first; fixed pairs past its boundary must wait for the next seek too. */
  private def pairPage(reader: PublicationPieces,plan: PublicationPieces.Plan,metadata: Vector[ProjectionAttribute],
    after: Option[ProjectionAttribute],limit: Int): Vector[ProjectionAttribute] = {
    val tags=reader.tags(plan,tagAfter(after),limit)
    val end=tags.next.map(SessionProjection.Keys.publishedTag.pair)
    Check(tags.next.forall(tags.tags.lastOption.contains),"internal","published tag page did not return every examined key")
    val fixed=fixedAfter(metadata,after).takeWhile(p => end.forall(ProjectionAttribute.ordering.lteq(p,_)))
    mergePairs(fixed,tags.tags.iterator).take(limit).toVector
  }

  private def vector(piece: PublicationPieces.Piece,form: ManifestVectorForm,dimensions: Int): Option[List[Double]] = {
    import PublicationPieces.VectorBits.*
    piece.vector match {
      case Absent => return None
      case _: Piece => Check(form==ManifestVectorForm.Float32,"internal","publication vector differs from registered form")
      case _: Text => Check(form==ManifestVectorForm.Float16,"internal","publication vector differs from registered form")
    }
    val values=piece.vector.widened.map(_.toDouble).toList
    if(values.exists(x => !java.lang.Double.isFinite(x)) || !values.exists(_!=0.0)) None else {
      Check(values.size==dimensions,"internal","publication vector differs from registered dimensions")
      Some(values)
    }
  }

  private def foldPieces(start: StageProgress,page: Vector[PublicationPieces.Piece],form: ManifestVectorForm,dimensions: Int): Option[StageProgress] = {
    val it=page.iterator
    var content=start
    while(it.hasNext) {
      val p=it.next()
      val stored=vector(p,form,dimensions)
      if(stored.isEmpty) return None
      content=StageProgress.append(content,SessionProjection.pieceChunk(p.value.chunk),stored)
    }
    Some(content)
  }

  private final class PairFold(previous: Option[Attempt]) {
    private val digest=MessageDigest.getInstance("SHA-256")
    private var count=0
    private var saved=Start
    def append(pair: ProjectionAttribute,tags: Tags): Unit = {
      // Length-framed raw UTF-8 keeps concatenation unambiguous (raw pairs may contain separators).
      List(pair.key.value,pair.value.value).foreach { text =>
        val bytes=text.getBytes(UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array())
        digest.update(bytes)
      }
      count=Math.addExact(count,1)
      if(previous.exists(_.pairs==count)) saved=Cursor(count,Some(pair),tags)
    }
    def examined(at: Cursor): Unit = if(at.first==saved.first) saved=at
    def result(read: PublicationPieces.Plan,binding: Binding,life: Incarnation,head: Option[ManifestHead],
      form: ManifestVectorForm,content: StageProgress,carry: Option[ManifestPin]): (Plan,Cursor) = {
      val indexed=Indexed(life.copy(live=true),head,form,content.digest,count,HexFormat.of().formatHex(digest.digest()),carry)
      (Plan(read,binding.copy(indexed=Some(indexed)),None),saved)
    }
  }

  /** Each finite upper bound is also the next interval's lower bound. Inspect the lookahead before
    * advancing an exclusive seek: two equal upper bounds on opposite sides of a page must not be hidden. */
  private def proveMembership(read: PublicationPieces.Plan,lane: PublishedLane): Unit = {
    var after=Option.empty[Long]
    var more=true
    while(more) lane.read { reader =>
      reader.fillSegments(read,after,WorkingRows+1) match {
        case None => more=false // Memory's immutable slot vector already proved its count at the entrance.
        case Some(found) =>
          val (page,lookahead)=found.splitAt(WorkingRows)
          var end=after.getOrElse(0L)
          page.iterator.zipWithIndex.foreach { (segment,n) =>
            if(segment.from!=end) throw new PublicationPieces.NotDense
            segment.until match {
              case Some(hi) if hi>end && hi<=read.count => end=hi
              // The terminal open interval represents only the held rows; the entrance has also
              // checked, by bounded chunk seek in its origin, that it contains no row past the count.
              case None if n==page.size-1 && lookahead.isEmpty && end<=read.count => end=read.count.toLong
              case _ => throw new PublicationPieces.NotDense
            }
          }
          more=lookahead.nonEmpty
          if(more && lookahead.head.from!=end || !more && end!=read.count) throw new PublicationPieces.NotDense
          after=Some(end)
      }
    }
  }

  private def publishedPreflight(subject: Subject,read: PublicationPieces.Plan,binding: Binding,lane: PublishedLane,
    countLimit: Int,profile: RetrievalProfile,point: PiecesSwitch.IndexPoint,previous: Option[Attempt]): (Plan,Cursor) = {
    proveMembership(read,lane)
    val form=lane.read(_.vectorForm(read))
    val tooMany=read.count>countLimit
    var content=Option.when(!tooMany)(StageProgress.Empty)
    var first=0
    while(first<read.count) {
      val count=(read.count-first).min(WorkingRows)
      content=lane.read { reader =>
        val page=reader.pieces(read,first,count,PublicationPieces.Selection.Whole)
        checkFresh(page,first,count)
        // Even if count or an invalid vector rules out installation, check every page's density.
        content.flatMap(foldPieces(_,page,form,profile.space.dimensions))
      }
      first+=count
    }
    content match {
      case None => (Plan(read,binding,Some(if(tooMany) Reason.Count else Reason.Vector)),Start)
      case Some(progress) =>
        val fixed=attributes(subject)
        val fold=new PairFold(previous)
        var cursor=Start
        var more=true
        while(more) {
          val (next,examineMore)=lane.read { reader =>
            val page=pairPage(reader,read,fixed,cursor.after,WorkingRows)
            page.foreach(fold.append(_,cursor.tags))
            (cursor.advance(page),page.size==WorkingRows)
          }
          cursor=next
          more=examineMore
        }
        fold.result(read,binding,point.life,point.head,form,progress,None)
    }
  }

  private def candidatePreflight(claim: Claim,subject: Subject,lane: CandidateLane,countLimit: Int): ((Plan,Cursor),Candidate) = {
    val key=subject.key
    val source=key.session.toString
    val entrance=try lane.readCandidate { scope =>
      if(!scope.authorized()) PublicationPieces.stale()
      // Plan (including the readiness census on PostgreSQL) is built once. Other pages recheck its identity.
      val read=scope.reader.plan(PublicationPieces.candidate(claim))
      if(read.publication.generation!=key.candidate) PublicationPieces.stale()
      val binding=claimed(claim,read.basis,read.count,None)
      val latest=scope.latest(key)
      if(latest.exists(_.binding.origin==Origin.PublishedFill)) PublicationPieces.stale()
      val point=PiecesSwitch.point(scope.index,source)
      val parent=read.parent.map(p => Key(key.session,p.generation)).map(k => k -> scope.latest(k))
      val candidate=Candidate(lane,Witness(read,scope.profile,latest,parent,point))
      if(read.count>countLimit) Entrance(candidate,binding,Some(Reason.Count),None,None,false)
      else if(!matchesSpace(scope.catalog,scope.profile,binding.profile)) Entrance(candidate,binding,Some(Reason.Profile),None,None,false)
      else {
        val form=scope.reader.vectorForm(read)
        val saved=latest.filter(_.binding.copy(indexed=None)==binding).filter(_.state!=State.Abandoned).flatMap(_.binding.indexed)
        val heldCarry=saved.exists(_.carryParent.nonEmpty)
        if(heldCarry && saved.exists(i => i.incarnation!=point.life || i.carryParent!=point.head.map(_.pin))) PublicationPieces.stale()
        val live=point.life.copy(live=true)
        val proof=if(saved.exists(i => i.carryParent.isEmpty && i.incarnation==live && i.expected==point.head && i.form==form)) None
          else PiecesCarry.proven(scope,key,read,point.life,point.head,subject.owner,form)
        if(saved.flatMap(_.carryParent).exists(p => !proof.exists(_.pin==p))) PublicationPieces.stale()
        Entrance(candidate,binding,None,Some(form),proof,heldCarry)
      }
    } catch {
      case e: PiecesCarry.ProofRefusal =>
        // Classify a refused status against a fresh snapshot after the refused scope has closed.
        val changed=observeRefusal(e) {
          lane.readCandidate { scope =>
            if(!scope.authorized()) PublicationPieces.stale()
            scope.index.incarnation(e.source)!=e.life || !scope.index.manifestHead(e.source).exists(_.pin==e.pin)
          }
        }
        if(changed) PublicationPieces.stale()
        throw e.error
    }
    val candidate=entrance.candidate
    val held=candidate.witness
    val read=held.read
    val binding=entrance.binding
    def skip(reason: Reason): (Plan,Cursor) = (Plan(read,binding,Some(reason)),Start)
    val prepared=entrance.skip.fold {
      val form=entrance.form.get
      val (progress,proof)=try (candidateContent(entrance,entrance.parent),entrance.parent) catch {
        // A singleton capacity refusal is not corruption. Only a new, unstarted carry may fall back.
        case _: Whole => (candidateContent(entrance,None),None)
      }
      progress.fold(skip(Reason.Vector)) { content =>
        val metadata=attributes(subject)
        val fold=new PairFold(held.latest)
        var cursor=Start
        var more=true
        while(more) {
          val offered=candidate.page(key)(scope => offer(scope.reader,read,metadata,cursor,WorkingRows))
          offered.items.foreach(fold.append(_,cursor.tags))
          cursor=offered.advanced(offered.items)
          fold.examined(cursor)
          more = !offered.done
        }
        fold.result(read,binding,held.point.life,held.point.head,form,content,proof.map(_.pin))
      }
    }(skip)
    (prepared,candidate)
  }

  private def candidateContent(entrance: Entrance,carry: Option[PiecesCarry.Proven]): Option[StageProgress] = {
    val candidate=entrance.candidate
    val read=candidate.witness.read
    val form=entrance.form.get
    val key=Key(read.target.session,read.publication.generation)
    var readLimit=WorkingRows
    var content=StageProgress.Empty
    var parentContent=StageProgress.Empty
    def foldParent(until: Int,inherit: Boolean): Unit = while(parentContent.next<until) {
      val first=parentContent.next
      val slots=(until-first).min(readLimit)
      try {
        val page=candidate.page(key) { scope =>
          try PiecesCarry.sample(scope.index,key.session.toString,carry.get.pin,first,slots) catch {
            case error: RetrievalError if isCapacity(error) => throw SampleCapacity(error)
          }
        }
        page.foreach { p =>
          parentContent=StageProgress.combine(parentContent,p.digest)
          if(inherit) content=StageProgress.combine(content,p.digest)
        }
      } catch {
        // Reduce only after the refused snapshot has left; retain every prior digest and all witnesses.
        case failed: SampleCapacity =>
          requireClean(failed)
          if(slots>1) readLimit=slots/2
          else if(!entrance.heldCarry) throw new Whole
          else throw failed.error
      }
    }
    var invalid=false
    while(content.next<read.count && !invalid) {
      val range=PiecesCarry.range(read,content.next,carry.map(_.pin))
      if(range.kind==PublicationPieces.RangeKind.Inherited) {
        foldParent(range.first,false)
        foldParent(range.end,true)
      } else {
        val first=content.next
        val count=range.count.min(WorkingRows)
        val selection=if(carry.nonEmpty) PublicationPieces.Selection.Fresh else PublicationPieces.Selection.Whole
        val page=candidate.page(key)(scope => scope.reader.pieces(read,first,count,selection))
        checkFresh(page,first,count)
        foldPieces(content,page,form,candidate.witness.profile.space.dimensions) match {
          case None => invalid=true
          case Some(progress) => content=progress
        }
      }
    }
    carry.foreach { p =>
      // The child's own digests cannot prove bytes in overwritten or omitted slots. Verify the whole parent.
      foldParent(p.progress.next,false)
      if(parentContent!=p.progress) throw RetrievalError("incomplete-generation","installed parent content differs from its receipt")
    }
    Option.unless(invalid)(content)
  }

  private def bounded[A](it: Iterator[A],limit: Int,bytes: Long,allowIndivisible: Boolean)(charge: A => Long): (Vector[A],Long) = {
    val page=it.buffered
    val items=Vector.newBuilder[A]
    var size=0
    var weight=0L
    var room=true
    while(size<limit && page.hasNext && room) {
      val next=charge(page.head)
      if((size>0 || !allowIndivisible) && weight+next>bytes) room=false
      else { items+=page.next(); size+=1; weight+=next }
    }
    (items.result(),weight)
  }
  private def checkFresh(pieces: Vector[PublicationPieces.Piece],first: Int,count: Int): Unit =
    Check(pieces.size==count && pieces.iterator.zipWithIndex.forall((p,n) => p.slot==first+n),
      "internal","incomplete publication pieces page")

  private def isCapacity(error: RetrievalError): Boolean =
    error.code=="unavailable" && error.reason.contains(UnavailableReason.CapacityExceeded)

  private def capacity[A](binding: Binding,page: Page,n: Int)(work: => A): A = try work catch {
    case error: RetrievalError if isCapacity(error) =>
      throw Capacity(binding,page,n,error)
  }

  private def refusal(plan: Plan,refused: Option[Binding]): Option[Reason] =
    plan.skip.orElse(Option.when(refused.contains(plan.binding))(Reason.Piece))

  private def resumable(subject: Subject,plan: Plan,previous: Option[Attempt],refused: Option[Binding]): Option[Attempt] = {
    val proved=plan.skip.orElse(Option.when(plan.binding.indexed.nonEmpty)(Reason.Piece))
    previous.filter(p => p.binding==plan.binding && p.state!=State.Abandoned &&
      (!subject.fill || p.state!=State.NotIndexable || p.reason==proved)).filterNot { p =>
      // A late singleton refusal gets its own omission row. Leave the prior draft named for bounded
      // collection or exact same-version replacement; neither its token nor its progress is an omission.
      subject.fill && p.state==State.Preparing && refusal(plan,refused).nonEmpty && p.description.nonEmpty
    }
  }

  private def resumeCursor(subject: Subject,seek: Cursor,pairs: Int): Cursor = {
    val cursor=if(pairs==seek.first) seek else if(pairs==0) Start
      else if(subject.fill) PublicationPieces.stale() // Another fill advanced while our bounded preflight was reading.
      else throw DomainError("internal","incomplete publication pair checkpoint")
    Check(cursor.first==0 || cursor.after.nonEmpty,"internal","incomplete publication pair checkpoint")
    cursor
  }

  private def step(scope: Scope,subject: Subject,metadata: Vector[ProjectionAttribute],plan: Plan,seek: Cursor,pairLimit: Int,
    leafLimit: Int,carryLimit: Int,refused: Option[Binding],witness: Option[Witness],offeredPairs: Option[PairOffer]): Continued = {
    val key=subject.key
    witness.foreach(_.requirePlan(scope.reader,scope.profile,scope.authorized))
    val previous=scope.journal.latest(key)
    witness.foreach(_.requireJournal(previous,scope.journal.latest))
    if(previous.exists(a => (a.binding.origin==Origin.PublishedFill)!=subject.fill || (subject.fill && a.receipt.nonEmpty)))
      PublicationPieces.stale()
    val source=key.session.toString
    val carry=plan.binding.indexed.flatMap(_.carryParent)
    var point=witness.map(_.point)
    var lost=false
    def live(): Unit = {
      try {
        if(!scope.authorized()) PublicationPieces.stale()
        scope.reader.recheck(plan.read)
      } catch { case e: DomainError if e.code=="stale-publication" => lost=true; throw e }
    }
    def requirePoint(): Unit = for(w <- witness; expected <- point) {
      try w.requirePoint(scope.index,expected)
      catch { case e: DomainError if e.code=="stale-publication" => lost=true; throw e }
    }
    live()
    requirePoint()
    val proved=plan.skip.orElse(Option.when(plan.binding.indexed.nonEmpty)(Reason.Piece))
    val rejected=refusal(plan,refused)
    val resume=resumable(subject,plan,previous,refused)
    var attempt=resume.getOrElse {
      if(scope.journal.openCount(key)>=AttemptsPerCandidate) throw StorageFailure(StorageFailureClass.UnitTooLarge,None,
        DomainError("internal","publication preparation history is full"))
      if(subject.fill) scope.journal.beforeNewFill(key)
      pending(key,previous.fold(1)(a => Math.addExact(a.number,1)),plan.binding)
    }
    def probe: Option[ManifestAuthority] = try { live(); requirePoint(); Some(attempt.authority) }
      catch { case e: DomainError if e.code=="stale-publication" => None }
    if(attempt.state==State.NotIndexable) {
      // A singleton capacity refusal is durable for the exact indexed binding; the other reasons must
      // agree with this preflight, not merely share its absent index binding.
      Check(proved.nonEmpty && attempt.reason==proved,"internal","stored pieces refusal contradicts preflight")
    }
    var cursor=resumeCursor(subject,seek,attempt.pairs)
    var retired=Option.empty[Attempt]
    if(attempt.state==State.Preparing) {
      val before=plan.binding.indexed.map { indexed =>
        val found=scope.index.incarnation(source)
        if(scope.index.manifestHead(source)!=indexed.expected ||
          (found!=indexed.incarnation && (found.live || found.epoch!=indexed.incarnation.epoch))) PublicationPieces.stale()
        found
      }
      rejected match {
        case Some(reason) => attempt=attempt.notIndexable(reason)
        case None =>
          val indexed=plan.binding.indexed.get
          val expected=StageProgress(plan.binding.count,indexed.digest)
          val version=attempt.version.get
          val incarnation=before.get
          try {
            if(attempt.description.isEmpty) {
              if(!incarnation.live) {
                val created=scope.index.createIncarnation(source,incarnation)(probe.nonEmpty)
                Check(created==indexed.incarnation,"internal","unexpected pieces index incarnation")
                point=point.map(_.copy(life=created))
              }
              val target=DescriptionTarget.Install(version,indexed.expected,Set(subject.owner))
              live()
              val token=scope.index.beginDescription(DescriptionSpec(source,indexed.incarnation,target,attempt.request,Header,indexed.pairCount))
              live()
              attempt=attempt.copy(description=Some(token))
            }
            var rows=WorkingRows
            var bytes=WorkingBytes
            var room=true
            while(attempt.pairs<indexed.pairCount && rows>0 && bytes>0 && room) {
              val limit=pairLimit.min(rows)
              val offered=if(subject.fill) pairPage(scope.reader,plan.read,metadata,cursor.after,limit).iterator
                else offeredPairs.getOrElse(throw DomainError("internal","missing candidate description page")).items.iterator
              val (page,charge)=bounded(offered,limit,bytes,rows==WorkingRows)(p =>
                PairEnvelope+p.key.value.length+p.value.value.getBytes(UTF_8).length)
              if(page.isEmpty) {
                Check(rows<WorkingRows,"internal","empty description page before the declared count")
                room=false
              } else {
                Check(attempt.pairs+page.size<=indexed.pairCount,"internal","incomplete publication description pairs")
                live()
                val end=capacity(plan.binding,Page.Pairs,page.size)(scope.index.appendDescription(attempt.description.get,attempt.pairs,page))
                live()
                cursor=offeredPairs.fold(cursor.advance(page))(_.advanced(page))
                Check(end==cursor.first,"internal","unexpected publication description progress")
                attempt=attempt.copy(pairs=end)
                rows-=page.size; bytes-=charge
                if(subject.fill || attempt.pairs<indexed.pairCount) room=false
              }
            }
            if(attempt.pairs==indexed.pairCount) {
              if(attempt.stage.isEmpty) {
                val replaces=scope.journal.replacement(key,subject.fill,version,indexed.incarnation)
                val spec=StageSpec(source,indexed.incarnation,version,indexed.expected,attempt.authority,LexicalRule.id,
                  ManifestMode.Vectors(scope.profile,indexed.form),expected.next,attempt.description.get,Set(subject.owner),Some(subject.owner),indexed.carryParent,expected.digest,replaces.flatMap(_.stage))
                attempt=attempt.copy(stage=Some(scope.index.beginStage(spec)(probe)))
                // The port retired the predecessor AND its assigned description. Drop only that confirmed
                // predecessor, atomically with the new reference; unrelated versions and drafts stay named.
                retired=replaces
              } else {
                val status=scope.index.stageStatus(attempt.stage.get)
                Check(status.installed.isEmpty && status.appended==attempt.appended && status.verification.fold(0)(_.checked)==attempt.checked &&
                  !status.verification.exists(_.sealedVersion),"internal","pieces index and journal checkpoints disagree")
              }
              val token=attempt.stage.get
              val unitStart=attempt.appended.next
              while(attempt.appended.next<expected.next && rows>0 && bytes>0 && room) {
                val before=attempt.appended.next
                val range=PiecesCarry.range(plan.read,before,carry)
                if(range.kind==PublicationPieces.RangeKind.Inherited) {
                  if(rows==WorkingRows) {
                    val slots=range.count.min(carryLimit)
                    val appended=capacity(plan.binding,Page.Carry,slots)(scope.index.stagePart(token,StagePart.Carried(before,slots,before))(probe))
                    Check(appended.next==before+slots,"internal","unexpected carried pieces progress")
                    attempt=attempt.copy(appended=appended)
                  }
                  room=false // Never budget a carried slice as an empty fresh leaf.
                } else {
                  val count=range.count.min(leafLimit).min(rows)
                  val selection=if(carry.nonEmpty) PublicationPieces.Selection.Fresh else PublicationPieces.Selection.Whole
                  val offered=scope.reader.pieces(plan.read,before,count,selection)
                  checkFresh(offered,before,count)
                  val (page,charge)=bounded(offered.iterator,rows,bytes,rows==WorkingRows)(p => PieceEnvelope+LexicalExpansion*p.encodedBytes+
                    ComponentCharge*scope.profile.space.dimensions)
                  if(page.isEmpty) room=false else {
                    val chunks=page.map(p => SessionProjection.pieceChunk(p.value.chunk))
                    val vectors=page.map(p => vector(p,indexed.form,scope.profile.space.dimensions))
                    if(vectors.exists(_.isEmpty)) PublicationPieces.stale()
                    val appended=capacity(plan.binding,Page.Leaf,page.size)(scope.index.stagePart(token,StagePart.Chunks(before,chunks,vectors))(probe))
                    Check(appended.next==before+page.size,"internal","unexpected publication leaf progress")
                    attempt=attempt.copy(appended=appended)
                    rows-=page.size; bytes-=charge
                    if(subject.fill) room=false
                  }
                }
              }
              if(attempt.appended.next==expected.next && (carry.isEmpty || unitStart==expected.next)) {
                Check(attempt.appended==expected,"internal","prepared pieces differ from publication preflight")
                // T4 admits one bounded verification page per unit, regardless of unused append budget.
                val seal=scope.index.sealStage(token,expected,attempt.checked)(probe)
                Check(seal.checked>attempt.checked || (seal.sealedVersion && seal.checked==attempt.checked),"internal","unexpected publication seal progress")
                if(seal.sealedVersion) Check(scope.index.stageStatus(token)==StageStatus(expected,Some(seal),None),
                  "internal","sealed pieces index and journal checkpoints disagree")
                attempt=attempt.copy(checked=seal.checked,state=if(seal.sealedVersion) State.Sealed else State.Preparing)
              }
            }
          } catch {
            case error: RetrievalError if error.code=="stale-claim" && lost => requireClean(error); PublicationPieces.stale()
            case error: RetrievalError if !subject.fill && Set("conflict","stale-claim")(error.code) =>
              throw WriteRefusal(plan,incarnation,error)
          }
      }
    } else if(attempt.state==State.Sealed) {
      val indexed=plan.binding.indexed.get
      if(scope.index.incarnation(source)!=indexed.incarnation || scope.index.manifestHead(source)!=indexed.expected) PublicationPieces.stale()
      val status=scope.index.stageStatus(attempt.stage.get)
      Check(attempt.appended==StageProgress(plan.binding.count,indexed.digest) &&
        status==StageStatus(attempt.appended,Some(SealProgress(attempt.checked,true)),None),
        "internal","sealed pieces index and journal checkpoints disagree")
    }
    requirePoint()
    witness.foreach(_.requireJournal(scope.journal.latest(key),scope.journal.latest))
    if(!resume.contains(attempt)) scope.journal.record(attempt,retired)
    live()
    requirePoint()
    Continued(cursor,attempt,Option.when(attempt.state!=State.Preparing) {
      val indexPoint=Option.when(subject.fill)(PiecesSwitch.point(scope.index,source))
      Prepared(attempt,indexPoint)
    })
  }
}
