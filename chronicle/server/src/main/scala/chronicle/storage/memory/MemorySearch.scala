package chronicle.storage.memory

import chronicle.*

import chronicle.api.*
import io.circe.Json
import java.util.UUID

/** What is published of a session, as the in-memory indexes read it: the published view, the profile it was published
  * under, whether an explicit rebuild retired it and whether it is in the current passage format, what a read of the
  * session through the view is refused (the session reads' rule of views; none: it reads), the published revision as
  * it was stored, the generation's pieces in the order of their ordinals (those that have a search entry), and the
  * tags of the generation's pieces. */
final case class MemoryPublished(view: ContentView,profile: String,retired: Boolean,current: Boolean,refusal: Option[DomainError],request: IngestRequest,pieces: Vector[IndexedChunk],tags: List[String])
/** A session a reader may read, as the in-memory indexes read it in one reading of the archive: its head revision as
  * it was stored, every stored revision, whether its owner's indexing is on, the owner's target profile, what is
  * published of it as a reader of indexed content finds it (`indexed`: nothing while the owner's indexing is off), the
  * job of its head revision under the owner's target profile, shown as the status read shows a job, whether a retry
  * took that job since a start or a rebuild last queued it (`retried`: `ch_jobs.annotation_retry_epoch` above 0), and
  * the session's view as a read charges it (`viewBytes`: [[SessionReads]]). Each as the archive's session reads answer
  * of it. */
final case class MemoryHead(id: UUID,owner: String,revision: Int,request: IngestRequest,revisions: Map[Int,IngestRequest],indexing: Boolean,target: String,indexed: Option[MemoryPublished],job: Option[JobInfo],retried: Boolean,viewBytes: Long)
/** One reading of the archive for one read of an index: whether the reader is an enabled user, the reader's target
  * profile and whether its indexing is on, and the sessions the reader may read. */
final case class MemoryReading(enabled: Boolean,target: String,indexing: Boolean,heads: List[MemoryHead])

/** [[SearchIndex]] and [[ArchiveIndex]] over the in-memory archive ([[MemoryArchive]] mixes it in: one object, one lock,
  * every port), strict and written by hand. A read takes one reading of the archive under its lock ([[reading]]) and
  * answers from that alone, so a write that the read's own budget makes while it is charged is not in its answer; a
  * change of an owner's indexing during the read fails it, as the ports say: the read begins by reading the archive's
  * indexing epoch and ends by requiring it unchanged ([[AccessEpochs.requireIndexing]]).
  *
  * What the ports fix is applied from the backend-neutral definitions: visibility and the corpus, the filters
  * (SearchPolicy.validate, and SearchPolicy.microsecond for their times: a stored start that it does not place is no
  * start, and no read fails for one), the archive's fields, keys, orders and
  * cursor positions ([[ArchiveRows]]), lexical membership ([[ArchiveProjection.holds]]), literal evidence
  * ([[TextFold.position]], [[TextFold.occurrence]]), the place of an operand's words in a piece ([[WordRule.place]]),
  * the tag catalog ([[TagSearchPolicy]]), facet and hit order
  * ([[SearchPolicy]]), the cursor formats ([[ArchivePaging]]), the charges ([[ReadBudget.bytes]], [[JsonUtf8Size]]).
  *
  * What a backend defines (owner decision Q254) is this index's own:
  *
  *  - '''The lexical language of search, `words`.''' A word is a longest run of letters and digits of a text's fold
  *    ([[TextFold.fold]]); everything else separates words. A piece's document is its text, its summary and its tags. A
  *    piece matches a text when every word of the text is a word of its document; its lexical score is the number of
  *    its document's words that are words of the text. No stemming, no stop words, no syntax: quotes, `OR` and `-` are
  *    separators or words. The empty text matches every piece with score 0; a text without a word matches none.
  *  - '''The archive's language of words, the same `words`.''' In `Hybrid` mode a term's words select a session
  *    whose owner's indexing is on when every word of every item of the term is a word of the document of one piece of
  *    its publication, or of one metadata value of its head ([[ArchiveProjection.metadataValues]]). No phrase (a quoted
  *    item asks for its words like any other), no stemming, no stop words, no cut at a change of case; a term without a
  *    word selects nothing by words. With no stop word, the word match asks for every item that has a word: the
  *    place of a term is that of the first such item, in typed order, that stands in its piece as typed.
  *  - '''The scores of search.''' Lexical: the lexical score. Semantic: one less the cosine distance. Hybrid: the
  *    reciprocal of 60 plus the piece's rank by distance in the window, plus, for a piece that matches the text, the
  *    reciprocal of 60 plus its rank by lexical score.
  *  - '''The archive's ranking, [[MemorySearch.ranking]].''' A row's score is the number of pairs of a term that
  *    is not negated and a leg (the literal in `Lexical` mode, the words in `Hybrid`; the window) that selected the
  *    row: a whole number, not a sum of reciprocal ranks. (The rule keeps the name it had when every item was an
  *    operand: no cursor of this index outlives a test.)
  *    How near a piece is does not order rows.
  *  - '''A search by clauses, [[MemorySearch.searchRanking]]''' (ArchiveClauses.route;
  *    docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 6.7). A clause's candidates are scored by the one
  *    function that scores a search's ([[scoredPieces]]), in the language `words`, over the heads whose owner's
  *    indexing is on, that have a publication and whose row passes the clause's fields: in `Semantic` its window; in
  *    `Hybrid` its window and its best pieces that hold every word of the clause's text, of every admitted
  *    publication whatever its profile (the wider reach: a piece without a vector of a compatible profile is scored
  *    by its lexical part alone), without the pieces that hold every word of an excluded term. It has no bound of
  *    the matches. In `Hybrid` a head whose owner's indexing is on and whose row passes the clause's fields is the
  *    clause's metadata match when ONE of its metadata values holds every word of the clause's text and none holds
  *    every word of an excluded term: such a session has at least the flat score, the reciprocal of 61. A session's
  *    score is the largest of its pieces' scores and the flat one; a cursor carries its decimal text.
  *  - '''A semantic window is exact.''' Every qualifying piece is compared with the vector; the window is the nearest
  *    ones, pieces of equal distance by session, ordinal and id. It is never short, so no read fails for it.
  *
  * What it charges for the page of `sourceSearch`, the rows a backend selects by its own layout, is the JSON of each
  * returned row (with the tags the row carries, [[ArchiveRows.shown]]) and, for a cursor's anchor, the key read again;
  * PostgreSQL charges the rows of its page relation. */
