package ponygirls.retrieval

import java.time.Instant
import ponygirls.retrieval.lexical.{LexDoc,LexicalRule,RuleId}
import scala.collection.immutable.{TreeMap,TreeSet}

private[retrieval] object MemoryManifest {
  val MaxPage = 1024
  private def check(ok: Boolean,code: String,message: String): Unit = RetrievalChecks(ok,code,message)
  private def key(s: String): Unit = SourceAdmission.checkKey(s)
  private def opaque(s: String): Unit = {
    check(s.nonEmpty,"invalid","empty manifest identity")
    RetrievalChecks.encodable(s)
  }
  private def digest(s: String): Unit =
    check(s.length==64 && s.forall(c => (c>='0' && c<='9') || (c>='a' && c<='f')),"invalid","invalid manifest digest")
  private def capacity(n: Int): Unit = if(n>MaxPage) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
  private def checkPin(pin: ManifestPin): Unit = { opaque(pin.id); opaque(pin.version) }
  private def checkHead(head: ManifestHead): Unit = { checkPin(head.pin); opaque(head.metadataRevision) }
  private def checkToken(namespace: String,token: StageToken): Unit = {
    check(token.namespace==namespace,"invalid","manifest token names a different namespace")
    opaque(token.id); key(token.source); opaque(token.version)
    check(token.incarnation.live && token.incarnation.epoch>=0,"invalid","manifest token must name a live incarnation")
  }
  private val sourceOrder: Ordering[String] = (a,b) => AttributeValue.byteOrder.compare(AttributeValue(a),AttributeValue(b))
  private val tokenOrder: Ordering[StageToken] = Ordering.by(_.id)

  // Digests and carry use vector, the stored components. scoringVector is those stored components as this index's
  // arithmetic reads a single-precision number back (MemoryRetrieval.readBack): a score comes from what is stored (T3).
  final case class Piece(chunk: InputChunk,doc: LexDoc,vector: Option[List[Double]],scoringVector: Option[List[Double]],ordinal: HeldOrdinal)
  final case class Located(piece: Piece,slot: Int) {
    def legacyOrdinal: Option[Int] = piece.ordinal.at(slot)
    def digest: String = HeldProgress.pieceDigest(RestorePiece(piece.chunk,piece.ordinal,piece.vector))
  }
  final case class Origin(stage: StageToken,first: Int)
  final case class Part(pieces: Vector[Option[Piece]],references: Int)
  final case class Range(first: Int,count: Int,origin: Origin,offset: Int,digest: StageProgress) {
    def locate(piece: Piece,relative: Int): Located = Located(piece,first+relative)
  }
  final case class Append(part: RestorePart,progress: StageProgress)
  final case class Verification(progress: StageProgress,ids: Set[String],previous: Int,sealedVersion: Boolean)
  final case class Stage(token: StageToken,spec: StageSpec,policy: Map[String,Long],progress: StageProgress,
    ranges: TreeMap[Int,Range],appends: Map[Int,Append],verified: Option[Verification],retired: Boolean,
    parent: Option[StageToken],pins: Int,restore: Option[RestoreSpec]) {
    def vectors: Option[ManifestMode.Vectors] = restore match {
      case Some(binding) => Some(binding.held.vectors)
      case None => spec.mode match {
        case v: ManifestMode.Vectors => Some(v)
        case ManifestMode.WordsOnly => None
      }
    }
  }
  final case class VersionIdentity(mode: ManifestMode,rule: RuleId,count: Int,digest: String,
    owners: Set[String],admissionOwner: Option[String],held: Option[HeldPublication])
  final case class Version(identity: VersionIdentity,latest: StageToken,installed: Boolean)
  final case class SourceLife(fence: Incarnation,versions: Map[String,Version],descriptionRequests: Set[String])
  final case class DescriptionDraft(spec: DescriptionSpec,revision: String,policy: Map[String,Long],attributes: Vector[ProjectionAttribute],
    pages: TreeMap[Int,Vector[ProjectionAttribute]],assigned: Option[StageToken],retired: Boolean)
  final case class Installed(record: ManifestRecord,stage: StageToken,prepared: Option[DescriptionToken])
  final case class Subject(source: String,incarnation: Incarnation)
  enum Work {
    case Detach(subject: Subject)
    case Reclaim(token: StageToken)
    case ReclaimDescription(token: DescriptionToken)
  }
  final case class RetirementOrigin(at: Instant,purge: Boolean)
  final case class Queued(work: Work,origin: RetirementOrigin)
  final case class State(lives: Map[String,SourceLife],heads: TreeMap[String,Installed],stages: Map[StageToken,Stage],
    subjects: Map[Subject,TreeSet[StageToken]],parts: Map[Origin,Part],
    descriptions: Map[DescriptionToken,DescriptionDraft],descriptionSubjects: Map[Subject,Set[DescriptionToken]],
    work: TreeMap[Long,Queued],tail: Long,collected: ManifestCollection) {
    def collectionBacklog: CollectionBacklog = {
      val (oldest,oldestPurge)=work.valuesIterator.map(_.origin).foldLeft((Option.empty[Instant],Option.empty[Instant])) {
        case ((oldest,oldestPurge),origin) =>
          def earlier(at: Option[Instant]): Option[Instant] = at.filterNot(origin.at.isBefore).orElse(Some(origin.at))
          (earlier(oldest),if(origin.purge) earlier(oldestPurge) else oldestPurge)
      }
      CollectionBacklog(work.size.toLong,oldest,oldestPurge)
    }
    def fence(id: String): Incarnation = lives.get(id).fold(Incarnation.Initial)(_.fence)
    def head(id: String): Option[ManifestHead] = heads.get(id).map(_.record.head)
    def status(namespace: String,token: StageToken): StageStatus = {
      checkToken(namespace,token)
      val held=stages.get(token).filter(s => !s.retired && token.incarnation.live && token.incarnation==fence(token.source))
        .getOrElse(throw RetrievalError("stale-claim","manifest stage no longer current"))
      StageStatus(held.progress,held.verified.map(v => SealProgress(v.progress.next,v.sealedVersion)),
        heads.get(token.source).filter(_.stage==token).map(_.record.head.pin))
    }
    private def incomplete: Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)
    private def actual(r: Range): Vector[Option[Piece]] = {
      val p=parts.getOrElse(r.origin,incomplete).pieces
      if(r.offset<0 || r.count<=0 || r.offset.toLong+r.count>p.size) incomplete
      p
    }
    def pieces(installed: Installed): Iterator[Located] = resolved(installed,0,installed.record.chunkCount)
    private def resolved(installed: Installed,first: Int,count: Int): Iterator[Located] = {
      val s=stages.getOrElse(installed.stage,incomplete)
      var covered=first
      val ranges=slices(s,first,count)
      ranges.flatMap { (range,lo,n) =>
        if(n<=0 || range.first.toLong+lo!=covered || covered.toLong+n>first.toLong+count) incomplete
        covered+=n
        actual(range).iterator.slice(range.offset+lo,range.offset+lo+n).zipWithIndex.map { (piece,i) =>
          range.locate(piece.getOrElse(incomplete),lo+i)
        }
      } ++ Iterator.single(()).flatMap { _ => if(covered!=first+count) incomplete else Iterator.empty }
    }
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
      val measured=resolved(current,first,count).map { found =>
        val piece=found.piece
        if(piece.doc!=LexicalRule.analyze(piece.chunk.segments)) incomplete
        ManifestPiece(found.slot,piece.chunk.id,found.digest,piece.vector.nonEmpty)
      }.toVector
      if(measured.size!=count || (stages.getOrElse(current.stage,incomplete).vectors.nonEmpty && measured.exists(!_.hasVector)))
        throw RetrievalError.unavailable(UnavailableReason.Incomplete)
      measured
    }
    def published(namespace: String,id: String,pin: ManifestPin,first: Int,count: Int,time: ReadDeadline.Running,proof: HeldProof): PublishedVectors = {
      key(id); checkPin(pin)
      check(first>=0 && (count>0 || (first==0 && count==0)),"invalid","invalid held vector range"); capacity(count)
      val current=heads.get(id).filter(h => h.record.head.pin==pin && h.record.incarnation==fence(id))
        .getOrElse(throw RetrievalError("conflict","held publication pin is not current"))
      val r=current.record
      check(r.owners.nonEmpty,"conflict","named publication has no held attribution")
      val stage=stages.getOrElse(current.stage,incomplete)
      val vectors=stage.vectors.getOrElse(throw RetrievalError("conflict","named publication does not hold vectors"))
      if(!stage.verified.exists(v => v.sealedVersion && v.progress==StageProgress(r.chunkCount,r.digest))) incomplete
      check(first.toLong+count<=r.chunkCount && (count>0 || r.chunkCount==0),"invalid","held vector range outside publication")
      val held=HeldPublication(namespace,id,r.incarnation,pin,r.owners,r.admissionOwner,stage.spec.rule,vectors,r.chunkCount,r.digest)
      HeldAccess.Export(held).requireProof(proof)
      time.check()
      val page=resolved(current,first,count).map { found =>
        time.check()
        val components=found.piece.vector.filter(validStored(_,vectors)).getOrElse(incomplete)
        PublishedVector(found.slot,found.piece.chunk.id,found.piece.ordinal,components)
      }.toVector
      PublishedVectors(held,page)
    }
  }
  val empty: State = State(Map.empty,TreeMap.empty(using sourceOrder),Map.empty,Map.empty,Map.empty,Map.empty,Map.empty,
    TreeMap.empty,0L,ManifestCollection(0L,false,0))

  private def slices(stage: Stage,first: Int,count: Int): Iterator[(Range,Int,Int)] = {
    val end=first+count
    if(count==0) return Iterator.empty
    val containing=stage.ranges.maxBefore(first+1).map(_._1).getOrElse(first)
    stage.ranges.valuesIteratorFrom(containing).takeWhile(_.first<end).map { r =>
      val lo=math.max(first,r.first)
      (r,lo-r.first,math.min(r.first+r.count,end)-lo)
    }
  }
  private def sameBits(a: Double,b: Double): Boolean =
    java.lang.Double.doubleToRawLongBits(a)==java.lang.Double.doubleToRawLongBits(b)
  private def widenHalf(x: Double): Double = java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble
  private def validStored(v: List[Double],binding: ManifestMode.Vectors): Boolean =
    v.size==binding.profile.space.dimensions && v.forall(x => x.isFinite && x.toFloat.isFinite && sameBits(x,
      if(binding.form==ManifestVectorForm.Float16) widenHalf(x) else x.toFloat.toDouble)) && v.exists(_.toFloat!=0f)

  def description(value: ManifestDescription): ManifestDescription = {
    value.audience.foreach(RetrievalChecks.encodable)
    value.expiresAt.foreach(EpochSeconds.check)
    value.copy(attributes=ProjectionAttribute.canonical(value.attributes))
  }

  /** A mutation uses a private candidate state. The view publishes it only when the operation returns. */
  final class Write(var state: State,namespace: String,profile: Option[RetrievalProfile],policy: Option[IndexingAllowance],
    clock: () => Instant,newId: () => String) {
    private def subject(token: StageToken): Subject = Subject(token.source,token.incarnation)
    private def epochs(owners: Set[String]): Map[String,Long] = policy.fold(Map.empty[String,Long])(p => owners.iterator.map(owner => owner -> p.epoch(owner)).toMap)
    private def allows(owners: Set[String]): Boolean = policy.forall(p => owners.nonEmpty && owners.forall(p.allows))
    private def executable(spec: StageSpec,restoring: Boolean): Unit = {
      check(spec.rule==LexicalRule.id,"config","manifest lexical rule mismatch: rebuild required")
      spec.mode match {
        case ManifestMode.Vectors(p,_) if !restoring => check(profile.contains(p),"config","manifest vector profile is not executable")
        case _ => ()
      }
    }
    private def live(id: String,incarnation: Incarnation): Unit =
      check(incarnation.live && state.fence(id)==incarnation,"stale-claim","manifest incarnation is not live")
    private def guard(spec: StageSpec,observed: => Option[ManifestAuthority],restoring: Boolean): Unit = {
      live(spec.source,spec.incarnation)
      executable(spec,restoring)
      check(observed.contains(spec.authority),"stale-claim","manifest authority is not current")
    }
    private def stage(token: StageToken): Stage = {
      checkToken(namespace,token)
      live(token.source,token.incarnation)
      state.stages.getOrElse(token,throw RetrievalError("stale-claim","manifest stage no longer exists"))
    }
    private def entrance(held: Stage,restoring: Boolean): Unit =
      check(held.restore.nonEmpty==restoring,"conflict","wrong entrance for manifest attempt")
    private def authorize(binding: RestoreSpec,proof: HeldProof): Unit = HeldAccess.Import(binding).requireProof(proof)
    private def guarded(held: Stage,authority: => Option[ManifestAuthority],proof: Option[HeldProof]): Unit = {
      check(!held.retired,"stale-claim","manifest stage is retired")
      entrance(held,proof.nonEmpty)
      guard(held.spec,authority,proof.nonEmpty)
      check(epochs(held.spec.owners)==held.policy,"stale-claim","manifest owner policy changed")
      proof.foreach(authorize(held.restore.get,_))
    }
    def create(id: String,expected: Incarnation,authorized: => Boolean): Incarnation = {
      key(id)
      check(expected.epoch>=0 && !expected.live,"invalid","creation needs an absent incarnation fence")
      check(authorized,"stale-claim","no authority to create manifest incarnation")
      val current=state.fence(id)
      val opened=expected.copy(live=true)
      check(current==expected || current==opened,"conflict","manifest creation fence changed")
      if(current!=opened) state=state.copy(lives=state.lives.updated(id,SourceLife(opened,Map.empty,Set.empty)))
      opened
    }
    def begin(spec: StageSpec,authority: => Option[ManifestAuthority]): StageToken = beginAttempt(spec,authority,None)
    def beginRestore(binding: RestoreSpec,authority: => Option[ManifestAuthority],proof: HeldProof): RestoreToken = {
      val held=binding.held
      val target=binding.target
      opaque(held.namespace); key(held.source); checkPin(held.pin); opaque(binding.checkpoint); digest(held.contentDigest)
      check(held.incarnation.live && held.incarnation.epoch>=0 && held.owners.nonEmpty,"invalid","held publication needs live incarnation and attributed owners")
      check(target.owners==held.owners && target.admissionOwner==held.admissionOwner,"conflict","restore target has different attribution")
      check(target.rule==held.rule,"config","restore lexical rule differs from held publication")
      check(target.chunkCount==held.chunkCount && target.contentDigest==held.contentDigest,"incomplete-generation","restore binding has different content")
      val p=held.vectors.profile
      p.validate()
      List(p.space.model,p.space.revision,p.space.queryPrefix,p.space.documentPrefix).foreach(RetrievalChecks.encodable)
      target.mode match {
        case v: ManifestMode.Vectors => check(held.vectors==v,"config","restore cannot relabel a held vector profile or form")
        case ManifestMode.WordsOnly => ()
      }
      RestoreToken(beginAttempt(target,authority,Some(binding -> proof)))
    }
    private def beginAttempt(spec: StageSpec,authority: => Option[ManifestAuthority],restore: Option[(RestoreSpec,HeldProof)]): StageToken = {
      key(spec.source); opaque(spec.version); opaque(spec.authority.build); spec.authority.claim.foreach(opaque)
      spec.owners.foreach(key); spec.admissionOwner.foreach(key)
      spec.expected.foreach(checkHead); spec.parent.foreach(checkPin); digest(spec.contentDigest)
      spec.replaces.foreach(checkToken(namespace,_))
      check(spec.chunkCount>=0 && spec.chunkCount<=RetrievalUnit.MaxManifestPieces,"invalid","invalid manifest chunk count")
      guard(spec,authority,restore.nonEmpty)
      val binding=restore.map(_._1)
      checkDescriptionToken(spec.description)
      val source=state.lives(spec.source)
      val named=Subject(spec.source,spec.incarnation)
      val identity=VersionIdentity(spec.mode,spec.rule,spec.chunkCount,spec.contentDigest,spec.owners,spec.admissionOwner,binding.map(_.held))
      val registered=source.versions.get(spec.version)
      val previous=registered.flatMap(v => state.stages.get(v.latest))
      registered.foreach(v => check(v.identity==identity,"conflict","manifest version has different immutable content or binding"))
      previous.filter(a => a.spec==spec && a.restore==binding) match {
        case Some(existing) =>
          check(!existing.retired && epochs(spec.owners)==existing.policy,"stale-claim","manifest stage is no longer current")
          restore.foreach((binding,proof) => authorize(binding,proof))
          existing.token
        case None =>
          check(!registered.exists(_.installed),"conflict","manifest version was already installed")
          check(registered.map(_.latest)==spec.replaces,"conflict","manifest attempt expectation changed")
          check(state.head(spec.source)==spec.expected,"conflict","expected manifest head or metadata changed")
          val root=descriptionDraft(spec.description)
          check(spec.description.source==spec.source && spec.description.incarnation==spec.incarnation &&
            root.spec.target==DescriptionTarget.Install(spec.version,spec.expected,spec.owners),"conflict","metadata root targets another installation")
          check(root.assigned.isEmpty,"conflict","metadata root already belongs to an attempt")
          check(epochs(spec.owners)==root.policy,"stale-claim","metadata owner policy changed")
          val parent=spec.parent.map { pin =>
            val installed=state.heads.get(spec.source).filter(_.record.head.pin==pin)
              .getOrElse(throw RetrievalError("conflict","manifest parent is not current"))
            val old=state.stages(installed.stage)
            check(old.spec.owners==spec.owners && old.spec.admissionOwner==spec.admissionOwner,"conflict","manifest parent has different owners")
            val sameMode=binding match {
              case Some(r) => old.vectors.contains(r.held.vectors)
              case None => old.spec.mode==spec.mode && (spec.mode!=ManifestMode.WordsOnly || old.vectors.isEmpty)
            }
            check(sameMode && old.spec.rule==spec.rule,"config","manifest parent has incompatible binding")
            old
          }
          restore.foreach((binding,proof) => authorize(binding,proof))
          val token=StageToken(namespace,spec.source,spec.incarnation,spec.version,newId())
          val opened=Stage(token,spec,root.policy,StageProgress.Empty,TreeMap.empty,Map.empty,None,false,parent.map(_.token),0,binding)
          previous.foreach(retire(_,freshRetirement))
          parent.foreach(old => update(old.copy(pins=old.pins+1)))
          state=state.copy(lives=state.lives.updated(spec.source,source.copy(versions=source.versions.updated(spec.version,Version(identity,token,false)))),
            stages=state.stages.updated(token,opened),
            descriptions=state.descriptions.updated(spec.description,root.copy(assigned=Some(token))),
            subjects=state.subjects.updated(named,state.subjects.getOrElse(named,TreeSet.empty(using tokenOrder))+token))
          token
      }
    }
    private def update(stage: Stage): Unit = state=state.copy(stages=state.stages.updated(stage.token,stage))
    private def accountFor(progress: StageProgress,pieces: Iterator[Located]): StageProgress =
      pieces.foldLeft(progress)((p,c) => StageProgress.combine(p,c.digest))
    private def analyzed(chunk: InputChunk): LexDoc = {
      (List(chunk.id,chunk.text,chunk.provenance.field)++chunk.provenance.pointer++chunk.segments).foreach(RetrievalChecks.encodable)
      check(chunk.id.nonEmpty,"invalid","empty manifest piece identity")
      LexicalRule.analyze(chunk.segments)
    }
    private def sameOffer(a: RestorePart,b: RestorePart): Boolean = (a,b) match {
      case (RestorePart.Chunks(n,as),RestorePart.Chunks(m,bs)) =>
        def bits(p: RestorePiece) = p.components.map(_.map(java.lang.Double.doubleToRawLongBits))
        n==m && as.size==bs.size && as.zip(bs).forall { (x,y) =>
          x.chunk==y.chunk && x.ordinal==y.ordinal && bits(x)==bits(y)
        }
      case _ => a==b
    }
    def append(token: StageToken,part: StagePart,authority: => Option[ManifestAuthority]): StageProgress = {
      val held=stage(token)
      guarded(held,authority,None)
      val offered=part match {
        case StagePart.Chunks(first,chunks,vectors) =>
          check(chunks.size==vectors.size,"invalid","one vector option required per piece")
          capacity(chunks.size)
          RestorePart.Chunks(first,chunks.zip(vectors).map((chunk,vector) => RestorePiece(chunk,HeldOrdinal.Dense,vector)))
        case StagePart.Carried(first,count,parentFirst) => RestorePart.Carried(first,count,parentFirst)
      }
      appendPart(held,offered)
    }
    def appendRestore(token: RestoreToken,part: RestorePart,authority: => Option[ManifestAuthority],proof: HeldProof): StageProgress = {
      val held=stage(token.stage)
      guarded(held,authority,Some(proof))
      appendPart(held,part)
    }
    private def appendPart(held: Stage,part: RestorePart): StageProgress = {
      val token=held.token
      check(!state.heads.get(token.source).exists(_.stage==token),"stale-claim","manifest stage has already installed")
      val (first,count)=part match {
        case RestorePart.Chunks(first,pieces) => (first,pieces.size)
        case RestorePart.Carried(first,count,parentFirst) =>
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
            case RestorePart.Chunks(_,pieces) =>
              val value=pieces.map { offered =>
                offered.ordinal match {
                  case HeldOrdinal.Legacy(Some(n)) => check(n>=0,"invalid","negative legacy tie ordinal")
                  case _ => ()
                }
                val (kept,scoring)=offered.components.map { v =>
                  val vectors=held.vectors.getOrElse(throw RetrievalError("invalid","words-only parts cannot contain vectors"))
                  Vectors.validate(v,vectors.profile.space.dimensions)
                  val kept=if(held.restore.isEmpty && vectors.form==ManifestVectorForm.Float32) v.map(_.toFloat.toDouble) else v
                  check(validStored(kept,vectors),"invalid","manifest components must be in the exact stored form")
                  (kept,MemoryRetrieval.readBack(kept))
                }.unzip
                Piece(offered.chunk,analyzed(offered.chunk),kept,scoring,offered.ordinal)
              }
              val origin=Origin(token,first)
              state=state.copy(parts=state.parts.updated(origin,Part(value.map(Some(_)),0)))
              Iterator.single((origin,0,count))
            case RestorePart.Carried(_,_,parentFirst) =>
              val parent=held.parent.map(state.stages).getOrElse(throw RetrievalError("conflict","manifest stage has no parent pin"))
              check(parentFirst.toLong+count<=parent.spec.chunkCount,"invalid","carried range outside parent")
              slices(parent,parentFirst,count).map((range,lo,n) => (range.origin,range.offset+lo,n))
          }
          val (progress,ranges)=origins.foldLeft((held.progress,held.ranges)) { case ((progress,ranges),(origin,offset,n)) =>
            val bytes=state.parts.getOrElse(origin,throw RetrievalError("incomplete-generation","missing carried origin"))
            val range=Range(progress.next,n,origin,offset,StageProgress.Empty)
            val pieces=bytes.pieces.slice(offset,offset+n).flatten.zipWithIndex.map((p,i) => range.locate(p,i))
            val digest=accountFor(StageProgress.Empty,pieces.iterator)
            state=state.copy(parts=state.parts.updated(origin,bytes.copy(references=bytes.references+1)))
            (accountFor(progress,pieces.iterator),ranges.updated(range.first,range.copy(digest=digest)))
          }
          check(progress.next==first+count,"incomplete-generation","carried range was not covered")
          update(held.copy(progress=progress,ranges=ranges,appends=held.appends.updated(first,Append(part,progress))))
          progress
      }
    }
    def seal(token: StageToken,expected: StageProgress,checked: Int,authority: => Option[ManifestAuthority]): SealProgress =
      sealAttempt(token,expected,checked,authority,None)
    def sealRestore(token: RestoreToken,expected: StageProgress,checked: Int,authority: => Option[ManifestAuthority],proof: HeldProof): SealProgress =
      sealAttempt(token.stage,expected,checked,authority,Some(proof))
    private def sealAttempt(token: StageToken,expected: StageProgress,checked: Int,authority: => Option[ManifestAuthority],proof: Option[HeldProof]): SealProgress = {
      val held=stage(token)
      guarded(held,authority,proof)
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
          val pieces=state.parts.get(range.origin).toVector.flatMap(_.pieces.slice(range.offset,range.offset+range.count)).flatten.zipWithIndex.map((p,i) => range.locate(p,i))
          check(accountFor(StageProgress.Empty,pieces.iterator)==range.digest && pieces.size==range.count,
            "incomplete-generation","manifest range digest differs")
          pieces.foldLeft((cursor.progress,cursor.ids)) { case ((p,ids),found) =>
            val piece=found.piece
            check(!ids(piece.chunk.id) && piece.doc==analyzed(piece.chunk),"incomplete-generation","duplicate piece or mismatched lexical analysis")
            check(held.vectors.fold(piece.vector.isEmpty)(binding => piece.vector.exists(validStored(_,binding))),
              "incomplete-generation","missing or invalid stored vector")
            (StageProgress.combine(p,found.digest),ids+piece.chunk.id)
          }
        }
        val complete=progress.next==expected.next
        if(complete) {
          check(progress==expected && progress.digest==held.spec.contentDigest,"incomplete-generation","sealed manifest digest differs from declared content")
          completeDescription(held.spec.description)
        }
        update(held.copy(verified=Some(Verification(progress,ids,checked,complete)),parent=if(complete) None else held.parent))
        if(complete) held.parent.foreach(unpin(_,freshRetirement))
        SealProgress(progress.next,complete)
      }
    }
    def install(token: StageToken,authority: => Option[ManifestAuthority]): ManifestPin = installAttempt(token,authority,None)
    def restore(token: RestoreToken,authority: => Option[ManifestAuthority],proof: HeldProof): ManifestPin =
      installAttempt(token.stage,authority,Some(proof))
    private def installAttempt(token: StageToken,authority: => Option[ManifestAuthority],proof: Option[HeldProof]): ManifestPin = {
      val original=stage(token)
      check(!original.retired,"stale-claim","manifest installation was superseded or abandoned")
      entrance(original,proof.nonEmpty)
      executable(original.spec,proof.nonEmpty)
      state.heads.get(token.source).filter(_.stage==token) match {
        case Some(current) => current.record.head.pin
        case None =>
          val held=original
          guarded(held,authority,proof)
          val spec=held.spec
          check(state.head(spec.source)==spec.expected,"conflict","expected manifest head or metadata changed")
          check(held.verified.exists(_.sealedVersion),"incomplete-generation","manifest stage is not sealed")
          val root=completeDescription(spec.description)
          val metadata=root.spec.header.copy(attributes=root.attributes)
          check(metadata.eligible && metadata.expiresAt.forall(_.value>EpochSeconds.fromInstant(clock()).value),
            "stale-claim","manifest installation is not eligible or has expired")
          if(proof.isEmpty && spec.mode!=ManifestMode.WordsOnly)
            check(allows(spec.owners) && epochs(spec.owners)==held.policy,"stale-claim","manifest indexing consent is not current")
          val pin=ManifestPin(spec.version,token.id)
          val head=ManifestHead(pin,root.revision)
          val record=ManifestRecord(spec.source,spec.incarnation,head,spec.mode,metadata,spec.owners,spec.admissionOwner,spec.chunkCount,held.progress.digest)
          val previous=state.heads.get(spec.source)
          val source=state.lives(spec.source)
          val version=source.versions(spec.version)
          state=state.copy(heads=state.heads.updated(spec.source,Installed(record,token,Some(spec.description))),
            lives=state.lives.updated(spec.source,source.copy(versions=source.versions.updated(spec.version,version.copy(installed=true)))))
          previous.foreach { old =>
            val origin=freshRetirement
            retire(state.stages(old.stage),origin)
            old.prepared.foreach(retireDescription(_,origin))
          }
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
          state=state.copy(heads=state.heads.updated(id,current.copy(record=record,prepared=None)))
          current.prepared.foreach(retireDescription(_,freshRetirement))
        }
      }
    }
    private def descriptionSubject(token: DescriptionToken): Subject = Subject(token.source,token.incarnation)
    private def checkDescriptionToken(token: DescriptionToken): Unit = {
      check(namespace==token.namespace,"invalid","metadata token names another namespace")
      key(token.source); opaque(token.request)
      check(token.incarnation.live && token.incarnation.epoch>=0,"invalid","metadata token needs a live incarnation")
    }
    private def descriptionDraft(token: DescriptionToken): DescriptionDraft = {
      checkDescriptionToken(token); live(token.source,token.incarnation)
      state.descriptions.get(token).filterNot(_.retired).getOrElse(throw RetrievalError("stale-claim","metadata draft is not current"))
    }
    def beginDescription(spec: DescriptionSpec): DescriptionToken = {
      val token=DescriptionToken(namespace,spec.source,spec.incarnation,spec.request)
      checkDescriptionToken(token); live(spec.source,spec.incarnation)
      val expected=spec.target match {
        case DescriptionTarget.Refresh(head) => checkHead(head); Some(head)
        case DescriptionTarget.Install(version,head,owners) =>
          opaque(version); head.foreach(checkHead); owners.foreach(key); head
      }
      check(spec.header.attributes.isEmpty && spec.pairCount>=0,"invalid","invalid prepared metadata header")
      description(spec.header)
      val source=state.lives(spec.source)
      state.descriptions.get(token) match {
        case Some(draft) =>
          check(!draft.retired,"stale-claim","metadata draft is retired")
          check(draft.spec==spec,"conflict","metadata request was reused")
        case None =>
          check(!source.descriptionRequests(spec.request),"stale-claim","metadata request is retired")
          val current=state.heads.get(spec.source)
          check(current.map(_.record.head)==expected,"conflict","metadata preparation expectation changed")
          val owners=spec.target match {
            case DescriptionTarget.Refresh(_) => current.get.record.owners
            case DescriptionTarget.Install(_,_,owners) => owners
          }
          val subject=descriptionSubject(token)
          state=state.copy(lives=state.lives.updated(spec.source,source.copy(descriptionRequests=source.descriptionRequests+spec.request)),
            descriptions=state.descriptions.updated(token,DescriptionDraft(spec,newId(),epochs(owners),Vector.empty,TreeMap.empty,None,false)),
            descriptionSubjects=state.descriptionSubjects.updated(subject,state.descriptionSubjects.getOrElse(subject,Set.empty)+token))
      }
      token
    }
    def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int = {
      val held=descriptionDraft(token)
      check(first>=0 && pairs.nonEmpty && first.toLong+pairs.size<=held.spec.pairCount,"invalid","invalid metadata page bounds")
      capacity(pairs.size)
      val canonical=ProjectionAttribute.canonical(pairs)
      held.pages.get(first) match {
        case Some(previous) => check(previous==canonical,"conflict","metadata page changed")
        case None =>
          check(first==held.attributes.size,"conflict","metadata page is not the next dense append")
          check(held.attributes.lastOption.forall(a => ProjectionAttribute.ordering.lt(a,canonical.head)),"invalid","metadata pages must have distinct ordered pairs")
          val next=held.copy(attributes=held.attributes++canonical,pages=held.pages.updated(first,canonical))
          state=state.copy(descriptions=state.descriptions.updated(token,next))
      }
      first+canonical.size
    }
    private def completeDescription(token: DescriptionToken): DescriptionDraft = {
      val draft=descriptionDraft(token)
      check(draft.attributes.size==draft.spec.pairCount,"incomplete-generation","metadata root is not complete")
      draft
    }
    def applyDescription(token: DescriptionToken): ManifestHead = {
      val held=descriptionDraft(token)
      val expected=held.spec.target match {
        case DescriptionTarget.Refresh(head) => head
        case DescriptionTarget.Install(_,_,_) => throw RetrievalError("invalid","installation metadata is consumed by installStage")
      }
      val current=state.heads.get(token.source).getOrElse(throw RetrievalError("conflict","metadata head is absent"))
      val before=current.record.head
      if(current.prepared.contains(token)) before
      else {
        check(before==expected,"conflict","metadata refresh expectation changed")
        completeDescription(token)
        check(epochs(current.record.owners)==held.policy,"stale-claim","metadata owner policy changed")
        val head=before.copy(metadataRevision=held.revision)
        val record=current.record.copy(head=head,description=held.spec.header.copy(attributes=held.attributes))
        state=state.copy(heads=state.heads.updated(token.source,current.copy(record=record,prepared=Some(token))))
        current.prepared.foreach(retireDescription(_,freshRetirement))
        head
      }
    }
    def abandonDescription(token: DescriptionToken): Unit = {
      checkDescriptionToken(token)
      if(state.fence(token.source)==token.incarnation) {
        check(!state.heads.get(token.source).exists(_.prepared.contains(token)) &&
          !state.descriptions.get(token).exists(d => !d.retired && d.assigned.nonEmpty),"conflict","cannot abandon current or attached metadata root")
        retireDescription(token,freshRetirement)
      }
    }
    private def retireDescription(token: DescriptionToken,origin: RetirementOrigin): Unit = state.descriptions.get(token).filterNot(_.retired).foreach { draft =>
      state=state.copy(descriptions=state.descriptions.updated(token,draft.copy(retired=true,attributes=Vector.empty)))
      enqueue(Work.ReclaimDescription(token),origin)
    }
    private def forgetDescription(token: DescriptionToken): Unit = {
      val subject=descriptionSubject(token)
      state.descriptionSubjects.get(subject).foreach { tokens =>
        val remaining=tokens-token
        state=state.copy(descriptionSubjects=if(remaining.isEmpty) state.descriptionSubjects-subject else state.descriptionSubjects.updated(subject,remaining))
      }
    }
    def abandon(token: StageToken): Unit = {
      checkToken(namespace,token)
      if(state.fence(token.source)==token.incarnation) state.stages.get(token).foreach { held =>
        check(!state.heads.get(token.source).exists(_.stage==token) && (held.retired || held.pins==0),"conflict","manifest stage is current or pinned")
        retire(held,freshRetirement)
      }
    }
    def purge(id: String,expected: Incarnation): Unit = {
      key(id)
      check(expected.live && expected.epoch>=0 && expected.epoch<Long.MaxValue,"invalid","purge requires a live incarnation fence")
      val detached=Incarnation(expected.epoch+1,false)
      val current=state.fence(id)
      check(current==expected || current==detached,"stale-claim","purge incarnation changed")
      if(current==expected) {
        state=state.copy(lives=state.lives.updated(id,SourceLife(detached,Map.empty,Set.empty)),heads=state.heads-id)
        enqueue(Work.Detach(Subject(id,expected)),RetirementOrigin(clock(),purge=true))
      }
    }
    private def freshRetirement: RetirementOrigin = RetirementOrigin(clock(),purge=false)
    private def enqueue(work: Work,origin: RetirementOrigin): Unit =
      state=state.copy(work=state.work.updated(state.tail,Queued(work,origin)),tail=Math.addExact(state.tail,1L))
    private def retire(held: Stage,origin: RetirementOrigin): Unit = if(!held.retired) {
      update(held.copy(retired=true))
      retireDescription(held.spec.description,origin)
      if(held.pins==0) enqueue(Work.Reclaim(held.token),origin)
    }
    private def unpin(token: StageToken,origin: RetirementOrigin): Unit = {
      val old=state.stages(token)
      require(old.pins>0,"manifest parent pin underflow")
      update(old.copy(pins=old.pins-1))
      if(old.retired && old.pins==1) enqueue(Work.Reclaim(token),origin)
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
        val next=state.work.headOption.fold(ManifestCollection(cursor,false,0)) { (number,queued) =>
          val Queued(work,origin)=queued
          state=state.copy(work=state.work-number)
          val reclaimed=work match {
            case Work.Detach(named) =>
              state.subjects.get(named) match {
                case Some(tokens) =>
                  val token=tokens.head
                  forget(token); retire(state.stages(token),origin); enqueue(work,origin)
                case None => state.descriptionSubjects.get(named).foreach { tokens =>
                  val token=tokens.head
                  forgetDescription(token); retireDescription(token,origin); enqueue(work,origin)
                }
              }
              0
            case Work.ReclaimDescription(token) =>
              val old=state.descriptions(token)
              require(old.retired,"cannot reclaim a live metadata root")
              old.pages.headOption match {
                case Some((first,_)) =>
                  state=state.copy(descriptions=state.descriptions.updated(token,old.copy(pages=old.pages-first)))
                  enqueue(work,origin)
                case None =>
                  forgetDescription(token)
                  state=state.copy(descriptions=state.descriptions-token)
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
                  enqueue(work,origin)
                  if(gone) 1 else 0
                case None =>
                  old.parent.foreach(unpin(_,origin))
                  forget(token)
                  state=state.copy(stages=state.stages-token)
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
