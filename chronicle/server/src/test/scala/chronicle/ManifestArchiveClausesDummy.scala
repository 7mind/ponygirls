package chronicle

import chronicle.api.*
import io.circe.Json
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,PieceMatch}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*

private[chronicle] object ManifestArchiveClausesDummy {
  final case class Head(row: ArchiveRow,readers: Set[String],consent: Boolean,unknown: Boolean=false,pending: Boolean=false) {
    def id: String = row.head.id.toString
    lazy val metadata = ArchiveProjection.metadataValues(row.head.metadata,row.head.source).toVector.map(text => LexicalRule.analyze(Vector(text)))
  }
  // This fixture has one installed publication per source; its chunk IDs are only unique within it.
  final case class PieceKey(source: String,id: String) {
    def label: String = s"$source:$id"
  }
  /** Distances are fixture inputs, not claims about vector comparison or ANN. No entry means incompatible. */
  final case class Piece(body: Chunk,slot: Int,tie: Option[Int],distances: Map[List[Double],Double]) {
    def id: String = body.id.toString
    def source: String = body.sessionId.toString
    def key: PieceKey = PieceKey(source,id)
    lazy val doc = LexicalRule.analyze(Vector(body.text,body.summary,body.tags.mkString(" ")))
  }
  final case class Setup(heads: Vector[Head],pieces: Vector[Piece],legLimit: Int=SearchPolicy.candidatesPerLeg,
    form: StoredVector=StoredVector.Piece,enabled: Boolean=true,ownIndexing: Boolean=true,ownTarget: Boolean=true,
    formAvailable: Boolean=true,epochAfter: Long=1L,refuseRank: Map[Int,RetrievalError]=Map.empty,
    authorityChange: Map[PieceKey,Authority => Authority]=Map.empty,retired: Set[PieceKey]=Set.empty,wrongBody: Map[PieceKey,Chunk]=Map.empty,
    changeRow: ArchiveRow => ArchiveRow=identity)

  enum Event {
    case Embed(text: String)
    case Enter(reader: String,page: Page)
    case Now(time: EpochSeconds)
    case Standing(reader: String,form: StoredVector)
    case FieldAccess, HydrationAccess, Browse, FinishList, Exit
    case Restrict(formula: ArchiveExpression,ids: QualifyingIds)
    case Remaining(deadline: ReadDeadline)
    case Rank(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double])
    case Cut(refs: List[RankedRef],total: Long,legRows: Long)
    case Members(request: MembersRequest)
    case Member(ref: MemberRef)
    case Finish(facts: Facts)
    case Charge(item: String,bytes: Long,accepted: Boolean)
    case Row(id: UUID)
    case Bind(address: Address)
    case Probe(ref: Bound)
    case View(ref: Bound)
    case Body(ref: Bound)
    case Epoch(observed: Long,fresh: Long)
  }

  def rowBytes(row: ArchiveRow): Long = ReadBudget.bytes(Wire.encode(ArchiveRow.codecJson,row))
  def viewBytes(view: ContentView): Long = JsonUtf8Size(Wire.encode(ContentView.codecJson,view))
  def bodyBytes(body: Chunk): Long = ReadBudget.bytes(Json.obj("value" -> Wire.encode(Chunk.codecJson,body)))
}