trait MemorySearch extends SearchIndex with ArchiveIndex { this: AccessEpochs =>
  protected def locked[A](work: => A): A
  /** The configuration of the archive's process, of which a search reads the dimensions of the embedding space: a
    * query's vector and a piece's are of that many, as PostgresSearch and PostgresArchiveIndex take them from the
    * configuration of their own process (SearchPolicy.vector, SearchPolicy.dimensions). */
  protected def searchConfig: Config
  protected def searchCatalog: IndexProfileCatalog
  /** The stored form of the vectors of the embedding space of the archive's process, by which a query's vector is
    * compared with a piece's (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R15, SV.R24). */
  protected def searchStored: StoredVector
  /** The embedding space of a registered profile (`ch_index_profiles`); none for a profile that is not registered. */
  protected def registeredSpace(profile: String): Option[String]
  /** One reading of the archive for `reader`. */
  protected def reading(reader: String): MemoryReading

  import MemorySearch.*
  val ranking: ArchiveRanking = MemorySearch.ranking
  val searchRanking: ArchiveRanking = MemorySearch.searchRanking

  /** A read over one reading; `unavailable` when an owner's indexing was switched while it ran (IndexedRead): when the
    * archive's indexing epoch is no longer the one the read began with. */
  private def read[A](reader: String)(answer: MemoryReading => A): A = locked {
    val observed=indexing()
    val result=answer(reading(reader))
    requireIndexing(observed)
    result
  }
  /** The profile of the archive's process (IndexProfileCatalog.preferred), whose embedding space is the configured one. */
  private def deployment: IndexProfile = searchCatalog.preferred
  private def compatible(profile: String): Boolean = registeredSpace(profile).contains(deployment.embedding.id)
  /** IndexProfiles.visible: whether a session that the index shows the reader has an owner whose target, or a
    * publication whose profile, is not registered; and the three counts of [[embeddingProgress]]. A session that is
    * published under another embedding space is pending while its owner targets the deployment's profile, the job of
    * its head under that profile is Queued or Running, and it waits to be embedded again as it stands
    * (IndexProfiles.asItStands): its published revision is its head, and no retry took that job. */
  private def visible(state: MemoryReading): (Boolean,EmbeddingProgress) = {
    val shown=state.heads.filter(_.indexing)
    val unknown=shown.exists(head => registeredSpace(head.target).isEmpty || head.indexed.exists(published => registeredSpace(published.profile).isEmpty))
    val (embedded,others)=shown.filter(_.indexed.exists(published => registeredSpace(published.profile).nonEmpty)).partition(_.indexed.exists(published => compatible(published.profile)))
    val (pending,waiting)=others.partition(head => head.target==deployment.profile && head.job.exists(job => job.state==JobState.Queued || job.state==JobState.Running) &&
      head.indexed.exists(_.view.revision==head.revision) && !head.retried)
    (unknown,EmbeddingProgress(embedded.size,pending.size,waiting.size))
  }
  /** What a semantic leg needs of the reader and of what the index shows it (IndexProfiles.semantic). */
  private def semantic(state: MemoryReading): Unit = {
    Check(state.enabled,"unauthorized","owner disabled")
    if(state.indexing) Check(registeredSpace(state.target).nonEmpty,"unavailable","index profile has no verified descriptor")
    val (unknown,progress)=visible(state)
    Check(!unknown,"unavailable","visible publications or owner targets have an unknown or incompatible embedding profile")
    Check(progress.pending==0,"embedding-change",Application.embeddingChange(progress.embedded,progress.pending))
  }
  def embeddingProgress(reader: String): EmbeddingProgress = read(reader) { state =>
    Check(state.enabled,"unauthorized","owner disabled")
    visible(state)._2
  }
  private def queryVector(vector: Option[List[Double]]): List[Double] = compared(vector.getOrElse(throw DomainError("unavailable","query embedding unavailable")))
  /** A query's vector as it is compared with the stored ones, checked as the port says. In a space of the form
    * `piece`: as it was given. In one of the form `text`: scaled to unit length and rounded as the stored type
    * rounds, by the one function of the server (StoredVector.Text.query). */
  private def compared(values: List[Double]): List[Double] = searchStored match {
    case StoredVector.Piece => SearchPolicy.vector(values,searchConfig); values
    case text: StoredVector.Text => text.query(values).toList.map(_.toDouble)
  }
  /** The corpus of search: the sessions of the reading whose owner's indexing is on and that have a publication. */
  private def corpus(state: MemoryReading): List[(MemoryHead,MemoryPublished)] = state.heads.flatMap(head => head.indexed.map(head -> _))
  private def sessionTags(published: MemoryPublished): List[String] = (published.request.metadata.tags++published.tags).distinct
  /** A filter's time bounds, `after` and `before`, as the port compares them ([[SearchPolicy.microsecond]]). */
  private final case class TimeBounds(after: Option[Long],before: Option[Long])
  /** The time bounds of a filter that [[SearchPolicy.validate]] admitted: each is of the domain of the port's rule. */
  private def timeBounds(filter: SearchFilter): TimeBounds = {
    def bound(text: Option[String]): Option[Long] = text.map(value => SearchPolicy.microsecond(value).getOrElse(throw DomainError("internal","a time bound that the filter's validation admitted is not placed")))
    TimeBounds(bound(filter.after),bound(filter.before))
  }
  /** Whether a session of the corpus passes `filter`, whose time bounds are `times`. A stored start that the port's
    * rule does not place is no start ([[SearchIndex]], ''Times''): the session passes no time bound, as one without
    * a start passes none. */
  private def passes(filter: SearchFilter,times: TimeBounds,published: MemoryPublished): Boolean = {
    val metadata=published.request.metadata
    def timed: Boolean = (times.after.isEmpty && times.before.isEmpty) || {
      val started=metadata.startedAt.flatMap(SearchPolicy.microsecond)
      times.after.forall(bound => started.exists(_>=bound)) && times.before.forall(bound => started.exists(_<=bound))
    }
    filter.project.forall(metadata.project.contains) && filter.gitBranch.forall(metadata.gitBranch.contains) && timed &&
      { val tags=sessionTags(published).toSet; filter.tags.forall(tags) }
  }
  /** PassageStorage.requireCurrentPublications. */
  private def requireCurrent(state: MemoryReading): Unit =
    Check(corpus(state).forall((_,published) => published.retired || published.current),"unavailable","a visible publication is not in the current passage format")
  /** What a reader of a publication's content is refused: what the session reads refuse of its view. */
  private def readable(published: MemoryPublished): Unit = published.refusal.foreach(throw _)
  private def info(head: MemoryHead,view: ContentView,stored: IngestRequest): SessionInfo =
    SessionInfo(view,head.id,head.owner,head.revision,head.indexed.map(_.view.revision),stored.metadata,stored.source,stored.completion,stored.redacted)
  private def infoBytes(session: SessionInfo): Long = ReadBudget.bytes(Json.obj("owner"->Json.fromString(session.ownerId),"revision"->Json.fromInt(session.revision),
    "indexed"->session.indexedRevision.fold(Json.Null)(Json.fromInt),"metadata"->Wire.encode(Metadata.codecJson,session.metadata),"source"->Wire.encode(SourceIdentity.codecJson,session.source),
    "completion"->Json.fromString(session.completion.toString),"redacted"->Json.fromBoolean(session.redacted)))

