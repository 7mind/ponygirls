package chronicle

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{HexFormat, UUID}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** Prepare before (not during) the legacy switch. Each loop owns exactly one publication/index/journal transaction.
  * Only plan and proof identities, a scalar pair seek and adapter-independent bounds cross a unit boundary. */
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
  private final case class Cursor(first: Int,after: Option[ProjectionAttribute]) {
    def advance(page: Vector[ProjectionAttribute]): Cursor = Cursor(first+page.size,page.lastOption.orElse(after))
  }
  private val Start=Cursor(0,None)
  final case class Prepared(attempt: Attempt,indexPoint: Option[PiecesSwitch.IndexPoint])
  private final case class Continued(plan: Plan,cursor: Cursor,terminal: Option[Prepared])
  private enum Page { case Pairs, Leaf, Carry }
  private final case class Entrance(binding: Binding,life: Incarnation,head: Option[ManifestHead],parent: Option[ManifestPin])
  private final case class ReadCapacity(at: Entrance,slots: Int,error: RetrievalError) extends RuntimeException(error)
  private final case class Capacity(binding: Binding,page: Page,rows: Int,error: RetrievalError) extends RuntimeException(error)
  private final case class WriteRefusal(plan: Plan,before: Incarnation,error: RetrievalError) extends RuntimeException(error)

  private final case class Subject(key: Key,owner: String,metadata: api.Metadata,revision: Int,
    read: Scope => PublicationPieces.Plan,bind: PublicationPieces.Plan => Binding,fill: Boolean)

  def prepare(claim: Claim,candidate: UUID,lane: Lane,countLimit: Int): Option[Attempt] = {
    val key=Key(claim.sessionId,candidate)
    val subject=Subject(key,claim.owner,claim.snapshot.metadata,claim.revision,_.reader.plan(PublicationPieces.candidate(claim)),
      read => claimed(claim,read.basis,read.count,None),false)
    try Some(prepare(subject,lane,countLimit,None).attempt) catch {
      case error: DomainError if error.code=="stale-publication" => lane.requireStaging(); None
      case error: RetrievalError => throw storageFailure(error)
    }
  }

  def preparePublished(read: PublicationPieces.Plan,metadata: api.Metadata,binding: Binding,lane: PublishedLane,
    countLimit: Int,profile: RetrievalProfile,point: PiecesSwitch.IndexPoint,previous: Option[Attempt]): Option[Prepared] = {
    val key=Key(read.target.session,read.publication.generation)
    Check(binding.origin==Origin.PublishedFill && binding.basis==read.basis && binding.count==read.count && binding.indexed.isEmpty,
      "internal","invalid published pieces preparation binding")
    val subject=Subject(key,binding.owner,metadata,binding.revision,_ => read,_ => binding,true)
    val preflight=try Some(publishedPreflight(subject,read,binding,lane,countLimit,profile,point,previous)) catch {
      case _: PublicationPieces.NotDense => None
    }
    preflight.map(initial => prepare(subject,lane,countLimit,Some(initial)))
  }

  private def prepare(subject: Subject,lane: Lane,countLimit: Int,initial: Option[(Plan,Cursor)]): Prepared = {
    var current=Option.empty[Continued]
    var pairLimit=WorkingRows
    var leafLimit=WorkingRows
    val carrySlots=lane.carrySlots
    Check(carrySlots>0 && carrySlots<=PiecesCarry.WorkingSlots,"internal","invalid carried append working bound")
    var carryLimit=carrySlots
    var readRetry=Option.empty[ReadCapacity]
    var writeRetry=Option.empty[Binding]
    var refused=Option.empty[Binding]
    while(!current.exists(_.terminal.nonEmpty)) {
      try current=Some(lane.unit { scope => step(scope,subject,current,pairLimit,leafLimit,carryLimit,readRetry,writeRetry,refused,countLimit,initial) })
      catch {
        // A joint refusal dooms that entire unit. Never retry a page in the failed scope.
        case e: ReadCapacity => readRetry=Some(e)
        case e: PiecesCarry.ProofRefusal =>
          // A refused status dooms its joint scope. Observe the pin again only after that scope rolls back.
          val changed=lane.unit { scope =>
            if(!scope.authorized()) PublicationPieces.stale()
            scope.index.incarnation(e.source)!=e.life || !scope.index.manifestHead(e.source).exists(_.pin==e.pin)
          }
          if(changed) PublicationPieces.stale()
          throw e.error
        case failed: WriteRefusal =>
          // The refused write poisoned its joined scope. Only an observed movement of the point it used
          // explains a CAS refusal; a conflict at the unchanged point still means a broken stage or request.
          val changed=lane.unit { scope =>
            if(!scope.authorized()) PublicationPieces.stale()
            scope.reader.recheck(failed.plan.read)
            val source=subject.key.session.toString
            val indexed=failed.plan.binding.indexed.get
            val at=PiecesSwitch.point(scope.index,source)
            at.head!=indexed.expected || (at.life!=indexed.incarnation && at.life!=failed.before)
          }
          if(changed) throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,failed.error)
          throw failed.error
        case Capacity(binding,page,rows,error) =>
          if(current.isEmpty && binding.indexed.exists(_.carryParent.nonEmpty)) writeRetry=Some(binding)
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

  /** The reader's continuation, not a survivor, advances the underlying tag scan. */
  private def pairs(reader: PublicationPieces,plan: PublicationPieces.Plan,metadata: Vector[ProjectionAttribute],
    after: Option[ProjectionAttribute]): Iterator[ProjectionAttribute] = {
    val tags=Iterator.unfold(Option(tagAfter(after))) { next =>
      next.map { cursor =>
        val page=reader.tags(plan,cursor,WorkingRows)
        (page.tags,page.next.map(Some(_)))
      }
    }.flatten
    mergePairs(fixedAfter(metadata,after),tags)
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
    def append(pair: ProjectionAttribute): Unit = {
      // Length-framed raw UTF-8 keeps concatenation unambiguous (raw pairs may contain separators).
      List(pair.key.value,pair.value.value).foreach { text =>
        val bytes=text.getBytes(UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array())
        digest.update(bytes)
      }
      count=Math.addExact(count,1)
      if(previous.exists(_.pairs==count)) saved=Cursor(count,Some(pair))
    }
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
            page.foreach(fold.append)
            (cursor.advance(page),page.size==WorkingRows)
          }
          cursor=next
          more=examineMore
        }
        fold.result(read,binding,point.life,point.head,form,progress,None)
    }
  }

  private def preflight(scope: Scope,subject: Subject,metadata: Vector[ProjectionAttribute],previous: Option[Attempt],retry: Option[ReadCapacity],writeRetry: Option[Binding],countLimit: Int): (Plan,Cursor) = {
    val key=subject.key
    val read=subject.read(scope)
    if(read.publication.generation!=key.candidate) PublicationPieces.stale()
    val binding=subject.bind(read)
    if(retry.exists(_.at.binding!=binding) || writeRetry.exists(_.copy(indexed=None)!=binding)) PublicationPieces.stale()
    def skip(reason: Reason)=(Plan(read,binding,Some(reason)),Start)
    if(read.count>countLimit) skip(Reason.Count)
    else if(!scope.matchesSpace(binding.profile)) skip(Reason.Profile)
    else {
      val form=scope.reader.vectorForm(read)
      val source=key.session.toString
      val before=scope.index.incarnation(source)
      val live=before.copy(live=true)
      val expected=scope.index.manifestHead(source)
      val same=previous.filter(_.binding.copy(indexed=None)==binding).filter(_.state!=State.Abandoned)
      val saved=same.flatMap(_.binding.indexed)
      val retained=writeRetry.flatMap(_.indexed)
      // A fresh call can rebind a metadata-only CAS change at the same installed parent. A retry in this
      // call, even when its first unit rolled back, still belongs to the exact entrance that refused.
      if(saved.exists(i => i.carryParent.nonEmpty && (i.incarnation!=before || i.carryParent!=expected.map(_.pin))) ||
        retained.exists(i => i.incarnation!=before || i.expected!=expected || i.form!=form)) PublicationPieces.stale()
      val parent=if(saved.exists(i => i.carryParent.isEmpty && i.incarnation==live && i.expected==expected && i.form==form)) None
        else PiecesCarry.proven(scope,key,read,before,expected,subject.owner,form)
      val pin=parent.map(_.pin)
      if(saved.flatMap(_.carryParent).exists(p => !pin.contains(p)) || retained.exists(_.carryParent!=pin)) PublicationPieces.stale()
      val entrance=Entrance(binding,before,expected,pin)
      if(retry.exists(_.at!=entrance)) PublicationPieces.stale()
      val readLimit=retry.fold(WorkingRows)(_.slots/2)
      val carry=parent.filter(_ => readLimit>0)
      val samples=carry.map { proved =>
        Iterator.unfold(0) { first => Option.when(first<proved.progress.next) {
          val slots=(proved.progress.next-first).min(readLimit)
          val page=try PiecesCarry.sample(scope.index,source,proved.pin,first,slots) catch {
            case error: RetrievalError if isCapacity(error) &&
              (slots>1 || (retained.isEmpty && !saved.exists(_.carryParent.nonEmpty))) =>
              throw ReadCapacity(entrance,slots,error)
          }
          (page,first+slots)
        }}.flatten
      }
      var content=StageProgress.Empty
      var parentContent=StageProgress.Empty
      def foldParent(until: Int,inherit: Boolean): Unit = {
        val pieces=samples.get
        while(parentContent.next<until) {
          val piece=pieces.next()
          parentContent=StageProgress.combine(parentContent,piece.digest)
          if(inherit) content=StageProgress.combine(content,piece.digest)
        }
      }
      var invalid=false
      while(content.next<read.count && !invalid) {
        val range=PiecesCarry.range(read,content.next,carry.map(_.pin))
        if(range.kind==PublicationPieces.RangeKind.Inherited) {
          foldParent(range.first,false)
          foldParent(range.end,true)
        } else {
          val count=range.count.min(WorkingRows)
          val selection=if(carry.nonEmpty) PublicationPieces.Selection.Fresh else PublicationPieces.Selection.Whole
          val page=scope.reader.pieces(read,content.next,count,selection)
          checkFresh(page,content.next,count)
          foldPieces(content,page,form,scope.profile.space.dimensions) match {
            case None => invalid=true
            case Some(progress) => content=progress
          }
        }
      }
      carry.foreach { p =>
        // Append and seal would hash the same stored bytes into the child's own summaries: only the parent's
        // committed digest says what its stored content was sealed as.
        foldParent(p.progress.next,false)
        if(parentContent!=p.progress) throw RetrievalError("incomplete-generation","installed parent content differs from its receipt")
      }
      if(invalid) skip(Reason.Vector) else {
        val fold=new PairFold(previous)
        pairs(scope.reader,read,metadata,None).foreach(fold.append)
        fold.result(read,binding,live,expected,form,content,carry.map(_.pin))
      }
    }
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

  private def step(scope: Scope,subject: Subject,current: Option[Continued],pairLimit: Int,leafLimit: Int,carryLimit: Int,readRetry: Option[ReadCapacity],writeRetry: Option[Binding],refused: Option[Binding],countLimit: Int,initial: Option[(Plan,Cursor)]): Continued = {
    val key=subject.key
    val metadata=attributes(subject)
    val previous=scope.journal.latest(key)
    def authorized(): Unit = if(!scope.authorized()) PublicationPieces.stale()
    authorized()
    if(previous.exists(a => (a.binding.origin==Origin.PublishedFill)!=subject.fill || (subject.fill && a.receipt.nonEmpty)))
      PublicationPieces.stale()
    if(subject.fill) scope.reader.recheck(subject.read(scope))
    val (plan,seek)=current.fold(initial.getOrElse(preflight(scope,subject,metadata,previous,readRetry,writeRetry,countLimit)))(p => (p.plan,p.cursor))
    val source=key.session.toString
    val carry=plan.binding.indexed.flatMap(_.carryParent)
    var lost=false
    def live(): Unit = {
      try { authorized(); scope.reader.recheck(plan.read) }
      catch { case e: DomainError if e.code=="stale-publication" => lost=true; throw e }
    }
    def requireParent(): Unit = plan.binding.indexed.filter(_.carryParent.nonEmpty).foreach { i =>
      if(scope.index.manifestHead(source)!=i.expected || scope.index.incarnation(source)!=i.incarnation) {
        lost=true
        PublicationPieces.stale()
      }
    }
    live()
    val proved=plan.skip.orElse(Option.when(plan.binding.indexed.nonEmpty)(Reason.Piece))
    val refusal=plan.skip.orElse(Option.when(refused.contains(plan.binding))(Reason.Piece))
    val resume=previous.filter(p => p.binding==plan.binding && p.state!=State.Abandoned &&
      (!subject.fill || p.state!=State.NotIndexable || p.reason==proved)).filterNot { p =>
      // A late singleton refusal gets its own omission row. Leave the prior draft named for bounded
      // collection or exact same-version replacement; neither its token nor its progress is an omission.
      subject.fill && p.state==State.Preparing && refusal.nonEmpty && p.description.nonEmpty
    }
    var attempt=resume.getOrElse {
      if(scope.journal.openCount(key)>=AttemptsPerCandidate) throw StorageFailure(StorageFailureClass.UnitTooLarge,None,
        DomainError("internal","publication preparation history is full"))
      if(subject.fill) scope.journal.beforeNewFill(key)
      pending(key,previous.fold(1)(a => Math.addExact(a.number,1)),plan.binding)
    }
    def probe: Option[ManifestAuthority] = try { live(); requireParent(); Some(attempt.authority) }
      catch { case e: DomainError if e.code=="stale-publication" => None }
    if(attempt.state==State.NotIndexable) {
      // A singleton capacity refusal is durable for the exact indexed binding; the other reasons must
      // agree with this preflight, not merely share its absent index binding.
      Check(proved.nonEmpty && attempt.reason==proved,"internal","stored pieces refusal contradicts preflight")
    }
    var cursor=if(attempt.pairs==seek.first) seek else if(attempt.pairs==0) Start
      else if(subject.fill) PublicationPieces.stale() // Another fill advanced while our bounded preflight was reading.
      else Cursor(attempt.pairs,pairs(scope.reader,plan.read,metadata,None).drop(attempt.pairs-1).nextOption())
    Check(cursor.first==0 || cursor.after.nonEmpty,"internal","incomplete publication pair checkpoint")
    var retired=Option.empty[Attempt]
    if(attempt.state==State.Preparing) {
      val before=plan.binding.indexed.map { indexed =>
        val found=scope.index.incarnation(source)
        if(scope.index.manifestHead(source)!=indexed.expected ||
          (found!=indexed.incarnation && (found.live || found.epoch!=indexed.incarnation.epoch))) PublicationPieces.stale()
        found
      }
      refusal match {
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
                else pairs(scope.reader,plan.read,metadata,cursor.after)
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
                cursor=cursor.advance(page)
                Check(end==cursor.first,"internal","unexpected publication description progress")
                attempt=attempt.copy(pairs=end)
                rows-=page.size; bytes-=charge
                if(subject.fill) room=false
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
                Check((seal.checked>attempt.checked || seal.sealedVersion) && seal.checked<=expected.next &&
                  (!seal.sealedVersion || seal.checked==expected.next),"internal","unexpected publication seal progress")
                attempt=attempt.copy(checked=seal.checked,state=if(seal.sealedVersion) State.Sealed else State.Preparing)
              }
            }
          } catch {
            case error: RetrievalError if error.code=="stale-claim" && lost => PublicationPieces.stale()
            case error: RetrievalError if !subject.fill && Set("conflict","stale-claim")(error.code) =>
              throw WriteRefusal(plan,incarnation,error)
          }
      }
    } else if(attempt.state==State.Sealed) {
      val indexed=plan.binding.indexed.get
      if(scope.index.incarnation(source)!=indexed.incarnation || scope.index.manifestHead(source)!=indexed.expected) PublicationPieces.stale()
      val status=scope.index.stageStatus(attempt.stage.get)
      Check(status.installed.isEmpty && status.appended==attempt.appended && status.verification.contains(SealProgress(attempt.checked,true)),
        "internal","sealed pieces index and journal checkpoints disagree")
    }
    requireParent()
    if(!resume.contains(attempt)) scope.journal.record(attempt,retired)
    live()
    Continued(plan,cursor,Option.when(attempt.state!=State.Preparing) {
      val indexPoint=Option.when(subject.fill)(PiecesSwitch.point(scope.index,source))
      Prepared(attempt,indexPoint)
    })
  }
}