private[chronicle] final class ManifestArchiveClausesDummy(setup: ManifestArchiveClausesDummy.Setup) extends Joined {
  import ManifestArchiveClausesDummy.*
  import Event.*

  private val trace=ListBuffer.empty[Event]
  private val active=new ThreadLocal[java.lang.Boolean]
  def events: List[Event] = trace.toList
  def embed(text: String): Unit = { trace+=Embed(text); () }

  protected def read[A](reader: String,page: Page,budget: ReadBudget)(work: ReadUnit => A): A = {
    Check(active.get()==null,"internal","nested dummy reading")
    active.set(java.lang.Boolean.TRUE)
    val answer=try {
      trace+=Enter(reader,page)
      val unit=new Reading(reader,page,budget)
      try work(unit) finally { unit.close(); trace+=Exit }
    } finally active.remove()
    val observed=1L
    val epochs=new AccessEpochs {
      def security(): Long = 0L
      def indexing(): Long = { trace+=Epoch(observed,setup.epochAfter); setup.epochAfter }
    }
    epochs.requireIndexing(observed)
    answer
  }

  private final class Reading(reader: String,page: Page,budget: ReadBudget) extends ReadUnit with Fields with Hydration {
    private val thread=Thread.currentThread()
    private var open=true
    private val sample=EpochSeconds(BigDecimal(1700000000))
    private val visible=setup.heads.filter(h => setup.enabled && h.readers(reader))
    private val heads=visible.map(h => h.id -> h).toMap
    private val indexed=visible.filter(_.consent)
    private val pieces=setup.pieces.map(p => p.key -> p).toMap
    private val clauses=page.route match {
      case ClauseRoute.Clauses(clauses) => clauses
      case ClauseRoute.Statements => Nil
    }
    private var steps=0
    private var ranks=0

    def close(): Unit = { open=false }
    private def guard(): Unit = Check(open && Thread.currentThread()==thread,"internal","expired dummy reading")
    private def mismatch(): Nothing = throw DomainError("projection","inconsistent dummy selection")
    private def pin(view: ContentView): ManifestPin = {
      val generation=view.generationId.getOrElse(mismatch())
      ManifestPin(s"$generation.fixture",s"install-$generation")
    }
    private def published(piece: Piece): ContentView = heads.get(piece.source).flatMap(_.row.publishedView).getOrElse(mismatch())
    private def authority(piece: Piece): Authority = {
      val view=published(piece)
      val installed=pin(view)
      val address=Address(ValueCorpus.Publications,piece.body.sessionId,installed.version,Some(installed.id),Incarnation(7,true),piece.slot,piece.id)
      val proof=Authority(address,view,Some(installed),Some(installed),piece.tie,heads(piece.source).consent)
      setup.authorityChange.get(piece.key).fold(proof)(_(proof))
    }
    private def key(ref: RankedRef): PieceKey = PieceKey(ref.source,ref.chunkId)
    private def key(address: Address): PieceKey = PieceKey(address.session.toString,address.id)
    private def holds(head: Head,formula: ArchiveExpression): Boolean =
      formula.evaluate(_ => mismatch(),ArchiveRows.holds(_,head.row))
    private def charge(item: String,bytes: Long): Unit = {
      try budget.admit(bytes) catch { case refused: DomainError => trace+=Charge(item,bytes,false); throw refused }
      trace+=Charge(item,bytes,true)
    }

    def fields: Fields = { guard(); trace+=FieldAccess; this }
    def hydration: Hydration = { guard(); trace+=HydrationAccess; this }
    def now: EpochSeconds = { guard(); trace+=Now(sample); sample }
    // Logical time: each port request sees a smaller part of the one page allowance; no wall-clock assertions.
    def remaining: ReadDeadline = {
      guard()
      val deadline=ReadDeadline.Within(ArchiveSearchPolicy.statementDeadlineMillis.millis-steps.millis)
      steps+=1
      trace+=Remaining(deadline)
      deadline
    }
    def semantic(): (StoredVector,Int) = {
      guard()
      trace+=Standing(reader,setup.form)
      Check(setup.enabled,"unauthorized","disabled reader")
      Check(!setup.ownIndexing || setup.ownTarget,"unavailable","missing reader target")
      Check(setup.formAvailable && !indexed.exists(_.unknown),"unavailable","unknown space")
      Check(!indexed.exists(_.pending),"embedding-change","pending space")
      (setup.form,2)
    }
    def qualifyingIds(formula: ArchiveExpression): QualifyingIds = {
      guard()
      val result=visible.filter(holds(_,formula)).map(_.id).sorted
      trace+=Restrict(formula,result)
      result
    }
    private def checkScope(scope: RetrievalScope): Unit = Check(
      scope==RetrievalScope(SourceAdmission.Reader(reader),Vector.empty,false,sample,None),"internal","incorrect dummy scope")

    def rank(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked = {
      guard()
      trace+=Rank(request,ids,vector)
      checkScope(request.scope)
      ranks+=1
      setup.refuseRank.get(ranks).foreach(throw _)
      val allowed=ids.map(_.toSet)
      val admitted=setup.pieces.filter(p => heads.get(p.source).exists(_.consent) && allowed.forall(_(p.source)))
      def tie(p: Piece) = (request.sourceOrder.key(p.source),p.tie.isEmpty,p.tie,p.id)
      val embeddings=admitted.flatMap(p => p.distances.get(vector).map(p -> _)).sortBy((piece,distance) => (distance,tie(piece)))
      val nearest=embeddings.take(setup.legLimit)
      request.scan.requireComplete(embeddings.size,nearest.size,setup.legLimit)
      val hybrid=request.mode==RetrievalMode.Hybrid
      val plan=request.plan.filter(_ => hybrid)
      val byWord=admitted.filter(p => p.distances.contains(vector) || request.reach==HybridReach.Every).sortBy(tie)
      def credit(p: Piece): Long = plan.flatMap(LexicalRule.evaluate(_,p.doc)).getOrElse(0L)
      val words=plan.toVector.flatMap { lex =>
        val matches=byWord.iterator.zipWithIndex.flatMap { (p,n) =>
          LexicalRule.evaluate(lex,p.doc).map(c => PieceMatch(request.sourceOrder.key(p.source),n,p.id,c))
        }
        request.policy.hybrid(lex,matches,setup.legLimit,vectorCoversWordReach=nearest.size==byWord.size).map(p => byWord(p.ordinal))
      }
      val candidates=LexicalRule.applyExcluded((nearest.map(_._1)++words).distinctBy(_.key),request.excluded)(_.doc)
      val vectors=candidates.filter(_.distances.contains(vector)).sortBy(p => (p.distances(vector),tie(p))).zipWithIndex.map((p,n) => p.key -> (n+1)).toMap
      val lexical=candidates.filter(p => credit(p)>0L).sortBy(p => (-credit(p),tie(p))).zipWithIndex.map((p,n) => p.key -> (n+1)).toMap
      def reciprocal(ranks: Map[PieceKey,Int],p: Piece): Double = ranks.get(p.key).fold(0d)(CandidatePolicy.reciprocal)
      def score(p: Piece): Double = if(hybrid) reciprocal(vectors,p)+reciprocal(lexical,p) else 1d-p.distances(vector)
      val groups=candidates.groupBy(_.source).valuesIterator.map { own =>
        own.map(p => p -> score(p)).sortBy((p,score) => (if(hybrid) -score else p.distances(vector),tie(p))).take(request.perSource)
      }.toList.sortBy(best => (-best.head._2,tie(best.head._1)))
      val refs=groups.flatMap(_.zipWithIndex.map { case ((piece,score),i) =>
        val current=pin(published(piece))
        RankedRef(piece.source,current.version,Some(current.id),piece.slot,piece.id,lexical.contains(piece.key),credit(piece),
          piece.distances.get(vector),score,i+1)
      })
      trace+=Cut(refs,groups.size.toLong,nearest.size.toLong)
      Ranked(refs,groups.size.toLong,CountScope.CandidateWindow,Some(setup.legLimit.toLong*(if(hybrid) 2L else 1L)),Some(nearest.size.toLong))
    }

    def members[B](request: MembersRequest,initial: B)(append: (B,MemberRef) => B): B = {
      guard()
      trace+=Members(request)
      checkScope(request.scope)
      Check(request.corpus==ValueCorpus.Heads,"internal","dummy clause reads only head memberships")
      indexed.sortBy(h => request.sourceOrder.key(h.id)).foldLeft(initial) { (acc,head) =>
        val matches=request.clauses.zipWithIndex.flatMap { (clause,index) =>
          if(LexicalRule.metadataExcluded(head.metadata,clause.excluded)) None
          else head.metadata.zipWithIndex.find((value,_) => LexicalRule.matches(clause.plan,value))
            .map((_,slot) => MemberMatch(index,slot,slot.toString))
        }
        if(matches.isEmpty) acc else {
          val ref=MemberRef(head.id,head.row.head.revision.toString,None,matches)
          trace+=Member(ref)
          append(acc,ref)
        }
      }
    }

    private def row(id: UUID): ArchiveRow = heads.get(id.toString).getOrElse(mismatch()).row
    private def materialize(raw: ArchiveRow): ArchiveRow = {
      val shown=raw.copy(tags=ArchiveRows.shown(raw.tags))
      charge(s"row:${shown.head.id}",rowBytes(shown))
      trace+=Row(shown.head.id)
      shown
    }
    def browse(): ArchiveResult = { guard(); trace+=Browse; throw DomainError("internal","not a clause field read") }
    def finishList(facts: Facts): Selection = { guard(); trace+=FinishList; throw DomainError("internal","not a clause field read") }
    def finishClauses(facts: Facts): Selection = {
      guard()
      trace+=Finish(facts)
      val flags=facts.words.filter(w => holds(heads.getOrElse(w.source,mismatch()),clauses(w.index).filter)).groupBy(_.source)
      val indexed=facts.candidates.map(c => (c.index,key(c.ref)) -> c.ref).toMap
      val ranked=facts.candidates.map { c =>
        val piece=pieces.getOrElse(key(c.ref),mismatch())
        ArchiveClausePiece(c.index,UUID.fromString(c.ref.source),piece.body.id,piece.tie,
          ManifestArchiveRules.pieceScore(c.ref.score,piece.body.sessionId,piece.body.id),c.ref.matched)
      }
      val selectedHeads=(flags.keySet++ranked.map(_.session.toString)).toList.map { source =>
        val raw=heads.getOrElse(source,mismatch()).row
        val time=ArchiveRows.key(ArchiveSort.LastTimestamp,raw).map(_.text)
        val matched=flags.getOrElse(source,Vector.empty).map(_.index).toSet
        ArchiveClauseHead(raw.head.id,time,matched,Option.when(matched.nonEmpty)(ManifestArchiveRules.flatScore))
      }
      val union=ArchiveClauseMerge.sessions(ranked.toList,selectedHeads)
      val sought=page.cursor.fold(union)(cursor => union.filter(ArchiveClauseMerge.after(cursor)))
      val selected=sought.take(page.query.limit)
      val next=Option.when(sought.size>selected.size)(ManifestArchiveRules.clauseCursor(page.query,reader,selected.last))
      val rows=selected.map { result =>
        val raw=materialize(row(result.id))
        val view=ManifestArchiveRules.matchedView(raw,flags.contains(result.id.toString),result.pieces.nonEmpty)
        setup.changeRow(raw.copy(matchedView=view))
      }
      val places=selected.map { result =>
        val pins=result.pieces.take(ArchiveSearchPolicy.maximumMatches).map { place =>
          val index=place.clause -> place.id
          val ref=indexed.getOrElse((place.clause,PieceKey(result.id.toString,place.id.toString)),mismatch())
          val address=Address(ValueCorpus.Publications,result.id,ref.version,ref.publication,Incarnation(7,true),ref.ordinal,ref.chunkId)
          index -> bind(address)
        }.toMap
        if(result.pieces.isEmpty) {
          val w=flags(result.id.toString).head
          bind(Address(ValueCorpus.Heads,result.id,w.version,w.publication,Incarnation(7,true),w.hit.ordinal,w.hit.chunkId))
        }
        result.id -> ManifestArchiveRules.clausePlaces(clauses,result,pins)
      }.toMap
      Selection(ArchiveResult(rows,union.size.toLong,next,ArchiveTextScope.BoundedCandidateSets,Some(setup.legLimit),true),places)
    }

    def bind(address: Address): Bound = {
      guard()
      trace+=Bind(address)
      val proof=address.corpus match {
        case ValueCorpus.Publications => authority(pieces.getOrElse(key(address),mismatch()))
        case ValueCorpus.Heads =>
          val head=heads.getOrElse(address.session.toString,mismatch())
          if(!head.metadata.isDefinedAt(address.slot)) mismatch()
          val raw=head.row.head
          val independent=Address(ValueCorpus.Heads,raw.id,raw.revision.toString,None,Incarnation(7,true),address.slot,address.slot.toString)
          Authority(independent,raw.view,None,None,None,head.consent)
      }
      ManifestArchiveRules.bind(address,proof)
    }
    def piece(ref: Bound): PieceRead = {
      guard()
      trace+=Probe(ref)
      val piece=pieces.getOrElse(key(ref.address),mismatch())
      if(ref!=ManifestArchiveRules.bind(ref.address,authority(piece))) mismatch()
      if(setup.retired(piece.key)) PieceRead.Retired(ref)
      else {
        charge(s"view:${piece.key.label}",viewBytes(ref.view)); trace+=View(ref)
        val value=setup.wrongBody.getOrElse(piece.key,piece.body)
        charge(s"piece:${piece.key.label}",bodyBytes(value)); trace+=Body(ref)
        PieceRead.Available(value)
      }
    }
  }
}