  // Search.
  private final case class Candidate(head: MemoryHead,published: MemoryPublished,ordinal: Int,piece: IndexedChunk,lexical: Option[Double],distance: Double)
  private val candidateOrder: Ordering[Candidate] = Ordering.by((candidate: Candidate) => (candidate.head.id.toString,candidate.ordinal,candidate.piece.chunk.id.toString))
  /** The sessions of the reading that carry the producer's session id `id`, as the rule of names reads them. */
  private def carrying(state: MemoryReading,id: String): List[ProducerSession] =
    state.heads.filter(_.request.source.producerSessionId==id).map(head => ProducerSession(head.id,head.owner,head.request.source.subagentId))
  /** The sessions a scope names among the reading's (SearchIndex, ''Scope''); None: no scope. */
  private def scoped(state: MemoryReading,reader: String,scope: SessionScope): Option[Set[UUID]] = Option.when(!scope.isEmpty) {
    SessionScopePolicy.validate(scope)
    val readable=state.heads.map(_.id).toSet
    val sessions=scope.sessionIds.filter(readable).toSet++scope.producerSessionIds.flatMap(id => SessionScopePolicy.named(reader,carrying(state,id)).map(_.id))
    SessionScopePolicy.bounded(sessions.size)
    sessions
  }
  def producerSessions(reader: String,producerSessionId: String,readBudget: ReadBudget): List[ProducerSession] = {
    SessionScopePolicy.validateProducerId(producerSessionId)
    val names=locked(SessionScopePolicy.named(reader,carrying(reading(reader),producerSessionId)).sortBy(_.id.toString))
    SessionScopePolicy.lookupBounded(names.size)
    names
  }
  /** The scored candidates of one text over the sessions `admitted`, each with what is published of it: the one
    * function of a search ([[search]]) and of a clause of a search by clauses ([[searchByClauses]]). `wanted`: the
    * text's vector as it is compared; none is read in `Lexical` mode. `text`: the text in the language `words`.
    * `typed`: the text is not empty. `Lexical`: every piece that matches the text, with its lexical score.
    * `Semantic`: the window, at most [[SearchPolicy.candidatesPerLeg]] pieces nearest to the vector among the pieces
    * that have a vector of a compatible profile, each with one less its distance. `Hybrid`: the window and at most
    * as many pieces that match the text best, with the reciprocal ranks of the two. There is no bound of the
    * matches: the best are added whatever their number.
    *
    * `reach`: the pieces that the word part of `Hybrid` takes, as the product's retrieval of pieces names it
    * ([[WordReach]]). `Embedded`: those that have a vector of a compatible profile. `Every`: every piece of the
    * admitted sessions; one without such a vector has no distance, takes no place among the ranks by distance and
    * is scored by its lexical part alone. In `Semantic` mode such a piece is no candidate under either reach.
    *
    * `excluded`: the pieces that are in no result (a clause's excluded terms): they are dropped from the window and
    * from the matches after both are taken, none is fetched in their place, and the ranks of the others are numbered
    * without them. */
  private def scoredPieces(admitted: List[(MemoryHead,MemoryPublished)],mode: SearchMode,wanted: List[Double],text: SearchWords.Query,typed: Boolean,reach: WordReach,excluded: IndexedChunk => Boolean): List[(Candidate,Double)] = {
    val lexicalMode=mode==SearchMode.Lexical
    val pieces=for { (head,published) <- admitted; (piece,ordinal) <- published.pieces.zipWithIndex }
      yield Candidate(head,published,ordinal,piece,text.score(document(piece.chunk)),if(lexicalMode) 0.0 else distance(piece.vector,wanted))
    val limit=SearchPolicy.candidatesPerLeg
    def embedded(candidate: Candidate): Boolean = candidate.piece.vector.size==searchConfig.embedding.dimensions && compatible(candidate.published.profile)
    mode match {
      case SearchMode.Lexical => pieces.collect { case candidate if candidate.lexical.nonEmpty && !excluded(candidate.piece) => candidate -> candidate.lexical.get }
      case _ =>
        val vectors=pieces.filter(embedded)
        val window=vectors.sortBy(candidate => (candidate.distance,candidate))(using Ordering.Tuple2(using Ordering.Double.TotalOrdering,candidateOrder)).take(limit)
        if(mode==SearchMode.Semantic) window.filterNot(candidate => excluded(candidate.piece)).map(candidate => candidate -> (1.0-candidate.distance)) else {
          val reached=reach match { case WordReach.Embedded => vectors; case WordReach.Every => pieces }
          val matching=if(!typed) Nil else reached.filter(_.lexical.nonEmpty).sortBy(candidate => (-candidate.lexical.get,candidate))(using Ordering.Tuple2(using Ordering.Double.TotalOrdering,candidateOrder)).take(limit)
          val candidates=(window++matching).distinctBy(_.piece.chunk.id).filterNot(candidate => excluded(candidate.piece))
          val byDistance=candidates.filter(embedded).sortBy(candidate => (candidate.distance,candidate))(using Ordering.Tuple2(using Ordering.Double.TotalOrdering,candidateOrder)).zipWithIndex.map((candidate,rank) => candidate.piece.chunk.id -> (rank+1)).toMap
          val credited=candidates.filter(candidate => typed && candidate.lexical.nonEmpty)
          val byText=credited.sortBy(candidate => (-candidate.lexical.get,candidate))(using Ordering.Tuple2(using Ordering.Double.TotalOrdering,candidateOrder)).zipWithIndex.map((candidate,rank) => candidate.piece.chunk.id -> (rank+1)).toMap
          candidates.map(candidate => candidate -> (byDistance.get(candidate.piece.chunk.id).fold(0.0)(reciprocal)+byText.get(candidate.piece.chunk.id).fold(0.0)(reciprocal)))
        }
    }
  }
  def search(reader: String,q: SearchQuery,scope: SessionScope,vector: Option[List[Double]],readBudget: ReadBudget): SearchResult = read(reader) { state =>
    SearchPolicy.validateQuery(q,false)
    val lexicalMode=q.mode==SearchMode.Lexical
    if(!lexicalMode) semantic(state)
    // As PostgresSearch: a malformed scope, then a malformed filter, is refused before the scope is resolved and bounded.
    SessionScopePolicy.validate(scope); SearchPolicy.validate(q.filter)
    val within=scoped(state,reader,scope)
    val wanted=if(lexicalMode) Nil else queryVector(vector)
    val times=timeBounds(q.filter)
    val text=Words.query(q.query)
    val admitted=corpus(state).filter((head,published) => within.forall(_(head.id)) && passes(q.filter,times,published))
    // The agents' door: the pieces of a compatible profile alone, and no exclusion (a `-x` is part of its text).
    val scored=scoredPieces(admitted,q.mode,wanted,text,q.query.nonEmpty,WordReach.Embedded,_ => false)
    // A session's hit is its best scored piece, of equal ones the first by ordinal.
    val sessions=scored.groupBy(_._1.head.id).values.map(_.minBy((candidate,score) => (-score,candidate))(using Ordering.Tuple2(using Ordering.Double.TotalOrdering,candidateOrder))).toList
      .sortBy((candidate,score) => (-score,candidate.head.id.toString))(using Ordering.Tuple2(using Ordering.Double.TotalOrdering,Ordering.String))
    val total=sessions.size
    val page=sessions.slice(q.offset,q.offset+q.limit)
    def reference(row: Option[(Candidate,Double)]): Long = JsonUtf8Size(Json.obj("total"->Json.fromInt(total),
      "id"->row.fold(Json.Null)((candidate,_) => Json.fromString(candidate.piece.chunk.id.toString)),
      "generation"->row.flatMap(_._1.published.view.generationId).fold(Json.Null)(id => Json.fromString(id.toString)),
      "session_id"->row.fold(Json.Null)((candidate,_) => Json.fromString(candidate.head.id.toString)),
      "revision"->row.fold(Json.Null)((candidate,_) => Json.fromInt(candidate.published.view.revision)),
      "score"->row.fold(Json.Null)((_,score) => Json.fromDoubleOrNull(score))))
    readBudget.admit(if(page.isEmpty) reference(None) else page.map(row => reference(Some(row))).sum)
    page.foreach { (candidate,_) => readBudget.admit(candidate.head.viewBytes); readable(candidate.published) }
    val hits=page.map { (candidate,score) => SearchHit(info(candidate.head,candidate.published.view,candidate.published.request),List(candidate.piece.chunk.copy(score=score)),score) }
    readBudget.admit(hits.map(hit => infoBytes(hit.session)).sum+page.map((candidate,_) => ReadBudget.bytes(Json.obj("id"->Json.fromString(candidate.piece.chunk.id.toString),"value"->Wire.encode(Chunk.codecJson,candidate.piece.chunk)))).sum)
    val exact=lexicalMode
    SearchResult(hits,total,if(exact) SearchCountScope.ExactMatches else SearchCountScope.CandidateWindow,if(exact) None else Some(SearchPolicy.rankingLimit(q.mode)))
  }
  /** A field's values with the count of distinct sessions that have each. */
  private def counted(values: List[(UUID,String)]): List[(String,Int)] = values.distinct.groupMapReduce(_._2)(_ => 1)(_+_).toList
  def facets(reader: String,f: SearchFilter,scope: SessionScope,readBudget: ReadBudget): FacetsResult = read(reader) { state =>
    requireCurrent(state)
    // As PostgresSearch: a malformed scope, then a malformed filter, is refused before the scope is resolved and bounded.
    SessionScopePolicy.validate(scope); SearchPolicy.validate(f)
    val within=scoped(state,reader,scope)
    val times=timeBounds(f)
    val selected=corpus(state).filter((head,published) => within.forall(_(head.id)) && passes(f,times,published))
    def field(values: List[(UUID,String)]): List[Facet] = counted(values).map(Facet.apply).sorted(using SearchPolicy.facetOrder).take(SearchPolicy.facetValuesPerField)
    val fields=List(
      field(selected.flatMap((head,published) => published.request.metadata.project.map(head.id -> _))),
      field(selected.flatMap((head,published) => published.request.metadata.gitBranch.map(head.id -> _))),
      field(selected.flatMap((head,published) => sessionTags(published).map(head.id -> _))))
    readBudget.admit(fields.zipWithIndex.flatMap((values,kind) => values.zipWithIndex.map { (facet,index) =>
      ReadBudget.bytes(Json.obj("kind"->Json.fromInt(kind),"ordinal"->Json.fromInt(index+1),"value"->Json.fromString(facet.value),"n"->Json.fromInt(facet.count)))
    }).sum)
    FacetsResult(fields(0),fields(1),fields(2))
  }
  def tags(reader: String,q: TagSearchQuery,readBudget: ReadBudget): List[Facet] = {
    TagSearchPolicy.validate(q); SearchPolicy.validate(q.filter); SessionScopePolicy.validate(q.scope)
    read(reader) { state =>
      requireCurrent(state)
      val within=scoped(state,reader,q.scope)
      val times=timeBounds(q.filter)
      val all=counted(corpus(state).filter((head,published) => within.forall(_(head.id)) && passes(q.filter,times,published)).flatMap((head,published) => sessionTags(published).map(head.id -> _)))
      val page=all.filter((tag,_) => TagSearchPolicy.matches(tag,q.query) && q.afterTag.forall(position => TagSearchPolicy.order.gt(tag,position)))
        .sortBy(_._1)(using TagSearchPolicy.order).take(q.limit).map((tag,count) => Facet(tag,TagSearchPolicy.count(count.toLong)))
      readBudget.admit(page.map(facet => ReadBudget.bytes(Json.obj("value"->Json.fromString(facet.value),"n"->Json.fromInt(facet.count)))).sum)
      page
    }
  }

