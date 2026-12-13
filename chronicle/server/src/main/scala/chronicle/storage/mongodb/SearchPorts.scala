package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, Check, CorpusExpressionHintIndex, DomainError, EmbeddingSpaceDescriptor, ExpressionHintIndex, IndexPolicy, JsonUtf8Size, ReadBudget, SearchIndex, SearchPolicy, SearchWords,
  SessionScope, SessionScopePolicy, TagSearchPolicy, TagSearchQuery, TextFold}
import chronicle.api.{Facet, FacetsResult, SearchCountScope, SearchFilter, SearchHit, SearchMode, SearchQuery, SearchResult}
import io.circe.Json
import java.time.Clock
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import scala.concurrent.duration.*

/** The ranking of a semantic and of a hybrid search over the pieces that their statements found
  * ([[SearchStatements.window]], [[SearchStatements.leg]]): what this backend defines of a search's scores, the
  * in-memory index's rule and the ClickHouse storage's, computed in the process over at most the pieces of two legs. */
private[mongodb] object SearchRanking {
  import SearchStatements.Candidate
  /** A piece's place among pieces of one score: its session, by its id's text, and its ordinal. */
  private val place: Ordering[Candidate] = Ordering.by((candidate: Candidate) => (candidate.session.toString, candidate.ordinal))
  /** The best first: the score descending, pieces of one score by [[place]]. A score that is no number is the last. */
  private val best: Ordering[(Candidate, Double)] = new Ordering[(Candidate, Double)] {
    def compare(left: (Candidate, Double), right: (Candidate, Double)): Int = {
      val scores = if (left._2.isNaN || right._2.isNaN) java.lang.Boolean.compare(left._2.isNaN, right._2.isNaN) else java.lang.Double.compare(right._2 + 0.0, left._2 + 0.0)
      if (scores != 0) scores else place.compare(left._1, right._1)
    }
  }
  private def reciprocal(rank: Int): Double = 1.0 / (SearchPolicy.reciprocalRankConstant + rank)
  /** Each piece with its rank among `scored`, from 1. */
  private def ranks(scored: Vector[(Candidate, Double)]): Map[String, Int] = scored.sorted(using best).zipWithIndex.map((piece, index) => piece._1.key -> (index + 1)).toMap
  /** The scores of a hybrid search. `similar`: every candidate with its similarity, the pieces of the semantic leg
    * and of the lexical one. `matching`: the candidates that match the text, whichever leg brought them, each with
    * its lexical score; none for a text without a word. A candidate scores the reciprocal of 60 plus its rank by
    * similarity among the candidates and, when it matches the text, the reciprocal of 60 plus its rank by lexical
    * score among those that match as well. */
  def fused(similar: Vector[(Candidate, Double)], matching: Vector[(Candidate, Double)]): Vector[(Candidate, Double)] = {
    val (near, apt) = (ranks(similar), ranks(matching))
    similar.map((candidate, _) => candidate -> (reciprocal(near(candidate.key)) + apt.get(candidate.key).fold(0.0)(reciprocal)))
  }
  /** The sessions among `scored`, each by its best scored piece, of equal ones the one of the lowest ordinal, in the
    * port's order: the score descending, then the session's id. */
  def sessions(scored: Vector[(Candidate, Double)]): Vector[(Candidate, Double)] = scored.groupBy(_._1.session).values.map(_.min(using best)).toVector.sorted(using best)
}

/** The pages of a search over a corpus, in one unit: which sessions a text or a vector finds, by which pieces and
  * with which scores, counted. What a page charges and shows of its hits is the port's ([[SearchPorts]]). */
