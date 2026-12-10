package ponygirls.retrieval

import java.time.Instant
import ponygirls.retrieval.lexical.{LexDoc,LexicalRule}
import scala.collection.immutable.{TreeMap,TreeSet}

private[retrieval] object MemoryManifest {
  val MaxPage = 1024
  private def check(ok: Boolean,code: String,message: String): Unit = RetrievalChecks(ok,code,message)
  private def key(s: String): Unit = check(RetrievalChecks.nonemptyKey(s),"invalid","invalid manifest identity")
  private def capacity(n: Int): Unit = if(n>MaxPage) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
  private def checkPin(pin: ManifestPin): Unit = { key(pin.id); key(pin.version) }
  private def checkHead(head: ManifestHead): Unit = { checkPin(head.pin); key(head.metadataRevision) }
  private def checkToken(namespace: String,token: StageToken): Unit = {
    check(token.namespace==namespace,"invalid","manifest token names a different namespace")
    key(token.id); key(token.source); key(token.version)
    check(token.incarnation.live && token.incarnation.epoch>=0,"invalid","manifest token must name a live incarnation")
  }
  private val sourceOrder: Ordering[String] = (a,b) => AttributeValue.byteOrder.compare(AttributeValue(a),AttributeValue(b))
  private val tokenOrder: Ordering[StageToken] = Ordering.by(_.id)

  final case class Piece(chunk: InputChunk,doc: LexDoc,vector: Option[List[Double]])
  final case class Origin(stage: StageToken,first: Int)
  final case class Part(pieces: Vector[Piece],references: Int)
  final case class Range(first: Int,count: Int,origin: Origin,offset: Int,digest: StageProgress)
  final case class Append(part: StagePart,progress: StageProgress)
  final case class Verification(progress: StageProgress,ids: Set[String],previous: Int,sealedVersion: Boolean)
  final case class Stage(token: StageToken,spec: StageSpec,policy: Map[String,Long],progress: StageProgress,
    ranges: TreeMap[Int,Range],appends: Map[Int,Append],verified: Option[Verification],retired: Boolean,
    parent: Option[StageToken],pins: Int)
  final case class SourceLife(fence: Incarnation,versions: Set[String])
  final case class Installed(record: ManifestRecord,stage: StageToken)
  final case class Subject(source: String,incarnation: Incarnation)
  enum Work {
    case Detach(subject: Subject)
    case Reclaim(token: StageToken)
  }
  final case class State(lives: Map[String,SourceLife],heads: TreeMap[String,Installed],stages: Map[StageToken,Stage],
    byVersion: Map[(Subject,String),StageToken],subjects: Map[Subject,TreeSet[StageToken]],parts: Map[Origin,Part],
    work: TreeMap[Long,Work],tail: Long,collected: ManifestCollection) {
    def fence(id: String): Incarnation = lives.get(id).fold(Incarnation.Initial)(_.fence)
    def head(id: String): Option[ManifestHead] = heads.get(id).map(_.record.head)
    def status(namespace: String,token: StageToken): StageStatus = {
      checkToken(namespace,token)
      val held=stages.get(token).filter(s => !s.retired && token.incarnation.live && token.incarnation==fence(token.source))
        .getOrElse(throw RetrievalError("stale-claim","manifest stage no longer current"))
      StageStatus(held.progress,held.verified.map(v => SealProgress(v.progress.next,v.sealedVersion)),
        heads.get(token.source).filter(_.stage==token).map(_.record.head.pin))
    }
    def pieces(r: Range): Iterator[Piece] = parts(r.origin).pieces.iterator.slice(r.offset,r.offset+r.count)
    def pieces(installed: Installed): Iterator[Piece] = stages(installed.stage).ranges.valuesIterator.flatMap(pieces)
    def records(after: Option[String],limit: Int): List[ManifestRecord] = {
      after.foreach(key)
      check(limit>0,"invalid","invalid manifest readback limit"); capacity(limit)
      after.fold(heads.iterator)(a => heads.iteratorFrom(a).dropWhile(_._1==a)).take(limit).map(_._2.record).toList
    }
    def sample(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = {
      key(id); checkPin(pin)
      check(first>=0 && count>0,"invalid","invalid manifest readback range"); capacity(count)
      val current=heads.get(id).filter(_.record.head.pin==pin).getOrElse(throw RetrievalError("conflict","manifest pin is not current"))
      check(first.toLong+count<=current.record.chunkCount,"invalid","manifest readback outside version")
      val s=stages(current.stage)
      val pieces=slices(s,first,count).flatMap { (range,lo,n) =>
        parts(range.origin).pieces.iterator.slice(range.offset+lo,range.offset+lo+n)
      }
      val measured=pieces.zipWithIndex.map { (piece,i) =>
        if(piece.doc!=LexicalRule.analyze(piece.chunk.segments)) throw RetrievalError.unavailable(UnavailableReason.Incomplete)
        ManifestPiece(first+i,piece.chunk.id,StageProgress.pieceDigest(piece.chunk,piece.vector),piece.vector.nonEmpty)
      }.toVector
      if(measured.size!=count || (current.record.mode!=ManifestMode.WordsOnly && measured.exists(!_.hasVector)))
        throw RetrievalError.unavailable(UnavailableReason.Incomplete)
      measured
    }
  }
  val empty: State = State(Map.empty,TreeMap.empty(using sourceOrder),Map.empty,Map.empty,Map.empty,Map.empty,
    TreeMap.empty,0L,ManifestCollection(0L,false,0))

  private def slices(stage: Stage,first: Int,count: Int): Iterator[(Range,Int,Int)] = {
    val end=first+count
    val containing=stage.ranges.maxBefore(first+1).map(_._1).getOrElse(first)
    stage.ranges.valuesIteratorFrom(containing).takeWhile(_.first<end).map { r =>
      val lo=math.max(first,r.first)
      (r,lo-r.first,math.min(r.first+r.count,end)-lo)
    }
  }
  def description(value: ManifestDescription): ManifestDescription = {
    value.audience.foreach(RetrievalChecks.encodable)
    value.expiresAt.foreach(EpochSeconds.check)
    value.copy(attributes=ProjectionAttribute.canonical(value.attributes))
  }

  /** A mutation uses a private candidate state. The view publishes it only when the operation returns. */
  final class Write(var state: State,namespace: String,profile: Option[RetrievalProfile],policy: Option[IndexingAllowance],
    clock: () => Instant,newId: () => String,stored: (List[Double],Int) => List[Double]) {
    private def subject(token: StageToken): Subject = Subject(token.source,token.incarnation)
    private def epochs(owners: Set[String]): Map[String,Long] = policy.fold(Map.empty[String,Long])(p => owners.iterator.map(owner => owner -> p.epoch(owner)).toMap)
    private def allows(owners: Set[String]): Boolean = policy.forall(p => owners.nonEmpty && owners.forall(p.allows))
    private def executable(spec: StageSpec): Unit = {
      check(spec.rule==LexicalRule.id,"config","manifest lexical rule mismatch: rebuild required")
      spec.mode match {
        case ManifestMode.Vectors(p,_) => check(profile.contains(p),"config","manifest vector profile is not executable")
        case ManifestMode.WordsOnly => ()
      }
    }
    private def live(id: String,incarnation: Incarnation): Unit =
      check(incarnation.live && state.fence(id)==incarnation,"stale-claim","manifest incarnation is not live")
    private def guard(spec: StageSpec,observed: => Option[ManifestAuthority]): Unit = {
      live(spec.source,spec.incarnation)
      executable(spec)
      check(observed.contains(spec.authority),"stale-claim","manifest authority is not current")
    }
    private def stage(token: StageToken): Stage = {
      checkToken(namespace,token)
      live(token.source,token.incarnation)
      state.stages.getOrElse(token,throw RetrievalError("stale-claim","manifest stage no longer exists"))
    }
    private def guarded(token: StageToken,authority: => Option[ManifestAuthority]): Stage = {
      val held=stage(token)
      check(!held.retired,"stale-claim","manifest stage is retired")
      guard(held.spec,authority)
      check(epochs(held.spec.owners)==held.policy,"stale-claim","manifest owner policy changed")
      held
    }
    def create(id: String,expected: Incarnation,authorized: => Boolean): Incarnation = {
      key(id)
      check(expected.epoch>=0 && !expected.live,"invalid","creation needs an absent incarnation fence")
      check(authorized,"stale-claim","no authority to create manifest incarnation")
      val current=state.fence(id)
      val opened=expected.copy(live=true)
      check(current==expected || current==opened,"conflict","manifest creation fence changed")
      if(current!=opened) state=state.copy(lives=state.lives.updated(id,SourceLife(opened,Set.empty)))
      opened
    }
    def begin(spec: StageSpec,authority: => Option[ManifestAuthority]): StageToken = {
      key(spec.source); key(spec.version); key(spec.authority.build); spec.authority.claim.foreach(key)
      spec.owners.foreach(key); spec.admissionOwner.foreach(key)
      spec.expected.foreach(checkHead); spec.parent.foreach(checkPin)
      check(spec.chunkCount>=0 && spec.chunkCount<=RetrievalUnit.MaxSourceChunks,"invalid","invalid manifest chunk count")
      val normalized=spec.copy(description=description(spec.description))
      guard(normalized,authority)
      val source=state.lives(spec.source)
      val named=Subject(spec.source,spec.incarnation)
      state.byVersion.get((named,spec.version)) match {
        case Some(token) =>
          val existing=state.stages(token)
          check(existing.spec==normalized,"conflict","manifest version already has another specification")
          check(!existing.retired && epochs(spec.owners)==existing.policy,"stale-claim","manifest stage is no longer current")
          token
        case None =>
          check(!source.versions(spec.version),"conflict","manifest version was already used")
          check(state.head(spec.source)==spec.expected,"conflict","expected manifest head or metadata changed")
          val parent=spec.parent.map { pin =>
            val installed=state.heads.get(spec.source).filter(_.record.head.pin==pin)
              .getOrElse(throw RetrievalError("conflict","manifest parent is not current"))
            val old=state.stages(installed.stage)
            check(old.spec.owners==spec.owners && old.spec.admissionOwner==spec.admissionOwner,"conflict","manifest parent has different owners")
            check(old.spec.mode==spec.mode && old.spec.rule==spec.rule,"config","manifest parent has incompatible binding")
            old
          }
          val token=StageToken(namespace,spec.source,spec.incarnation,spec.version,newId())
          val opened=Stage(token,normalized,epochs(spec.owners),StageProgress.Empty,TreeMap.empty,Map.empty,None,false,parent.map(_.token),0)
          parent.foreach(old => update(old.copy(pins=old.pins+1)))
          state=state.copy(lives=state.lives.updated(spec.source,source.copy(versions=source.versions+spec.version)),
            stages=state.stages.updated(token,opened),byVersion=state.byVersion.updated((named,spec.version),token),
            subjects=state.subjects.updated(named,state.subjects.getOrElse(named,TreeSet.empty(using tokenOrder))+token))
          token
      }
    }
    private def update(stage: Stage): Unit = state=state.copy(stages=state.stages.updated(stage.token,stage))
    private def accountFor(progress: StageProgress,pieces: Iterator[Piece]): StageProgress =
      pieces.foldLeft(progress)((p,c) => StageProgress.append(p,c.chunk,c.vector))
    private def analyzed(chunk: InputChunk): LexDoc = {
      (List(chunk.id,chunk.text,chunk.provenance.field)++chunk.provenance.pointer++chunk.segments).foreach(RetrievalChecks.encodable)
      check(chunk.id.nonEmpty,"invalid","empty manifest piece identity")
      LexicalRule.analyze(chunk.segments)
    }
    private def sameOffer(a: StagePart,b: StagePart): Boolean = (a,b) match {
      case (StagePart.Chunks(n,ac,av),StagePart.Chunks(m,bc,bv)) =>
        n==m && ac==bc && av.map(_.map(_.map(java.lang.Double.doubleToRawLongBits)))==bv.map(_.map(_.map(java.lang.Double.doubleToRawLongBits)))
      case _ => a==b
    }
    def append(token: StageToken,part: StagePart,authority: => Option[ManifestAuthority]): StageProgress = {
      val held=guarded(token,authority)
      check(!state.heads.get(token.source).exists(_.stage==token),"stale-claim","manifest stage has already installed")
      val (first,count)=part match {
        case StagePart.Chunks(first,chunks,vectors) =>
          check(chunks.size==vectors.size,"invalid","one vector option required per piece")
          (first,chunks.size)
        case StagePart.Carried(first,count,parentFirst) =>
          check(parentFirst>=0,"invalid","invalid parent range")
          (first,count)
      }
      check(first>=0 && count>0 && first.toLong+count<=held.spec.chunkCount,"invalid","invalid manifest part bounds")
      capacity(count)
      held.appends.get(first) match {
        case Some(old) =>
          check(sameOffer(old.part,part),"conflict","manifest part replay differs")
          old.progress
        case None =>
          check(held.verified.isEmpty,"conflict","manifest appends are frozen")
          check(first==held.progress.next,"conflict","manifest part is not the next dense append")
          val origins=part match {
            case StagePart.Chunks(_,chunks,vectors) =>
              val value=chunks.zip(vectors).map { (chunk,vector) =>
                val kept=vector.map { v => held.spec.mode match {
                  case ManifestMode.Vectors(p,ManifestVectorForm.Float32) => stored(v,p.space.dimensions)
                  case ManifestMode.Vectors(p,ManifestVectorForm.Float16) =>
                    Vectors.validate(v,p.space.dimensions)
                    check(v.forall(x => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble==x),
                      "invalid","manifest half components must be supplied as exact widened values")
                    v
                  case ManifestMode.WordsOnly => throw RetrievalError("invalid","words-only parts cannot contain vectors")
                } }
                Piece(chunk,analyzed(chunk),kept)
              }
              val origin=Origin(token,first)
              state=state.copy(parts=state.parts.updated(origin,Part(value,0)))
              Iterator.single((origin,0,count))
            case StagePart.Carried(_,_,parentFirst) =>
              val parent=held.parent.map(state.stages).getOrElse(throw RetrievalError("conflict","manifest stage has no parent pin"))
              check(parentFirst.toLong+count<=parent.spec.chunkCount,"invalid","carried range outside parent")
              slices(parent,parentFirst,count).map((range,lo,n) => (range.origin,range.offset+lo,n))
          }
          val (progress,ranges)=origins.foldLeft((held.progress,held.ranges)) { case ((progress,ranges),(origin,offset,n)) =>
            val bytes=state.parts(origin)
            val pieces=bytes.pieces.slice(offset,offset+n)
            val digest=accountFor(StageProgress.Empty,pieces.iterator)
            val range=Range(progress.next,n,origin,offset,digest)
            state=state.copy(parts=state.parts.updated(origin,bytes.copy(references=bytes.references+1)))
            (accountFor(progress,pieces.iterator),ranges.updated(range.first,range))
          }
          check(progress.next==first+count,"incomplete-generation","carried range was not covered")
          update(held.copy(progress=progress,ranges=ranges,appends=held.appends.updated(first,Append(part,progress))))
          progress
      }
    }
    def seal(token: StageToken,expected: StageProgress,checked: Int,authority: => Option[ManifestAuthority]): SealProgress = {
      val held=guarded(token,authority)
      check(checked>=0,"invalid","negative manifest seal cursor")
      check(expected==held.progress && expected.next==held.spec.chunkCount,"incomplete-generation","manifest coverage or digest differs")
      val cursor=held.verified.getOrElse(Verification(StageProgress.Empty,Set.empty,-1,false))
      if(checked==cursor.previous || (cursor.sealedVersion && checked==cursor.progress.next)) SealProgress(cursor.progress.next,cursor.sealedVersion)
      else {
        check(checked==cursor.progress.next,"conflict","manifest seal cursor changed")
        val (progress,ids)=held.ranges.get(checked).fold {
          check(checked==expected.next,"incomplete-generation","missing manifest range")
          (cursor.progress,cursor.ids)
        } { range =>
          val pieces=state.pieces(range).toVector
          check(accountFor(StageProgress.Empty,pieces.iterator)==range.digest && pieces.size==range.count,
            "incomplete-generation","manifest range digest differs")
          pieces.foldLeft((cursor.progress,cursor.ids)) { case ((p,ids),piece) =>
            check(!ids(piece.chunk.id) && piece.doc==analyzed(piece.chunk),"incomplete-generation","duplicate piece or mismatched lexical analysis")
            held.spec.mode match {
              case ManifestMode.Vectors(profile,form) =>
                check(piece.vector.exists(v => v.size==profile.space.dimensions && v.forall(x => x.isFinite && x.toFloat.isFinite) && v.exists(_.toFloat!=0f) &&
                  (form==ManifestVectorForm.Float32 || v.forall(x => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble==x))),
                  "incomplete-generation","missing or invalid stored vector")
              case ManifestMode.WordsOnly => check(piece.vector.isEmpty,"incomplete-generation","unexpected stored vector")
            }
            (StageProgress.append(p,piece.chunk,piece.vector),ids+piece.chunk.id)
          }
        }
        val complete=progress.next==expected.next
        if(complete) check(progress==expected,"incomplete-generation","sealed manifest digest differs")
        update(held.copy(verified=Some(Verification(progress,ids,checked,complete)),parent=if(complete) None else held.parent))
        if(complete) held.parent.foreach(unpin)
        SealProgress(progress.next,complete)
      }
    }
    def install(token: StageToken,authority: => Option[ManifestAuthority]): ManifestPin = {
      val original=stage(token)
      executable(original.spec)
      state.heads.get(token.source).filter(_.stage==token) match {
        case Some(current) => current.record.head.pin
        case None =>
          check(!original.retired,"conflict","manifest installation was superseded or abandoned")
          val held=guarded(token,authority)
          val spec=held.spec
          check(state.head(spec.source)==spec.expected,"conflict","expected manifest head or metadata changed")
          check(held.verified.exists(_.sealedVersion),"incomplete-generation","manifest stage is not sealed")
          check(spec.description.eligible && spec.description.expiresAt.forall(_.value>EpochSeconds.fromInstant(clock()).value),
            "stale-claim","manifest installation is not eligible or has expired")
          if(spec.mode!=ManifestMode.WordsOnly)
            check(allows(spec.owners) && epochs(spec.owners)==held.policy,"stale-claim","manifest indexing consent is not current")
          val pin=ManifestPin(spec.version,token.id)
          val head=ManifestHead(pin,newId())
          val record=ManifestRecord(spec.source,spec.incarnation,head,spec.mode,spec.description,spec.owners,spec.admissionOwner,spec.chunkCount,held.progress.digest)
          val previous=state.heads.get(spec.source)
          state=state.copy(heads=state.heads.updated(spec.source,Installed(record,token)))
          previous.foreach(old => retire(state.stages(old.stage)))
          pin
      }
    }
    def describe(id: String,expected: ManifestHead,value: ManifestDescription): Unit = {
      key(id); checkHead(expected)
      val prepared=description(value)
      state.heads.get(id).foreach { current =>
        check(current.record.head==expected,"conflict","expected manifest head or metadata changed")
        if(current.record.description!=prepared) {
          val record=current.record.copy(head=expected.copy(metadataRevision=newId()),description=prepared)
          state=state.copy(heads=state.heads.updated(id,current.copy(record=record)))
        }
      }
    }
    def abandon(token: StageToken): Unit = {
      checkToken(namespace,token)
      if(state.fence(token.source)==token.incarnation) state.stages.get(token).foreach { held =>
        check(!state.heads.get(token.source).exists(_.stage==token) && (held.retired || held.pins==0),"conflict","manifest stage is current or pinned")
        retire(held)
      }
    }
    def purge(id: String,expected: Incarnation): Unit = {
      key(id)
      check(expected.live && expected.epoch>=0 && expected.epoch<Long.MaxValue,"invalid","purge requires a live incarnation fence")
      val detached=Incarnation(expected.epoch+1,false)
      val current=state.fence(id)
      check(current==expected || current==detached,"stale-claim","purge incarnation changed")
      if(current==expected) {
        state=state.copy(lives=state.lives.updated(id,SourceLife(detached,Set.empty)),heads=state.heads-id)
        enqueue(Work.Detach(Subject(id,expected)))
      }
    }
    private def enqueue(work: Work): Unit = state=state.copy(work=state.work.updated(state.tail,work),tail=Math.addExact(state.tail,1L))
    private def retire(held: Stage): Unit = if(!held.retired) {
      update(held.copy(retired=true))
      if(held.pins==0) enqueue(Work.Reclaim(held.token))
    }
    private def unpin(token: StageToken): Unit = {
      val old=state.stages(token)
      require(old.pins>0,"manifest parent pin underflow")
      update(old.copy(pins=old.pins-1))
      if(old.retired && old.pins==1) enqueue(Work.Reclaim(token))
    }
    private def forget(token: StageToken): Unit = {
      val named=subject(token)
      state.subjects.get(named).foreach { all =>
        val remaining=all-token
        state=state.copy(subjects=if(remaining.isEmpty) state.subjects-named else state.subjects.updated(named,remaining))
      }
    }
    def collect(cursor: Long): ManifestCollection = {
      check(cursor>=0,"invalid","invalid manifest collection cursor")
      val previous=state.collected
      if(cursor!=previous.next && cursor==previous.next-1) previous
      else {
        check(cursor==previous.next,"conflict","manifest collection cursor changed")
        val next=state.work.headOption.fold(ManifestCollection(cursor,false,0)) { (number,work) =>
          state=state.copy(work=state.work-number)
          val reclaimed=work match {
            case Work.Detach(named) =>
              state.subjects.get(named).foreach { tokens =>
                val token=tokens.head
                forget(token); retire(state.stages(token))
                if(tokens.size>1) enqueue(work)
              }
              0
            case Work.Reclaim(token) =>
              val old=state.stages(token)
              require(old.retired && old.pins==0,"cannot reclaim a live manifest stage")
              old.ranges.headOption match {
                case Some((first,r)) =>
                  val part=state.parts(r.origin)
                  val gone=part.references==1
                  require(part.references>0,"manifest part reference underflow")
                  state=state.copy(parts=if(gone) state.parts-r.origin else state.parts.updated(r.origin,part.copy(references=part.references-1)))
                  update(old.copy(ranges=old.ranges-first,appends=old.appends-first))
                  enqueue(work)
                  if(gone) 1 else 0
                case None =>
                  old.parent.foreach(unpin)
                  forget(token)
                  state=state.copy(stages=state.stages-token,byVersion=state.byVersion-((subject(token),token.version)))
                  0
              }
          }
          ManifestCollection(Math.addExact(cursor,1L),true,reclaimed)
        }
        if(next.progressed) state=state.copy(collected=next)
        next
      }
    }
  }
}