  // The archive.
  /** A head as a row of the archive, without the row's evidence (`matchedView`) and with all of its session's tags: the
    * row the port's rules of a field and of a key are applied to ([[ArchiveRows.holds]], [[ArchiveRows.key]]). */
  private def row(head: MemoryHead): ArchiveRow = {
    val request=head.request
    val session=SessionInfo(ContentView(head.revision,None),head.id,head.owner,head.revision,head.indexed.map(_.view.revision),request.metadata,request.source,request.completion,request.redacted)
    ArchiveRow(session,head.indexed.map(_.view),None,ArchiveProjection.latest(request.metadata,request.messages.iterator).map(_.toString),request.messages.size,
      ArchiveRows.tags(request.metadata.tags++head.indexed.toList.flatMap(_.tags)),head.job,head.indexed.map(_ => PassageFormat.ContextAwareProblems))
  }
  /** A row as a page returns it: its publication must be in the current passage format (PostgresArchiveIndex.row), and
    * of its session's tags it carries the first [[ArchiveRows.shownTags]] ([[ArchiveRows.shown]]). */
  private def delivered(head: MemoryHead,value: ArchiveRow): ArchiveRow = {
    Check(head.indexed.forall(_.current),"projection","published generation is not in the current passage format")
    value.copy(tags=ArchiveRows.shown(value.tags))
  }
  /** A page row with what its evidence is read from. A term is known by its place in the expression's terms.
    * `witnesses`: the row's pieces in the windows of the terms that are not negated, the nearest first, at most
    * ArchiveSearchPolicy.maximumMatches of them. `words`: for the terms that are not negated, in their order, the
    * first piece of the row's publication that the term's words select, at most as many. */
  private final case class PageRow(head: MemoryHead,value: ArchiveRow,score: Int,witnesses: List[(Int,IndexedChunk)],words: List[(Int,IndexedChunk)])
  private final case class Page(result: ArchiveResult,rows: List[PageRow])
  private def page(state: MemoryReading,reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],budget: Option[ReadBudget]): Page = {
    ArchivePaging.page(query.limit)
    val terms=parsed.terms.toVector
    val bounded=parsed.mode!=SearchMode.Lexical && terms.nonEmpty
    if(bounded) semantic(state)
    val ranked=ArchiveExpression.relevanceOrdered(query,parsed)
    val position=ArchivePaging.decode(query,reader,ranked,ranking).map(resolve(state,query,_,budget))
    val lexical=parsed.mode==SearchMode.Lexical; val worded=parsed.mode==SearchMode.Hybrid; val windowed=parsed.mode!=SearchMode.Lexical
    val rows=state.heads.map(head => head -> row(head))
    // What each term retrieved, by the term's place in `terms`: the heads that hold it (in `Lexical` mode a term is one
    // item), the sessions its words select (each with the first piece of its publication that they select, if one
    // does), and the pieces of its window by session. A term's words are the words of all its items: one piece, or one
    // metadata value, has to hold every one of them. A term's vector is found by its text.
    val literal: Vector[Set[UUID]] = if(!lexical) Vector.empty else terms.map { term =>
      state.heads.filter(head => head.indexing && ArchiveProjection.holds(head.request.metadata,head.request.source,head.request.messages.iterator,term.text)).map(_.id).toSet
    }
    val words: Vector[Map[UUID,Option[IndexedChunk]]] = if(!worded) Vector.empty else terms.map { term =>
      state.heads.filter(_.indexing).flatMap { head =>
        val piece=head.indexed.flatMap(_.pieces.find(piece => Words.holds(document(piece.chunk),term.text)))
        Option.when(piece.nonEmpty || ArchiveProjection.metadataValues(head.request.metadata,head.request.source).exists(Words.holds(_,term.text)))(head.id -> piece)
      }.toMap
    }
    val windows: Vector[Map[UUID,List[(Double,Int,IndexedChunk)]]] = if(!windowed) Vector.empty else terms.map { term =>
      val wanted=compared(vectors.find(_.operand==term.text).getOrElse(throw DomainError("unavailable","query embedding unavailable")).values)
      val qualifying=for {
        (head,value) <- rows; published <- head.indexed.toList
        if compatible(published.profile) && parsed.candidateFilter.evaluate(_ => throw DomainError("query","text in candidate metadata restriction"),ArchiveRows.holds(_,value))
        (piece,ordinal) <- published.pieces.zipWithIndex if piece.vector.size==searchConfig.embedding.dimensions
      } yield (distance(piece.vector,wanted),head.id,ordinal,piece)
      val window=qualifying.sortBy((near,session,ordinal,piece) => (near,session.toString,ordinal,piece.chunk.id.toString))(using Ordering.Tuple4(using Ordering.Double.TotalOrdering,Ordering.String,Ordering.Int,Ordering.String)).take(SearchPolicy.candidatesPerLeg)
      window.groupMap(_._2)((near,_,ordinal,piece) => (near,ordinal,piece))
    }
    def held(term: Int,id: UUID): Boolean = (lexical && literal(term)(id)) || (worded && words(term).contains(id))
    def piece(term: Int,id: UUID): Option[IndexedChunk] = if(worded) words(term).get(id).flatten else None
    def near(term: Int,id: UUID): Boolean = windowed && windows(term).contains(id)
    val positives=ArchiveExpression.positiveTerms(parsed)
    val matched=rows.filter((head,value) => parsed.expression.evaluate(name => { val term=parsed.termIndex(name); held(term,head.id) || near(term,head.id) },ArchiveRows.holds(_,value))).map { (head,value) =>
      val literally=positives.exists(held(_,head.id)); val nearly=positives.exists(near(_,head.id))
      val pieces=positives.flatMap(term => piece(term,head.id).map(term -> _))
      val view=if(nearly || pieces.nonEmpty) value.publishedView else if(literally) Some(value.head.view) else None
      val candidates=for { term <- positives if windowed; (distance,ordinal,piece) <- windows(term).getOrElse(head.id,Nil) } yield (distance,term,ordinal,piece)
      val witnesses=candidates.sortBy((distance,operand,ordinal,piece) => (distance,operand,ordinal,piece.chunk.id.toString))(using Ordering.Tuple4(using Ordering.Double.TotalOrdering,Ordering.Int,Ordering.Int,Ordering.String)).take(ArchiveSearchPolicy.maximumMatches).map((_,operand,_,piece) => operand -> piece)
      PageRow(head,value.copy(matchedView=view),positives.count(held(_,head.id))+positives.count(near(_,head.id)),witnesses,pieces.take(ArchiveSearchPolicy.maximumMatches))
    }
    val column=ArchiveRows.ordering(query.sort,query.direction)
    val recency=ArchiveRows.ordering(ArchiveSort.LastTimestamp,SortDirection.Desc)
    val ordered=if(ranked) matched.sortWith((left,right) => left.score>right.score || (left.score==right.score && recency.lt(left.value,right.value))) else matched.sortBy(_.value)(using column)
    val remaining=position match {
      case None => ordered
      case Some(cursor) if ranked =>
        val score=cursor.relevanceScore.getOrElse(throw DomainError("internal","missing ranked archive cursor score")).toInt
        ordered.filter(candidate => candidate.score<score || (candidate.score==score && ArchiveRows.after(ArchiveSort.LastTimestamp,SortDirection.Desc,cursor.last,cursor.id)(candidate.value)))
      case Some(cursor) =>
        if(ArchiveRows.numeric(query.sort)) cursor.last.foreach(last => Check(last.matches("-?[0-9]{1,19}(\\.[0-9]{1,9})?"),"invalid","invalid numeric archive cursor"))
        ordered.filter(candidate => ArchiveRows.after(query.sort,query.direction,cursor.last,cursor.id)(candidate.value))
    }
    val fetched=remaining.take(query.limit+1).map(candidate => candidate.copy(value=delivered(candidate.head,candidate.value)))
    // The rows this index selects for a page, the lookahead included: each as the JSON of the row it returns.
    budget.foreach(_.admit(JsonUtf8Size(Json.obj("total"->Json.fromLong(matched.size.toLong)))+fetched.map(candidate => ReadBudget.bytes(Json.obj("row"->Wire.encode(ArchiveRow.codecJson,candidate.value)))).sum))
    val values=fetched.take(query.limit)
    val next=if(fetched.size>query.limit) values.lastOption.map { last =>
      if(ranked) ArchivePaging.relevanceCursor(query,reader,ranking,last.score.toString,ArchiveRows.key(ArchiveSort.LastTimestamp,last.value).map(_.text),last.value.head.id)
      else ArchivePaging.cursor(query,reader,ArchiveRows.key(query.sort,last.value).map(_.text),last.value.head.id,last.value.head.view.revision)
    } else None
    Page(ArchiveResult(values.map(_.value),matched.size.toLong,next,if(bounded) ArchiveTextScope.BoundedCandidateSets else ArchiveTextScope.ExactLexical,if(bounded) Some(SearchPolicy.candidatesPerLeg) else None,ranked),values)
  }
  /** A cursor's anchor read again (PostgresArchiveIndex.resolve): the key of the cursor's session at the anchor's
    * revision, if the reader may still read the session and it still has that revision. */
  private def resolve(state: MemoryReading,query: ArchiveQuery,position: ArchiveCursor,budget: Option[ReadBudget]): ArchiveCursor = position.anchor match {
    case None => position
    case Some(anchor) =>
      val stored=state.heads.find(_.id==position.id).flatMap(head => head.revisions.get(anchor.revision).map(head -> _))
      val key=stored.map { (head,request) =>
        ArchiveRows.key(query.sort,row(head.copy(request=request))).map(_.text)
      }
      budget.foreach(_.admit(key.fold(0L)(value => ReadBudget.bytes(Json.obj("sort_value"->value.fold(Json.Null)(Json.fromString))))))
      position.copy(last=RevisionSortAnchor.resolve(anchor,key.getOrElse(throw DomainError("conflict","sort cursor anchor unavailable; restart query"))),anchor=None)
  }
  def browse(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector]): ArchiveResult =
    read(reader)(state => page(state,reader,query,parsed,vectors,None).result)
  def sourceSearch(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],readBudget: ReadBudget): ArchiveSearchResult = {
    ArchiveSearchPolicy.page(query.limit)
    val bounded=ArchiveSearchPolicy.budget(readBudget)
    ArchiveClauses.route(query,parsed) match {
      case ClauseRoute.Clauses(clauses) => searchByClauses(reader,query,parsed,clauses,vectors,bounded)
      case ClauseRoute.Statements => read(reader) { state =>
        val selected=page(state,reader,query,parsed,vectors,Some(bounded))
        val positives=ArchiveExpression.positiveTerms(parsed).map(term => parsed.terms(term).text)
        val evidence=selected.rows.map(candidate => ArchiveSearchEvidence(candidate.head.id,witnesses(candidate,parsed,positives,bounded)))
        ArchiveSearchPolicy.result(ArchiveSearchResult(selected.result,evidence))
      }
    }
  }
  /** A piece that a clause found: the clause's place, the piece as [[scoredPieces]] scored it for the clause, and
    * whether it holds the clause's words (`Hybrid` alone: by meaning a clause has no word part). */
  private final case class ClausePiece(clause: Int,candidate: Candidate,score: Double,worded: Boolean)
  /** A session of the merge: its row, its score and its pieces, each once, the best first. */
  private final case class ClauseSession(head: MemoryHead,value: ArchiveRow,score: Double,pieces: List[ClausePiece])
  /** A score as a cursor carries it: its shortest decimal text, written without an exponent. */
  private def decimal(score: Double,session: UUID): String =
    try new java.math.BigDecimal(java.lang.Double.toString(score)).toPlainString catch { case _: NumberFormatException => throw DomainError("projection",s"the score of session $session is no finite number") }
  /** A search that is answered by clauses (the port's [[ArchiveIndex.sourceSearch]]; the product's
    * PostgresArchiveIndex.searchByClauses). A cursor of another reader, expression, order or ranking is refused
    * before the archive is read; then what a semantic leg needs of the reader, and the vector of each clause's text.
    * A request whose every clause was dropped is answered empty after those. */
  private def searchByClauses(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,clauses: List[ArchiveClause],vectors: List[ArchiveVector],budget: ReadBudget): ArchiveSearchResult = {
    val position=ArchivePaging.decode(query,reader,true,searchRanking)
    read(reader) { state =>
      semantic(state)
      val hybrid=parsed.mode==SearchMode.Hybrid
      val wanted=clauses.map(clause => compared(vectors.find(_.operand==clause.text).getOrElse(throw DomainError("unavailable","query embedding unavailable")).values))
      val rows=state.heads.map(head => head -> row(head))
      def passes(clause: ArchiveClause,value: ArchiveRow): Boolean = clause.filter.evaluate(_ => throw DomainError("internal","a text among the fields of a clause"),ArchiveRows.holds(_,value))
      // Each clause's candidates: over the heads whose owner's indexing is on, that have a publication and pass its fields.
      val found=clauses.zip(wanted).zipWithIndex.flatMap { case ((clause,vector),place) =>
        val admitted=rows.collect { case (head,value) if head.indexed.nonEmpty && passes(clause,value) => head -> head.indexed.get }
        val worded=hybrid && Words.of(clause.text).nonEmpty
        scoredPieces(admitted,parsed.mode,vector,Words.query(clause.text),true,if(worded) WordReach.Every else WordReach.Embedded,piece => clause.excluded.exists(term => Words.holds(document(piece.chunk),term.text)))
          .map((candidate,score) => ClausePiece(place,candidate,score,hybrid && candidate.lexical.nonEmpty))
      }.groupBy(_.candidate.head.id)
      // The heads that a metadata value selects for a clause: in `Hybrid` alone.
      val matched=if(!hybrid) Set.empty[UUID] else rows.collect { case (head,value) if head.indexing && {
        val values=ArchiveProjection.metadataValues(head.request.metadata,head.request.source)
        clauses.exists(clause => passes(clause,value) && values.exists(Words.holds(_,clause.text)) && !clause.excluded.exists(term => values.exists(Words.holds(_,term.text))))
      } => head.id }.toSet
      val pieceOrder: Ordering[ClausePiece] = Ordering.by((piece: ClausePiece) => (-piece.score,piece.clause,piece.candidate.ordinal,piece.candidate.piece.chunk.id.toString))(using Ordering.Tuple4(using Ordering.Double.TotalOrdering,Ordering.Int,Ordering.Int,Ordering.String))
      val recency=ArchiveRows.ordering(ArchiveSort.LastTimestamp,SortDirection.Desc)
      val sessions=rows.collect { case (head,value) if found.contains(head.id) || matched(head.id) =>
        val pieces=found.getOrElse(head.id,Nil).sorted(using pieceOrder).distinctBy(_.candidate.piece.chunk.id)
        val score=(pieces.headOption.map(_.score).toList++(if(matched(head.id)) List(reciprocal(1)) else Nil)).max(using Ordering.Double.TotalOrdering)
        // A row is matched in its published view where a piece of its session was found, else in the head's.
        ClauseSession(head,value.copy(matchedView=if(pieces.nonEmpty) value.publishedView else Some(value.head.view)),score,pieces)
      }.sortWith((left,right) => left.score>right.score || (left.score==right.score && recency.lt(left.value,right.value)))
      val remaining=position.fold(sessions) { cursor =>
        val score=cursor.relevanceScore.getOrElse(throw DomainError("internal","missing ranked archive cursor score")).toDouble
        sessions.filter(session => session.score<score || (session.score==score && ArchiveRows.after(ArchiveSort.LastTimestamp,SortDirection.Desc,cursor.last,cursor.id)(session.value)))
      }
      val selected=remaining.take(query.limit).map(session => session.copy(value=delivered(session.head,session.value)))
      val next=if(remaining.size>query.limit) selected.lastOption.map(last => ArchivePaging.relevanceCursor(query,reader,searchRanking,decimal(last.score,last.head.id),ArchiveRows.key(ArchiveSort.LastTimestamp,last.value).map(_.text),last.head.id)) else None
      // The rows of the page, without a lookahead: each as the JSON of the row it returns.
      budget.admit(selected.map(session => ReadBudget.bytes(Json.obj("row"->Wire.encode(ArchiveRow.codecJson,session.value)))).sum)
      val evidence=selected.map(session => ArchiveSearchEvidence(session.head.id,places(session,clauses,budget)))
      ArchiveSearchPolicy.result(ArchiveSearchResult(ArchiveResult(selected.map(_.value),sessions.size.toLong,next,ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg),true),evidence))
    }
  }
  /** The places of a row of a search by clauses (ArchiveSearchWitnesses.places): the session's pieces in the merge's
    * order until ArchiveSearchPolicy.maximumMatches places are filled, each read and charged as a witness is. A piece
    * that holds its clause's words is a word place, at the first of the clause's items that the word match asks for
    * (here every item with a word), in typed order, that stands in the piece's text, else the piece; any other piece
    * is a semantic place, with its spans and its summary. The operand is the clause's text. */
  private def places(session: ClauseSession,clauses: List[ArchiveClause],budget: ReadBudget): List[ArchiveSourceMatch] = {
    val head=session.head
    var remaining=ArchiveSearchPolicy.maximumMatches
    val shown=List.newBuilder[ArchiveSourceMatch]
    session.pieces.foreach { found =>
      if(remaining>0) {
        val clause=clauses(found.clause); val piece=found.candidate.piece
        val published=head.indexed.getOrElse(throw DomainError("projection","archive search piece without a published view"))
        budget.admit(head.viewBytes); readable(published)
        budget.admit(ReadBudget.bytes(Json.obj("value"->Wire.encode(Chunk.codecJson,piece.chunk))))
        Check(piece.chunk.sessionId==head.id,"projection","invalid archive search piece")
        if(found.worded) {
          Check(piece.chunk.spans.size==1,"projection","invalid archive word witness")
          val span=piece.chunk.spans.head
          Check(span.start>=0 && span.end>span.start && piece.chunk.text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length==span.end-span.start,"projection","invalid archive word span")
          val place=clause.items.iterator.filter(item => Words.of(item).nonEmpty).flatMap(item => WordRule.place(piece.chunk.text,item)).nextOption().fold(span)(at => Span(span.messageId,span.start+at.start,span.start+at.end))
          shown+=ArchiveSourceMatch(published.view,place,ArchiveMatchKind.Literal,clause.text,None)
          remaining-=1
        } else {
          Check(piece.chunk.spans.nonEmpty,"projection","invalid archive semantic witness")
          val spans=piece.chunk.spans.take(remaining)
          spans.foreach { span =>
            Check(span.start>=0 && span.end>span.start,"projection","invalid archive semantic span")
            shown+=ArchiveSourceMatch(published.view,span,ArchiveMatchKind.Semantic,clause.text,Some(piece.chunk.summary))
          }
          remaining-=spans.size
        }
      }
    }
    shown.result()
  }
  /** A row's evidence (ArchiveSearchWitnesses.read). `positives`: the texts of the terms that are not negated, in their
    * order: in `Lexical` mode, where a term is one item, the literals sought. */
  private def witnesses(candidate: PageRow,parsed: ParsedArchiveExpression,positives: List[String],budget: ReadBudget): List[ArchiveSourceMatch] = if(!candidate.head.indexing) Nil else {
    val head=candidate.head
    // A term's word place: its piece is read and charged as a semantic witness is; the place is that of the first of
    // the term's items that the word match asks for (here every item with a word), in typed order, that stands in the
    // piece's text, else the piece.
    val worded=candidate.words.map { (index,piece) =>
      val term=parsed.terms(index)
      val published=head.indexed.getOrElse(throw DomainError("projection","archive word witness missing"))
      budget.admit(head.viewBytes); readable(published)
      budget.admit(ReadBudget.bytes(Json.obj("value"->Wire.encode(Chunk.codecJson,piece.chunk))))
      Check(piece.chunk.sessionId==head.id && piece.chunk.spans.size==1,"projection","invalid archive word witness")
      val span=piece.chunk.spans.head
      Check(span.start>=0 && span.end>span.start && piece.chunk.text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length==span.end-span.start,"projection","invalid archive word span")
      val place=term.items.iterator.filter(item => Words.of(item).nonEmpty).flatMap(item => WordRule.place(piece.chunk.text,item)).nextOption().fold(span)(found => Span(span.messageId,span.start+found.start,span.start+found.end))
      ArchiveSourceMatch(published.view,place,ArchiveMatchKind.Literal,term.text,None)
    }
    val literal=if(parsed.mode!=SearchMode.Lexical || positives.isEmpty) worded else {
      budget.admit(head.viewBytes)
      val maximum=if(candidate.witnesses.nonEmpty) 1 else ArchiveSearchPolicy.maximumMatches
      val found=(for { (operand,index) <- positives.zipWithIndex; (message,position) <- head.request.messages.zipWithIndex; span <- TextFold.occurrence(message.text,operand) }
        yield (index,position,message.id,span)).sortBy((index,position,_,_) => (index,position)).take(maximum)
      budget.admit(found.map((index,position,message,span) => ReadBudget.bytes(Json.obj("operand"->Json.fromInt(index),"messageId"->Json.fromString(message),"position"->Json.fromInt(position),"start"->Json.fromInt(span.start),"end"->Json.fromInt(span.end)))).sum)
      found.map { (index,_,message,span) =>
        Check(span.start>=0 && span.end>span.start,"projection","invalid archive literal span")
        ArchiveSourceMatch(candidate.value.head.view,Span(message,span.start,span.end),ArchiveMatchKind.Literal,positives(index),None)
      }
    }
    var remaining=ArchiveSearchPolicy.maximumMatches-literal.size
    val annotated=List.newBuilder[ArchiveSourceMatch]
    val shown=candidate.words.map(_._2.chunk.id).toSet
    candidate.witnesses.foreach { (operand,piece) =>
      if(remaining>0 && !shown(piece.chunk.id)) {
        val published=head.indexed.getOrElse(throw DomainError("projection","archive semantic witness missing"))
        budget.admit(head.viewBytes); readable(published)
        budget.admit(ReadBudget.bytes(Json.obj("value"->Wire.encode(Chunk.codecJson,piece.chunk))))
        Check(piece.chunk.sessionId==head.id && piece.chunk.spans.nonEmpty,"projection","invalid archive semantic witness")
        val spans=piece.chunk.spans.take(remaining)
        spans.foreach { span =>
          Check(span.start>=0 && span.end>span.start,"projection","invalid archive semantic span")
          annotated+=ArchiveSourceMatch(published.view,span,ArchiveMatchKind.Semantic,parsed.terms(operand).text,Some(piece.chunk.summary))
        }
        remaining-=spans.size
      }
    }
    literal++annotated.result()
  }
}
object MemorySearch {
  /** The in-memory archive index's ranking of a relevance-ordered page, as its cursors name it. */
  val ranking: ArchiveRanking = ArchiveRanking.named("chronicle-memory/operand-evidence-count/v1","[0-9]{1,9}")
  /** The in-memory archive index's ranking of a page of a search by clauses, as its cursors name it: a session's
    * best score of its clauses, a decimal text. */
  val searchRanking: ArchiveRanking = ArchiveRanking.named("chronicle-memory/clauses/v1","-?[01](\\.[0-9]{1,40})?")
  /** A piece's document: what the lexical leg of search reads of it ([[SearchWords.document]]). */
  def document(chunk: Chunk): String = SearchWords.document(chunk)
  private def reciprocal(rank: Int): Double = 1.0/(SearchPolicy.reciprocalRankConstant+rank)
  /** The cosine distance of two vectors of one dimension. */
  private def distance(left: Seq[Double],right: Seq[Double]): Double = {
    val dot=left.iterator.zip(right.iterator).map(_*_).sum
    def norm(values: Seq[Double]): Double = math.sqrt(values.iterator.map(value => value*value).sum)
    1.0-dot/(norm(left)*norm(right))
  }
  /** The lexical language `words` of the in-memory search: the rule as main sources state it once ([[SearchWords]]),
    * which the storage on ClickHouse builds its column and its statements to. */
  object Words {
    def of(text: String): Vector[String] = SearchWords.of(text)
    def query(text: String): SearchWords.Query = SearchWords.query(text)
    /** Whether every word of `text`, which has one, is a word of `document`. */
    def holds(document: String,text: String): Boolean = { val wanted=of(text).toSet; wanted.nonEmpty && wanted.subsetOf(of(document).toSet) }
  }
}