private[mongodb] object SearchPages {
  import SearchStatements.{Candidate, Corpus, Found, Page}
  /** The words of `text` that differ, the one first that the fewest entries of `owners` hold: the server reads the
    * words' index by the first. Of a text of more words than [[SearchStatements.ProbedWords]] the longest are asked. */
  private def ordered(unit: ReadUnit, owners: Vector[String], needles: Vector[String], within: Option[FiniteDuration]): Vector[String] = if (needles.size < 2) needles else {
    val asked = needles.sortBy(word => -word.length).take(SearchStatements.ProbedWords)
    val rarest = asked.map(word => word -> SearchStatements.probe(owners, word).in(unit, within)).minBy(_._2)._1
    rarest +: needles.filterNot(_ == rarest)
  }
  /** The hits of a page of `sessions`, each a piece with its score: the chunks' ids and the publications of the
    * page's sessions, read by their keys. */
  private def page(unit: ReadUnit, sessions: Vector[(Candidate, Double)], offset: Int, limit: Int, within: Option[FiniteDuration]): Page = {
    val shown = sessions.slice(offset, offset + limit)
    if (shown.isEmpty) Page(sessions.size, Vector.empty) else {
      val pieces = SearchStatements.ids(shown.map(_._1.key)).in(unit, within)
      val publications = SearchStatements.publications(shown.map(_._1.session)).in(unit, within)
      Page(sessions.size, shown.map((candidate, score) => Found(publications.getOrElse(candidate.session, throw DomainError("projection", "search session projection missing")), candidate.key,
        pieces.getOrElse(candidate.key, throw DomainError("projection", "search chunk projection missing")), score)))
    }
  }
  /** A page of a lexical search: no statement for a text without a word, which matches no piece. */
  def lexical(unit: ReadUnit, corpus: Corpus, text: String, offset: Int, limit: Int, within: Option[FiniteDuration]): Page = {
    val needles = SearchWords.of(text).distinct
    if (text.isEmpty) {
      val (total, listed) = SearchStatements.listing(corpus, offset, limit).in(unit, within)
      val keys = listed.map(_._2)
      val evidence = if (keys.isEmpty) Map.empty[String, UUID] else SearchStatements.ids(keys).in(unit, within)
      val wordless = keys.filterNot(evidence.contains)
      // Listing already chose authorized membership, not a match in the legacy index.
      val pieces = if (wordless.isEmpty) evidence else evidence ++ SearchStatements.memberIds(wordless).in(unit, within)
      Page(total, listed.map((publication, key) => Found(publication, key, pieces.getOrElse(key, throw DomainError("projection", "search chunk projection missing")), 0.0)))
    } else if (needles.isEmpty) Page(0, Vector.empty)
    else SearchStatements.lexical(corpus, ordered(unit, corpus.owners, needles, within), offset, limit).in(unit, within)
  }
  /** A page of a semantic or of a hybrid search over the corpus: the window of the pieces nearest to `wanted`; for a
    * hybrid search of a text with words also the pieces that match it best, the similarity of those that the window
    * does not hold and the lexical score of the window's that match; then the ranking ([[SearchRanking]]). */
  def ranked(unit: ReadUnit, corpus: Corpus, mode: SearchMode, text: String, wanted: Array[Float], offset: Int, limit: Int, within: Option[FiniteDuration]): Page = {
    val size = SearchPolicy.candidatesPerLeg
    val window = SearchStatements.window(corpus, wanted, size).in(unit, within)
    val needles = if (mode == SearchMode.Hybrid) SearchWords.of(text).distinct else Vector.empty
    val scored =
      if (mode == SearchMode.Semantic) window
      else if (needles.isEmpty) SearchRanking.fused(window, Vector.empty)
      else {
        val leg = SearchStatements.leg(corpus, ordered(unit, corpus.owners, needles, within), size).in(unit, within)
        val near = window.map(_._1.key).toSet
        val added = leg.map(_._1).filterNot(candidate => near(candidate.key))
        val similarity = if (added.isEmpty) Map.empty[String, Double] else SearchStatements.similarities(added.map(_.key), wanted).in(unit, within)
        val matched = leg.map(_._1.key).toSet
        val others = window.map(_._1).filterNot(candidate => matched(candidate.key))
        val apt = if (others.isEmpty) Map.empty[String, Option[Double]] else SearchStatements.scores(others.map(_.key), needles).in(unit, within)
        SearchRanking.fused(window ++ added.map(candidate => candidate -> similarity.getOrElse(candidate.key, throw DomainError("projection", "search vector projection missing"))),
          leg ++ others.flatMap(candidate => apt.getOrElse(candidate.key, throw DomainError("projection", "search chunk projection missing")).map(candidate -> _)))
      }
    page(unit, SearchRanking.sessions(scored), offset, limit, within)
  }
}

