package chronicle

import chronicle.api.*
import java.math.{BigDecimal as Decimal}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,RuleIdentity,ScoreCodec,WordCandidates}
import ManifestArchiveInterfaces.*

/** No store or embedder here: the plan is constructed (and the cursor refused) before either is used. */
private[chronicle] object ManifestArchiveRules extends Rules {
  val listRanking=ArchiveRanking.named(ScoreCodec.archiveListRanking,"(?:0|[1-9][0-9]{0,1})(?:\\.[0-9]{0,19}[1-9])?")
  // Long enough even for the plain spelling of the smallest positive binary64 subnormal.
  val clauseRanking=ArchiveRanking.named(s"archive-clause/${RuleIdentity.id.specSha256}/binary64-flat-v1",
    "-?(?:0|[1-9][0-9]{0,308})(?:\\.[0-9]{0,323}[1-9])?")
  private val maxPlaces=ArchiveSearchPolicy.maximumMatches

  def page(surface: Surface,reader: String,query: ArchiveQuery): Page = {
    surface match {
      case Surface.Table => ArchivePaging.page(query.limit)
      case Surface.Cards => ArchiveSearchPolicy.page(query.limit)
    }
    val parsed=ArchiveExpression.parse(query.expression)
    val route=if(surface==Surface.Cards) ArchiveClauses.route(query,parsed) else ClauseRoute.Statements
    val (ranking,relevance,texts)=route match {
      case ClauseRoute.Clauses(clauses) => (clauseRanking,true,clauses.map(_.text).distinct)
      case ClauseRoute.Statements => (listRanking,ArchiveExpression.relevanceOrdered(query,parsed),
        if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands)
    }
    val cursor=ArchivePaging.decode(query,reader,relevance,ranking)
    // Legacy column seek and the ranked timestamp decoder accept the same numeric spelling.
    // Reuse the callable check on the already-decoded key; keep the original column position.
    if(surface==Surface.Table && !relevance && ArchiveRows.numeric(query.sort)) cursor.foreach { position =>
      if(position.last.nonEmpty) {
        val numeric=ArchivePaging.relevanceCursor(query,reader,listRanking,"0",position.last,position.id)
        ArchivePaging.decode(query.copy(cursor=Some(numeric)),reader,true,listRanking)
      }
    }
    cursor.flatMap(_.relevanceScore).foreach { text =>
      try { if(ranking==listRanking) ScoreCodec.readDecimal(text) else ScoreCodec.readBinary64(text) }
      catch { case _: IllegalArgumentException | _: RetrievalError => throw DomainError("invalid","invalid archive score") }
    }
    Page(surface,query,parsed,route,cursor,texts)
  }

  private def batches(corpus: ValueCorpus,plans: List[(Int,MemberClause)]): List[Membership] =
    plans.grouped(MembersRequest.MaxClauses).map { batch =>
      Membership(corpus,batch.map(_._1).toVector,batch.map(_._2).toVector)
    }.toList

  def calls(page: Page): Calls = page.route match {
    case ClauseRoute.Statements =>
      val parsed=page.parsed
      val numbered=parsed.terms.zipWithIndex
      val folds=if(parsed.mode==SearchMode.Semantic) Nil else {
        val plans=numbered.map((term,i) => i -> MemberClause(LexicalRule.compileTerm(term.items.toVector),Vector.empty,Vector.empty))
        List(ValueCorpus.Publications,ValueCorpus.Heads).flatMap(batches(_,plans))
      }
      val windows=if(parsed.mode==SearchMode.Lexical) Nil else numbered.map { (term,i) =>
        Window(i,term.text,parsed.candidateFilter,RetrievalMode.Semantic,None,Vector.empty,HybridReach.Embedded)
      }
      Calls(folds,windows)
    case ClauseRoute.Clauses(clauses) =>
      val hybrid=page.parsed.mode==SearchMode.Hybrid
      val compiled=clauses.zipWithIndex.map { (c,i) =>
        val word=Option.when(hybrid)(LexicalRule.compileTerm(c.items.toVector))
        val excluded=c.excluded.toVector.sortBy(_.name).map(term => LexicalRule.compileTerm(term.items.toVector))
        val effective=word.filter(_.plan.effective)
        val window=Window(i,c.text,c.filter,if(hybrid) RetrievalMode.Hybrid else RetrievalMode.Semantic,
          word.map(_.plan),excluded,if(effective.isDefined) HybridReach.Every else HybridReach.Embedded)
        window -> effective.map(term => i -> MemberClause(term,excluded,Vector.empty))
      }
      Calls(batches(ValueCorpus.Heads,compiled.flatMap(_._2)),compiled.map(_._1))
  }

  /** Distinct nontrivial filters only, including present-empty results. A membership fold never needs ids. */
  def restrictions(calls: Calls)(ids: ArchiveExpression => QualifyingIds): Map[ArchiveExpression,QualifyingIds] =
    calls.windows.iterator.map(_.fields).filterNot(_==ArchiveExpression.True).distinct.map(f => f -> ids(f)).toMap

  def scope(reader: String,now: EpochSeconds): RetrievalScope = RetrievalScope(SourceAdmission.Reader(reader),Vector.empty,false,now,None)
  def members(batch: Membership,scope: RetrievalScope,remaining: ReadDeadline): MembersRequest =
    MembersRequest(scope,batch.corpus,batch.clauses,SourceOrder.Utf8,remaining)
  def rank(window: Window,scope: RetrievalScope,remaining: ReadDeadline): RankRequest = RankRequest(scope,window.mode,window.plan,
    window.excluded,window.reach,WordCandidates.BoundedPieces,SemanticWindow.Chunks,RankRequest.SemanticScan.Completed,
    SourceOrder.Utf8,maxPlaces,RankPage.WholeWindow,remaining)

  /** Seal the adapter side before invoking the consumer. The reader and time sample cannot be
    * overridden on individual calls. Check standing eagerly, even if a clause page needs no cut. */
  def scoped(reader: String,page: Page,unit: ReadUnit): Snapshot = {
    val admission=scope(reader,unit.now)
    val checked=Option.when(needsStanding(page)) {
      val verified=unit.semantic()
      new Windows {
        val standing=verified
        def rank(window: Window,ids: Option[QualifyingIds],vector: List[Double]): Ranked =
          unit.rank(ManifestArchiveRules.rank(window,admission,unit.remaining),ids,vector)
      }
    }
    new Snapshot {
      def fields: Fields=unit.fields
      def hydration: Hydration=unit.hydration
      val windows=checked
      def members[A](batch: Membership,initial: A)(append: (A,MemberRef) => A): A =
        unit.members(ManifestArchiveRules.members(batch,admission,unit.remaining),initial)(append)
    }
  }

  def words(batch: Membership,ref: MemberRef): Vector[Word] = ref.matches.map { hit =>
    val i=batch.indices.lift(hit.clause).getOrElse(mismatch())
    Word(i,batch.corpus,ref.source,ref.version,ref.publication,hit)
  }
  def countScope(page: Page): ArchiveTextScope = page.route match {
    case ClauseRoute.Statements if page.parsed.mode==SearchMode.Lexical || page.parsed.terms.isEmpty => ArchiveTextScope.ExactLexical
    case _ => ArchiveTextScope.BoundedCandidateSets
  }
  def needsStanding(page: Page): Boolean = countScope(page)==ArchiveTextScope.BoundedCandidateSets

  /** For one admitted raw head; field predicate receives the FULL tags, not the 32 on the wire. */
  def listMatches(parsed: ParsedArchiveExpression,readable: Boolean,row: ArchiveRow,matchedTerms: Set[Int]): Boolean =
    readable && parsed.expression.evaluate(name => matchedTerms(parsed.termIndex(name)),ArchiveRows.holds(_,row))

  private def mismatch(): Nothing = throw DomainError("projection","inconsistent archive selection")
  private def finite(n: Double): Double = if(n.isFinite) n else mismatch()
  def listScores(parsed: ParsedArchiveExpression,facts: Facts): Map[String,Decimal] = {
    val positive=ArchiveExpression.positiveTerms(parsed).toSet
    val wordRanks=facts.words.iterator.filter(w => positive(w.index)).map(w => w.index -> w.source).toSet.iterator.map((_,source) => source -> 1)
    val windowRanks=facts.candidates.filter(c => positive(c.index)).groupBy(_.index).valuesIterator.flatMap { window =>
      val minima=window.groupMapReduce(_.ref.source)(c => finite(c.ref.distance.getOrElse(mismatch())))(math.min).toVector.sortBy(_._2)
      var rank=0
      minima.indices.map { i =>
        if(i==0 || minima(i)._2!=minima(i-1)._2) rank=i+1
        minima(i)._1 -> rank
      }
    }
    (wordRanks++windowRanks).toVector.groupMap(_._1)(_._2).view.mapValues(ScoreCodec.archiveList).toMap.withDefaultValue(Decimal.ZERO)
  }
  val flatScore: Decimal=ScoreCodec.readDecimal(ScoreCodec.binary64(CandidatePolicy.reciprocal(1)))
  def pieceScore(score: Double,session: UUID,piece: UUID): Decimal =
    ArchiveClauseMerge.score(ScoreCodec.binary64(finite(score)),session,piece)
  def listCursor(q: ArchiveQuery,reader: String,score: Decimal,at: Option[String],id: UUID): String =
    ArchivePaging.relevanceCursor(q,reader,listRanking,ScoreCodec.decimal(score),at,id)
  def clauseCursor(q: ArchiveQuery,reader: String,last: ArchiveClauseSession): String =
    ArchivePaging.relevanceCursor(q,reader,clauseRanking,ScoreCodec.decimal(last.score),last.lastTimestamp,last.id)

  /** The row, installed pin and journal receipt are independent authority reads in this snapshot;
    * a carried slot is interpreted IN its serving generation. A head may have no manifest pin. */
  def bind(selected: Address,authority: Authority): Bound = {
    val view=authority.view
    if(!authority.authorized || selected!=authority.address || !selected.incarnation.live || selected.slot<0 || view.revision<=0) mismatch()
    selected.corpus match {
      case ValueCorpus.Heads =>
        if(view.generationId.nonEmpty || selected.version!=view.revision.toString || selected.id!=selected.slot.toString ||
          selected.publication.nonEmpty || authority.current.exists(_.version!=selected.version)) mismatch()
      case ValueCorpus.Publications =>
        val pin=ManifestPin(selected.version,selected.publication.getOrElse(mismatch()))
        if(!authority.current.contains(pin) || !authority.receipt.contains(pin) ||
          !view.generationId.exists(_.toString==selected.version.takeWhile(_!='.')) || authority.tieOrdinal.exists(_<0)) mismatch()
    }
    Bound(selected,view,authority.tieOrdinal)
  }
  def matchedView(row: ArchiveRow,positiveHead: Boolean,positivePiece: Boolean): Option[ContentView] =
    if(positivePiece) Some(row.publishedView.getOrElse(mismatch())) else Option.when(positiveHead)(row.head.view)

  def listPlaces(parsed: ParsedArchiveExpression,words: List[(Int,Bound)],semantic: List[(Int,Double,Bound)]): List[Place] = {
    val positives=ArchiveExpression.positiveTerms(parsed)
    val first=positives.flatMap { i =>
      words.find((index,ref) => index==i && ref.address.corpus==ValueCorpus.Publications).map { (_,ref) =>
        val term=parsed.terms(i)
        Place(ref,term.text,Some(LexicalRule.compileTerm(term.items.toVector)))
      }
    }.take(maxPlaces)
    val shown=first.map(_.ref.address.id).toSet
    // The list retains at most two semantic refs BEFORE word evidence is shown; never refill that cut.
    val retained=semantic.filter((i,_,_) => positives.contains(i)).sortBy { (i,d,ref) =>
      (finite(d),i,ref.tieOrdinal.isEmpty,ref.tieOrdinal,ref.address.id)
    }.take(maxPlaces)
    val rest=retained.filterNot((_,_,ref) => shown(ref.address.id)).take(maxPlaces-first.size).map((i,_,ref) => Place(ref,parsed.terms(i).text,None))
    first++rest
  }
  def clausePlaces(clauses: List[ArchiveClause],session: ArchiveClauseSession,pins: Map[(Int,UUID),Bound]): List[Place] =
    session.pieces.take(maxPlaces).map { piece =>
      val clause=clauses.lift(piece.clause).getOrElse(mismatch())
      val ref=pins.getOrElse((piece.clause,piece.id),mismatch())
      if(ref.address.session!=session.id || ref.address.id!=piece.id.toString || ref.tieOrdinal!=piece.ordinal) mismatch()
      Place(ref,clause.text,Option.when(piece.worded)(LexicalRule.compileTerm(clause.items.toVector)))
    }
  /** Before paying for any evidence: every selected source must be in THIS returned row's named view. */
  def checkPlaces(row: ArchiveRow,chosen: List[Place]): Unit =
    if(chosen.size>maxPlaces || chosen.exists { place =>
      val ref=place.ref
      ref.address.corpus!=ValueCorpus.Publications || ref.address.session!=row.head.id ||
        !row.matchedView.contains(ref.view) || !row.publishedView.contains(ref.view)
    }) mismatch()

  def places(place: Place,read: PieceRead,remaining: Int): List[ArchiveSourceMatch] = {
    val bound=place.ref
    if(remaining<1 || remaining>maxPlaces || bound.address.corpus!=ValueCorpus.Publications || bound.view.generationId.isEmpty) mismatch()
    val payload=read match {
      case PieceRead.Available(chunk) => chunk
      case PieceRead.Retired(ref) if ref==bound => throw DomainError("indexed-view-retired","indexed content view was retired")
      case PieceRead.Retired(_) => mismatch()
    }
    if(payload.sessionId!=bound.address.session || payload.id.toString!=bound.address.id || payload.spans.isEmpty) mismatch()
    def valid(span: Span): Unit = if(span.start<0 || span.end<=span.start) mismatch()
    place.word match {
      case Some(term) =>
        val span=payload.spans.head
        valid(span)
        if(payload.spans.size!=1 || payload.text.getBytes(UTF_8).length!=span.end-span.start) mismatch()
        val found=LexicalRule.witness(term,payload.text,span.start).fold(span)(s => Span(span.messageId,s.start.toInt,s.end.toInt))
        List(ArchiveSourceMatch(bound.view,found,ArchiveMatchKind.Literal,place.operand,None))
      case None => payload.spans.take(remaining).map { span =>
        valid(span)
        ArchiveSourceMatch(bound.view,span,ArchiveMatchKind.Semantic,place.operand,Some(payload.summary))
      }
    }
  }
}