/** The search index over what is published (`StorePart.Search`) and the hints of an expression: of [[SearchIndex]]
  * the search, the facets and the tag catalog, and the port [[ExpressionHintIndex]] ([[hints]]). How far the reader's
  * sessions are embedded again, the last member of [[SearchIndex]], is not built on this storage ([[UnbuiltPorts]]),
  * and neither is the archive index.
  *
  * '''One state.''' A read is one unit that only reads, which waits for no unit that writes, and as every read that
  * can return indexed content it ends with a second unit that reads the indexing epoch again. No unit of this
  * concern writes, and it keeps no collection of its own: it reads what a publication's units wrote
  * ([[SearchStatements]]).
  *
  * A read considers the published sources of owners the reader may read ([[Users.readable]]) whose indexing is on.
  * Without any such owners the corpus is empty.
  *
  * '''The order of a read's refusals''' is the port's: a query's bounds; for a semantic leg, a reader that is no
  * enabled user (`unauthorized`), a target that is no profile of this deployment and a publication of the corpus of
  * another embedding space (`unavailable`); for the facets and the tag catalog, a publication of the corpus that is
  * not in a current format (`unavailable`); then a malformed scope or filter (`invalid`), which the tag catalog
  * refuses first; then a scope of more than `SessionScopePolicy.maximumSessions` sessions (`invalid`, never cut); then
  * a missing or malformed vector. A scope's sessions are taken among the sessions the reader may read, published or
  * not, and their resolution is charged nothing.
  *
  * '''What this backend defines''' (owner decision Q254): the lexical language `words` ([[SearchWords]]), asked of
  * the stored words of each piece ([[SearchEntry]]); the scores of [[SearchRanking]]; and a semantic leg that is
  * exact, a comparison of every vector of the corpus's runs, under a scope too, so that no read is refused for a leg
  * that came short.
  *
  * '''Bounds.''' Every statement of a read under an admitted budget is ended by the server at the bound of a
  * statement of such a read ([[Reads.bound]]): this concern's own, and the reads of the reader's user, of its
  * target, of sources by their ids (a scope's and a page's), of the hits' descriptions and of the indexing epoch. A
  * read without a budget is ended at the store's bound of a statement. The read then fails `DeadlineExceeded` and
  * returns nothing. A lexical read costs the entries that hold its rarest word, and the semantic leg every vector of
  * the filtered corpus, on one thread: beyond some hundred thousand of either a read ends at its bound (the README
  * has the measured costs). What reaches the process is a page: at most 100 hits, 300 facet values or 100 tags, the
  * pieces of two legs, 1 000 each, and the ids of a scope's sessions. */
private[mongodb] trait SearchPorts extends SearchIndex with StorageUnits {
  import SearchStatements.{Corpus, Facts, Found, Page}

  private def bound(budget: ReadBudget): Option[FiniteDuration] = Reads.bound(this, budget)
  /** A read's unit, with the port's last step of a read that can return indexed content ([[Reads.answered]]), whose
    * two statements travel under the bound of the read's statements. */
  private def indexed[A](within: Option[FiniteDuration])(work: ReadUnit => A): A = Reads.answered(this, indexed = true, within)(work)
  private def space: String = EmbeddingSpaceDescriptor.from(deployment.embedding).id
  private def compatible(profile: String): Boolean = executable.profiles.exists(known => known.profile == profile && known.embedding.id == space)

  /** The reader as a read finds it.
    *
    * @param readable the owners whose sessions the reader may read ([[Users.readable]]): none for a reader that is no
    *                 enabled user */
  private final case class Reader(id: String, readable: Vector[String], eligibility: Map[String, Indexing]) {
    def enabled: Boolean = readable.nonEmpty
    /** The owners whose sessions the reader's corpus holds: those it may read, while their indexing is on. */
    def owners: Vector[String] = readable.filter(eligibility(_).allowed)
    /** Whether the reader has a corpus at all. */
    def reads: Boolean = owners.nonEmpty
  }
  private def reader(unit: ReadUnit, id: String, within: Option[FiniteDuration]): Reader = {
    val readable = Users.readable(unit, id, within)
    Reader(id, readable, readable.iterator.map(owner => owner -> ownerIndexing(unit, owner, within)).toMap)
  }
  private def refusal(check: => Unit): Option[DomainError] = try { check; None } catch { case refused: DomainError => Some(refused) }
  private def current(facts: Facts): Unit = Check(facts.stale == 0L, "unavailable", "a visible publication is not in the current passage format")
  /** Check the unscoped, index-eligible corpus, including sources that have no publication yet. */
  private def semantic(unit: ReadUnit, of: Reader, within: Option[FiniteDuration]): Unit = {
    Check(of.enabled, "unauthorized", "owner disabled")
    if (of.reads) {
      val ownIndexing = of.eligibility(of.id).allowed
      val target = Option.when(ownIndexing)(Targets.get(unit, of.id, within).map(_.profile)).flatten
      val policies = IndexPolicy.values.iterator.map(_.toString).toSet
      def registered(profile: String): Boolean = Registry.get(unit, profile, within).exists(row => policies(row.policy))
      Check(!ownIndexing || target.exists(profile => executable.knownProfiles(profile) && registered(profile)), "unavailable", "index profile has no verified descriptor")
      val facts = SearchStatements.facts(of.owners).in(unit, within)
      val unknown = of.owners.filterNot(_ == of.id).filterNot { owner =>
        Targets.get(unit, owner, within).exists(target => registered(target.profile))
      }
      val suspect = if (ownIndexing && !target.exists(compatible)) of.id +: unknown else unknown
      Check(facts.profiles.forall(compatible) && (suspect.isEmpty || !SearchStatements.owning(suspect).in(unit, within)), "unavailable",
        "visible publications or owner targets have an unknown or incompatible embedding profile")
    }
  }
  /** The sessions that a scope names among the sessions the reader may read, published or not, bounded: None for no
    * scope. The ids of sessions that are sources of an owner the reader may read, and the sources of those owners
    * that carry one of the producers' ids, by the rule of names; refused beyond the bound, never cut. A reader that
    * is no enabled user names nothing. */
  private def scoped(unit: ReadUnit, of: Reader, scope: SessionScope, within: Option[FiniteDuration]): Option[Vector[UUID]] = Option.when(!scope.isEmpty) {
    if (!of.enabled) Vector.empty else {
      val named = Sources.all(unit, scope.sessionIds.distinct, within).values.filter(source => !source.tombstone && of.readable.contains(source.owner)).map(_.id)
      val producers = scope.producerSessionIds.distinct
      val own = if (producers.isEmpty) Vector.empty else SearchStatements.carrying(Vector(of.id), producers, SessionScopePolicy.resolutionRows).in(unit, within)
      SessionScopePolicy.bounded(own.size)
      val shadowed = own.iterator.map(_._1).toSet
      val unowned = producers.filterNot(shadowed)
      val shared = of.readable.filterNot(_ == of.id)
      val carrying = if (unowned.isEmpty || shared.isEmpty) Vector.empty else
        SearchStatements.carrying(shared, unowned, SessionScopePolicy.resolutionRows - own.size).in(unit, within)
      val sessions = (named ++ (own ++ carrying).map(_._2.id)).toVector.distinct
      SessionScopePolicy.bounded(sessions.size)
      sessions
    }
  }

  private[mongodb] def resolveSearchScope(unit: ReadUnit, id: String, scope: SessionScope, within: Option[FiniteDuration]): Set[UUID] =
    scoped(unit, reader(unit, id, within), scope, within).fold(Set.empty[UUID])(_.toSet)

  private[mongodb] def requireCurrentSearchPublications(unit: ReadUnit, id: String, within: Option[FiniteDuration]): Unit = {
    val of = reader(unit, id, within)
    if (of.reads) current(SearchStatements.facts(of.owners).in(unit, within))
  }

  def search(reader: String, q: SearchQuery, scope: SessionScope, vector: Option[List[Double]], readBudget: ReadBudget): SearchResult = {
    SearchPolicy.validateQuery(q, false)
    val leg = q.mode != SearchMode.Lexical
    val within = bound(readBudget)
    indexed(within) { unit =>
      val of = this.reader(unit, reader, within)
      if (leg) semantic(unit, of, within)
      SessionScopePolicy.validate(scope)
      SearchPolicy.validate(q.filter)
      val sessions = scoped(unit, of, scope, within)
      val wanted = Option.when(leg) { val values = vector.getOrElse(throw DomainError("unavailable", "query embedding unavailable")); SearchPolicy.vector(values, deployment); values.map(_.toFloat).toArray }
      val found = if (!of.reads) Page(0, Vector.empty) else {
        val corpus = Corpus(of.owners, q.filter, sessions)
        wanted.fold(SearchPages.lexical(unit, corpus, q.query, q.offset, q.limit, within))(SearchPages.ranked(unit, corpus, q.mode, q.query, _, q.offset, q.limit, within))
      }
      answer(unit, of, found, q.mode, readBudget, within)
    }
  }
  /** The port's charges in their order, and the hits: the references; each hit's view, charged as a read of the
    * session charges it ([[Reads.viewCharge]]) and then refused as that read refuses a view it is given; the hits'
    * rows, from the stored costs; then the rows, each session as a read of it shows it ([[Reads.info]]). */
  private def answer(unit: ReadUnit, of: Reader, page: Page, mode: SearchMode, budget: ReadBudget, within: Option[FiniteDuration]): SearchResult = {
    def reference(hit: Option[Found]): Long = JsonUtf8Size(Json.obj("total" -> Json.fromInt(page.total), "id" -> hit.fold(Json.Null)(found => Json.fromString(found.piece.toString)),
      "generation" -> hit.fold(Json.Null)(found => Json.fromString(found.publication.generation.toString)), "session_id" -> hit.fold(Json.Null)(found => Json.fromString(found.publication.source.toString)),
      "revision" -> hit.fold(Json.Null)(found => Json.fromInt(found.publication.revision)), "score" -> hit.fold(Json.Null)(found => Json.fromDoubleOrNull(found.score))))
    budget.admit(if (page.hits.isEmpty) reference(None) else page.hits.iterator.map(hit => reference(Some(hit))).foldLeft(0L)(Math.addExact))
    val sources = Sources.all(unit, page.hits.map(_.publication.source), within)
    val viewed = page.hits.map { hit =>
      val publication = hit.publication
      val source = sources.get(publication.source).filter(source => !source.tombstone && of.owners.contains(source.owner) &&
        Reads.published(source, of.eligibility(source.owner)).exists(published => published.generation == publication.generation && published.revision == publication.revision))
        .getOrElse(throw DomainError("projection", "search session projection missing"))
      budget.admit(Reads.viewCharge(source, of.eligibility(source.owner)))
      Check(!publication.retired, "indexed-view-retired", "indexed content view was retired by an explicit rebuild")
      Check(publication.current, "unavailable", "indexed content view is not in the current passage format")
      hit -> source
    }
    val keys = page.hits.map(_.key)
    // A piece's row `{"id","value"}` costs what its stored row `{"value"}` costs and the member `id`.
    def identified(piece: UUID): Long = ReadBudget.bytes(Json.obj("id" -> Json.fromString(piece.toString), "value" -> Json.Null)) - ReadBudget.bytes(Json.obj("value" -> Json.Null))
    budget.admit {
      val costs = if (keys.isEmpty) Map.empty[String, Long] else SearchStatements.costs(unit, keys, within)
      viewed.iterator.map { (hit, source) =>
        val row = Math.addExact(costs.getOrElse(hit.key, throw DomainError("projection", "search chunk projection missing")), identified(hit.piece))
        Math.addExact(Revisions.description(hit.publication.described, source.owner, source.head, Some(hit.publication.revision)), row)
      }.foldLeft(0L)(Math.addExact)
    }
    val hits = if (viewed.isEmpty) Nil else {
      val revisions = Content.descriptions(unit, viewed.map((hit, _) => hit.publication.source -> hit.publication.revision), within)
      val chunks = SearchStatements.chunks(unit, keys, within)
      viewed.toList.map { (hit, source) =>
        val publication = hit.publication
        val stored = revisions.getOrElse(publication.source -> publication.revision, throw DomainError("projection", "search session projection missing")).request
        val chunk = chunks.getOrElse(hit.key, throw DomainError("projection", "search chunk projection missing"))
        SearchHit(Reads.info(source, publication.view, stored, of.eligibility(source.owner)), List(chunk.copy(score = hit.score)), hit.score)
      }
    }
    val leg = mode != SearchMode.Lexical
    SearchResult(hits, page.total, if (leg) SearchCountScope.CandidateWindow else SearchCountScope.ExactMatches, Option.when(leg)(SearchPolicy.rankingLimit(mode)))
  }

  /** The answer is a value that the read derives and that the port bounds, of each of the three fields the
    * `SearchPolicy.facetValuesPerField` values of the highest counts: one statement answers it with what the read
    * asks of the corpus as a whole, and it is charged, measured in the process, before it leaves the storage. */
  def facets(reader: String, f: SearchFilter, scope: SessionScope, readBudget: ReadBudget): FacetsResult = {
    val within = bound(readBudget)
    indexed(within) { unit =>
      val of = this.reader(unit, reader, within)
      val malformed = refusal { SessionScopePolicy.validate(scope); SearchPolicy.validate(f) }
      // The corpus's refusal comes before the filter's and the scope's: where one of those is to be refused or
      // resolved, the corpus is asked first; else the statement that counts answers it.
      if (of.reads && (malformed.nonEmpty || !scope.isEmpty)) current(SearchStatements.facts(of.owners).in(unit, within))
      malformed.foreach(throw _)
      val sessions = scoped(unit, of, scope, within)
      val fields = if (!of.reads) Vector.fill(SearchPolicy.facetFields)(List.empty[Facet]) else {
        val (found, facts) = SearchStatements.facets(Corpus(of.owners, f, sessions), SearchPolicy.facetValuesPerField).in(unit, within)
        current(facts)
        found.map(_.sorted(using SearchPolicy.facetOrder))
      }
      readBudget.admit(fields.zipWithIndex.iterator.flatMap((values, kind) => values.zipWithIndex.map((facet, index) =>
        ReadBudget.bytes(Json.obj("kind" -> Json.fromInt(kind), "ordinal" -> Json.fromInt(index + 1), "value" -> Json.fromString(facet.value), "n" -> Json.fromInt(facet.count))))).foldLeft(0L)(Math.addExact))
      FacetsResult(fields(0), fields(1), fields(2))
    }
  }

  /** The answer is a value that the read derives and that the port bounds, a page of at most
    * `TagSearchPolicy.maximumValues` tags with their counts: one statement answers it with what the read asks of the
    * corpus as a whole, and it is charged, measured in the process, before it leaves the storage. */
  def tags(reader: String, q: TagSearchQuery, readBudget: ReadBudget): List[Facet] = {
    TagSearchPolicy.validate(q); SearchPolicy.validate(q.filter); SessionScopePolicy.validate(q.scope)
    val within = bound(readBudget)
    indexed(within) { unit =>
      val of = this.reader(unit, reader, within)
      if (of.reads && !q.scope.isEmpty) current(SearchStatements.facts(of.owners).in(unit, within))
      val sessions = scoped(unit, of, q.scope, within)
      val page = if (!of.reads) Nil else {
        val (found, facts) = SearchStatements.tags(Corpus(of.owners, q.filter, sessions), TextFold.fold(q.query), q.afterTag, q.limit).in(unit, within)
        current(facts)
        found.sortBy(_.value)(using TagSearchPolicy.order)
      }
      readBudget.admit(page.iterator.map(facet => ReadBudget.bytes(Json.obj("value" -> Json.fromString(facet.value), "n" -> Json.fromInt(facet.count)))).foldLeft(0L)(Math.addExact))
      page
    }
  }

  /** The hints of an expression over this store ([[MongoExpressionHints]]), of a deployment that runs the claim order
    * `order`; each read is judged at `clock`'s instant. */
  def hints(order: ActivityClaimOrderView, clock: Clock): ExpressionHintIndex =
    new CorpusExpressionHintIndex(new MongoExpressionHints(this, new MongoActivity(this, executable, order, clock), clock))
}
private[mongodb] object SearchPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]): none. The search index
    * writes nothing and reads the collections of the publications and of content. */
  val collections: Vector[Collection] = Vector.empty
}

/** The bounds that the reads of the search index and of the expression hints keep ([[Limits.search]]): none of their
  * own. No unit of the concern writes, so it has no bound of what a unit holds; and the bound of a statement of its
  * reads is the one of every read under an admitted budget ([[Reads.bound]], [[ContentLimits.admittedStatement]]),
  * which a hint's read gives each of its statements whatever else bounds it. */
final case class SearchLimits()
object SearchLimits {
  val production: SearchLimits = SearchLimits()
}
