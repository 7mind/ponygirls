package chronicle
import chronicle.api.*
import java.util.UUID
import java.sql.{Connection,ResultSet}
import ponygirls.retrieval.{CandidatePolicy,Vectors}
import ponygirls.retrieval.postgres.{CandidateSql,PostgresCandidatePolicy}

/** Search over what is published: ranked hits, facet counts and the tag catalog. Every read guarantees, whatever its
  * backend:
  *
  *  - '''One state.''' The reader's corpus and every value returned come from one state of the store: no publication, no
  *    change of sharing and no purge is half in an answer. As for the session reads ([[SessionReads]]), a read fails
  *    `unavailable`, "indexing policy changed during read; retry the request", when an owner's indexing was switched off
  *    or on between the state it read and its return.
  *  - '''The corpus: authorization before ranking, counting and limits.''' A session is in a reader's corpus while the
  *    reader may read it ([[SessionReads]]: visibility), its owner's indexing is on, and it has a published generation.
  *    What is searched of it is that generation alone: its pieces (the chunks of `pageChunks`), the metadata of the
  *    generation's revision, and the session's tags, which are that metadata's tags and the tags of the generation's
  *    pieces. Nothing else contributes a hit, a count, a facet value, a tag, or a place in a candidate window or under a
  *    limit: not another reader's session, not a head newer than the publication or its metadata, not a generation that
  *    was replaced or is still staged. The pieces-index implementation also excludes a publication recorded as not
  *    indexable, from hits, facets and tags alike. Its next indexable publication is eligible again. The corpus of a
  *    reader that is not an enabled user is empty.
  *  - '''Filters.''' A [[chronicle.api.SearchFilter]] narrows the corpus before ranking, counting and limits, as
  *    authorization does: `project` and `gitBranch` are the metadata's values, exactly; `after` and `before` bound its
  *    `startedAt`, both inclusively, and a session without one passes neither; each of `tags` is one of the session's
  *    tags, exactly, and all of them must be. [[SearchPolicy.validate]] refuses a malformed filter as `invalid` before
  *    the store is asked for the filter's sessions. Two refusals that a read states for the reader or for the corpus as
  *    a whole come before it where they apply, on every backend: [[facets]]' `unavailable` while a publication of the
  *    corpus is not in the current passage format, and a semantic or hybrid [[search]]'s `unauthorized` and
  *    `unavailable`. [[tags]] refuses a malformed filter first.
  *  - '''Scope.''' A [[SessionScope]] confines a read to the sessions it names, as a filter does and together with
  *    every filter: before ranking, counting and limits, the candidate bound of a leg included. An id of `sessionIds`
  *    names the session of that id; an id of `producerSessionIds` names the sessions whose source carries it as its
  *    `producerSessionId`, the reader's own or, when the reader owns none, the ones shared with the reader
  *    ([[SessionScopePolicy.named]]); the names are taken among the sessions the reader may read, published or not, in
  *    the read's one state. An id that names nothing and an id of a session the reader may not read are the same: they
  *    add no session, and a scope that names no session of the corpus leaves an empty corpus, which every read answers
  *    as it answers any empty corpus. [[SessionScopePolicy.validate]] refuses a malformed scope as `invalid` where the
  *    filter is validated. A scope without an id is no scope. The resolution of a scope to its sessions is not charged
  *    (ids only, never delivered to the caller) and is bounded: a scope that names more than
  *    [[SessionScopePolicy.maximumSessions]] sessions, both lists together and counted of the sessions the reader may
  *    read after the rule of names, is refused `invalid` ([[SessionScopePolicy.bounded]]), never cut to the bound, in
  *    every read and before anything of it is charged beyond what precedes the filter's validation. A scope is
  *    resolved, and so bounded, only after it and the filter are validated: a read with a malformed filter and a
  *    scope over the bound is refused for its filter ([[SearchPolicy.validate]]), on every backend.
  *  - '''Times.''' A start and a bound are compared as the microseconds [[SearchPolicy.microsecond]] gives each text:
  *    what PostgreSQL's `timestamptz` makes of it, which is the nearest microsecond except at half a microsecond, where
  *    it is not the decimal rounding. The texts that rule places are its ''domain'', [[SearchPolicy.places]]: an
  *    instant's text with a year `0001` to `9999`, an offset under 16 hours and no second 60 with a fraction (owner
  *    decision Q282). A bound outside the domain is `invalid` ([[SearchPolicy.validate]]) in every read, whatever the
  *    sessions of its corpus hold; only the two refusals named under ''Filters'' precede it, so a request that can
  *    never be valid may be answered by one of them while it applies. An ingest and an upload refuse a start outside
  *    the domain, so a start stored since then is of the domain; a start stored before may be any instant's text. A
  *    session whose stored start is outside the domain is, to a
  *    filter, a session without a start: it passes neither `after` nor `before`, and every filter without a time
  *    bound as any other session does. Its start is returned as it is stored. So no read fails for a stored start,
  *    of the reader's corpus or of any other session, and nothing of an answer is ordered by one.
  *  - '''What the port fixes, and what a backend defines''' (owner decision Q254). The port's, the same on every
  *    backend: the identities (a session's id, a piece's id, a generation and its revision, a tag as it is stored),
  *    the limits ([[SearchPolicy]], [[TagSearchPolicy]], [[SessionScopePolicy]]: a page, a leg's bound, the values of
  *    a facet field, the ids and the sessions of a scope), the stored data a read returns (a session's description,
  *    a chunk, a start as it is stored) and every rule stated here in the port's own terms: the corpus, the filters
  *    and their times, the scope, the tag catalog's match ([[TextFold]]) and its order, the order of facet values,
  *    the order of hits ''given'' their scores, the charges. A backend's own: which pieces a non-empty text matches
  *    (the lexical query language), every score and, where a text matches very many pieces, which of a session's
  *    matching pieces its score is taken from and whether Hybrid's lexical part adds pieces of its own (PostgreSQL:
  *    [[LexicalRanking]]), and so which piece represents a session, where a hit stands and which sessions a Hybrid
  *    window holds beside its nearest pieces. The pieces-index implementation uses the shared retrieval word rule
  *    (words, quoted phrases, `or`, `-word`, English stemming and stop words) and the shared index's scores.
  *    Two backends may answer one text with different sessions in a different order; what follows holds for each of
  *    them. No value of this port carries a backend's ranking from one read to the next: a page of [[search]] is an
  *    offset into the order of the backend that answers, in the state of that read, and means nothing to another
  *    backend or another state; the cursor of [[tags]] is a tag, a value of the port, and every backend reads it
  *    alike. (The archive index's cursors do name their backend's ranking, and a backend refuses another's: that is
  *    [[ArchiveIndex]]'s sentence.)
  *  - '''Budget.''' [[ReadBudget]]'s guarantees; each read states its charges in their order.
  *
  * A failure of the store itself is a [[StorageFailure]]; an inconsistency of what it holds is `projection`. */
trait SearchIndex {
  /** The sessions of the reader's corpus that `q` finds, one hit a session.
    *
    *  - '''Lexical''' (`vector` unused): the sessions with a piece that matches `q.query` in the backend's language; the
    *    empty text matches every piece, so it lists the sessions of the filtered corpus that have a piece. A session
    *    whose published generation has no piece is in the corpus all the same ([[facets]] and [[tags]] count its
    *    metadata) and is a hit of no text, the empty one included. `total` is the exact count of the sessions found
    *    (`ExactMatches`, no `rankingLimit`).
    *  - '''Semantic''' and '''Hybrid''' need `vector`, the query's embedding in the configured space (`unavailable`
    *    without one, `invalid` for one of another dimension, not finite or all zero). The ''candidate window'' is at most
    *    [[SearchPolicy.candidatesPerLeg]] pieces of the corpus nearest to the vector; Hybrid with a non-empty text adds at
    *    most as many pieces that match the text best. On a store that keeps an embedding space's vectors in the form
    *    `text` (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R9, SV.R15), the pieces of one text
    *    of one owner have one stored vector there, the first that the store kept for that owner's text: one distance
    *    to any query and one score in a semantic leg, among which the order of exact ties decides
    *    ([[SearchPolicy.tieBreak]]); pieces of one text of two owners have each owner's own vector. ''Nearest'' is
    *    then by the cosine distance between that stored vector, of 2-byte floats, and the query's vector as the store
    *    converts it once: scaled to unit length and rounded to the stored type. The pieces-index implementation
    *    compares the components stored with the publication's version at its switch, not a live lookup of its text's
    *    vector. Its exact ties are ordered by source key, ordinal and chunk id. `total` is the count of distinct
    *    sessions in the window, not of
    *    the corpus (`CandidateWindow`, `rankingLimit` the window's bound in pieces, [[SearchPolicy.rankingLimit]]); an
    *    `offset` at or above that bound is `invalid`. A semantic leg is complete or the read fails: when the corpus
    *    holds no more pieces than the leg's bound, every one of them is in the window, so every session of the corpus
    *    with a piece in the configured space is found and counted; a backend that cannot give a leg its nearest pieces
    *    fails `unavailable` and returns no partial window. A backend whose leg is ''exact'' (it compares every piece
    *    of the filtered corpus with the vector: the in-memory index, a store without a vector index) is complete by
    *    construction when answered; a missed deadline can still refuse the whole read. These modes also fail `unauthorized` for a reader that is not
    *    an enabled user, and, under a scope as without one, for two states of the sessions that the reader may read
    *    and whose owner's indexing is on, published or not: `unavailable` while one of them is published under a
    *    profile that is not registered, or has an owner without a target of a registered profile; and otherwise
    *    `embedding-change` while one of them is ''pending'' ([[embeddingProgress]]), with the detail
    *    [[Application.embeddingChange]] of that read's `embedded` and `pending`. No reader is refused for a
    *    ''waiting'' session, or for an owner whose target is a registered profile of another embedding space: a
    *    waiting session has no piece in the configured space, so it is in no window, and the lexical mode finds it.
    *  - '''Under a scope''' a semantic leg is complete, whatever the corpus outside the scope holds: its window is the
    *    nearest pieces of the scope's sessions, each compared exactly, and no read is refused for a leg that could
    *    not reach them. The comparison is linear in the scope's pieces: a store may end it at the read's statement
    *    deadline ([[ReadBudget]]), and the read then fails and returns no partial window (PostgreSQL: `unavailable`;
    *    a store that classifies the ended statement as its own failure: [[StorageFailureClass.DeadlineExceeded]]).
    *    The refusals of the reader and of the corpus as a whole stay as they are.
    *  - '''A hit''' is the session as its published view shows it (`session.view` is that view: pass it to the session
    *    reads) with the one piece that represents it, the best scored of its pieces in the window, and that score.
    *    The view is selected as a session read selects a view it is given: what that read refuses of it fails the
    *    search that would return the hit (`indexed-view-retired` for a generation that an explicit rebuild retired,
    *    `unavailable` for one that is not in the current passage format), and a page without that hit is answered.
    *    In the pieces index, Chronicle's current publication, its installed pin and the hit's chunk at its slot must
    *    agree in the same snapshot; a disagreement fails the entire read as `projection`.
    *  - '''Order.''' Hits are ordered by score descending, hits of equal score by session id ascending (as unsigned
    *    bytes, the order of the ids' texts): [[SearchPolicy.hitOrder]]. Among pieces of one session with the best score
    *    the one of the lowest ordinal represents it. The page is the `limit` hits from the `offset`-th of that order
    *    ([[SearchPolicy.validateQuery]]: `offset` 0 to 100000, `limit` 1 to 100, a text of at most 2048 characters).
    *    Pages are read one state each: between two reads the corpus may change.
    *
    * Charges: in one charge, for each hit of the page the derived value `{"total","id","generation","session_id",
    * "revision","score"}` (the count, the piece's id, the view's generation, the session, the view's revision, the
    * score), for a page without a hit the one value with the count and every other member `null`; then for each hit, in
    * the page's order, the session's view ([[SessionReads]]); then, in one charge, for each hit the row `{"owner",
    * "revision","indexed","metadata","source","completion","redacted"}` of its description and, when the page has a
    * hit, the rows `{"id","value"}` of the pieces, each the stored chunk. Before these a semantic or hybrid search may
    * charge what its backend selects to admit the leg (PostgreSQL: the row of the reader's target profile). */
  def search(reader: String,q: SearchQuery,scope: SessionScope,vector: Option[List[Double]],readBudget: ReadBudget): SearchResult
  final def search(reader: String,q: SearchQuery,vector: Option[List[Double]],readBudget: ReadBudget): SearchResult = search(reader,q,SessionScope.none,vector,readBudget)
  final def search(reader: String,q: SearchQuery,vector: Option[List[Double]]): SearchResult = search(reader,q,SessionScope.none,vector,ReadBudget.unrestricted)
  /** The values of the corpus `f` and `scope` leave, in three fields: the projects and the branches of the sessions' metadata (a
    * session without one counts nowhere) and the sessions' tags. A value's count is the number of distinct sessions
    * that have it, however many of a session's pieces carry a tag. Each field lists its [[SearchPolicy.facetValuesPerField]]
    * values of the highest counts, ordered by count descending and, of equal count, by value by code point
    * ([[SearchPolicy.facetOrder]]). Fails `unavailable` while a publication of the reader's corpus is not in the current
    * passage format, whatever `f` and `scope` leave of the corpus; a publication that an explicit rebuild retired
    * does not count for this. Charges, in one charge: the rows `{"kind","ordinal","value","n"}` of the values returned (`kind` 0
    * for a project, 1 for a branch, 2 for a tag; `ordinal` the value's place in its field from 1; `n` the count). */
  def facets(reader: String,f: SearchFilter,scope: SessionScope,readBudget: ReadBudget): FacetsResult
  final def facets(reader: String,f: SearchFilter,readBudget: ReadBudget): FacetsResult = facets(reader,f,SessionScope.none,readBudget)
  final def facets(reader: String,f: SearchFilter): FacetsResult = facets(reader,f,SessionScope.none,ReadBudget.unrestricted)
  /** A page of the tag catalog: the tags of the corpus `q.filter` and `q.scope` leave that match `q.query`
    * ([[TagSearchPolicy.matches]]: the fold of the query occurs in the fold of the tag; the empty query matches every
    * tag), each as it is stored (tags that differ only in case are two entries) with the count of distinct sessions
    * that have it. Tags are ordered by code point ([[TagSearchPolicy.order]]); the page is the first `q.limit` of them
    * after `q.afterTag`, exclusively (none: from the first). The cursor of a page is its last tag: it need not be a tag
    * of the corpus any more, and the empty tag is a position like any other. [[TagSearchPolicy.validate]] refuses a
    * malformed query as `invalid` before the store is asked. Fails `unavailable` as [[facets]] does. Charges, in one
    * charge: the rows `{"value","n"}` of the page. */
  def tags(reader: String,q: TagSearchQuery,readBudget: ReadBudget): List[Facet]
  final def tags(reader: String,q: TagSearchQuery): List[Facet] = tags(reader,q,ReadBudget.unrestricted)
  /** How far the reader's sessions are embedded again after a change of the embedding model
    * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R19, U7.R23; the classes as the owner
    * narrowed them on 2026-12-09: a session refuses its readers only while it waits to be embedded again as it
    * stands). Of the sessions the reader may read whose owner's indexing is on, each one that is published under a
    * registered profile is in one count:
    *
    *  - `embedded`: its published generation is of a profile of the embedding space this deployment searches;
    *  - `pending`: its published generation is of a profile of another embedding space and of the session's head
    *    revision, the session's owner targets this deployment's profile, and the job of the head revision under that
    *    profile is Queued or Running (held and deferred ones included) and no retry took it since a start or a
    *    rebuild last queued it: the session waits to be embedded again as it stands;
    *  - `waiting`: it is of a profile of another embedding space and the session is not pending. Where its head is
    *    newer than its published revision, or a retry took the job of its head (the owner's retry of one job,
    *    whatever that job's state was, or of every failed one), the job of its head embeds the session again while
    *    that job is Queued or Running under this deployment's profile and the owner targets that profile. No Queued
    *    or Running job of their head under this deployment's profile embeds the other waiting sessions: for example
    *    one whose head's job failed (a retried job that failed again among them), one whose head has no job under
    *    this deployment's profile, and one whose owner targets another profile.
    *
    * A session that is not published, and one published under a profile that is not registered, is in none. A
    * semantic or hybrid [[search]] is refused while `pending` is above 0. Fails `unauthorized` for a reader that is
    * not an enabled user, and for nothing else that a search is refused for. Nothing is charged.
    *
    * The in-memory index and PostgreSQL answer it. The storages on ClickHouse and on MongoDB do not (each raises
    * `NotBuilt`), and have none of the three classes: a semantic or hybrid [[search]] of theirs is refused
    * `unavailable` while a publication of the reader's corpus is of a profile that the answering process does not
    * execute on the configured embedding space, whatever the job of its session does. */
  def embeddingProgress(reader: String): EmbeddingProgress
}
/** [[SearchIndex.embeddingProgress]]. */
final case class EmbeddingProgress(embedded: Long,pending: Long,waiting: Long)
object SearchPolicy {
  val maxDimensions = Vectors.maxDimensions
  val candidatesPerLeg = CandidatePolicy.candidatesPerLeg
  val efSearch = PostgresCandidatePolicy.efSearch
  val maxScanTuples = PostgresCandidatePolicy.maxScanTuples
  val scanMemoryMultiplier = PostgresCandidatePolicy.scanMemoryMultiplier
  val reciprocalRankConstant = CandidatePolicy.reciprocalRankConstant
  val facetValuesPerField = 100
  val facetFields = 3
  /** The number of matching pieces up to which a lexical search with a text ranks every one of them (owner decision Q83):
    * [[LexicalRanking]]. */
  val rankedPieces = 200000
  /** The number of a session's matching pieces by which a lexical search ranks the session when its text matches more than
    * [[rankedPieces]]: the session's first ones in the order of [[tieBreak]] (owner decision Q83). */
  val rankedSessionPieces = 8
  /** The number of the reader's admitted pieces that match a text's words up to which the word leg of the retrieval
    * of pieces gives candidates of its own, its best [[candidatesPerLeg]]; above it the leg gives none, and the
    * vector leg's candidates keep their lexical credit ([[PieceRetrieval]], [[LexicalRanking]];
    * docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 4.4). PostgreSQL's own way of choosing its lexical
    * candidates in hybrid mode. */
  val hybridPieces = 10000
  /** The ordinal below which the statement for many matches looks for a session's first [[rankedSessionPieces]]
    * matching pieces before it reads the session's later ones (owner decision Q89): [[LexicalRanking]]. It changes
    * no answer, only what a search reads; 64 is the fastest of the values measured on production (2026-12-06). */
  val rankedWindow = 64
  /** The list rows below [[rankedWindow]] that the first step of the statement through the index of a list's place
    * must have found for each session of the reader's corpus, on average, and more, for the statement to go on
    * through the index (owner decision Q103): a text is ''dense'' when the first step's rows number more than this
    * many times the corpus' sessions ([[LexicalRanking]], `dense`). For a dense text most sessions are finished
    * below the window and the second step has little to read; for any other the second step asks the index for
    * most of the reader's lists to find a few rows, and the statement reads every matching row once instead, as it
    * did before the index. A heuristic of speed: no answer depends on it. 8 was chosen from one measurement, on a
    * copy of production's size (2026-12-06): the texts that the two steps answered faster than the statement
    * before them, or as fast, had 11.1 to 45.9 rows a session in the first step, and those they answered slower 2.0
    * to 6.8, alike with and without a filter. */
  val rankedDensity = 8
  /** Exactly equal scores are ordered by these columns of the candidates (ascending; a chunk of an earlier release has no
    * ordinal and comes after the ordered ones): a chunk's place in its session, not its id, which a publication assigns
    * anew (ingest-limits spec §5.6.2 "Ranking"). */
  val tieBreak: List[String] = List("session_id","ordinal","id")
  def tieBreakSql(prefix: String): String = tieBreak.map(prefix+_).mkString(",")
  def rankingLimit(mode: SearchMode): Int = if(mode==SearchMode.Hybrid) candidatesPerLeg*2 else candidatesPerLeg
  /** The order of a page's hits: by score descending, hits of equal score by session id ascending (the order of the
    * ids' texts, which is the order of their bytes). */
  val hitOrder: Ordering[SearchHit] = Ordering.by((hit: SearchHit) => (-hit.score,hit.session.id.toString))
  /** The order of a field's facet values: by count descending, values of equal count by code point. */
  val facetOrder: Ordering[Facet] = Ordering.by((facet: Facet) => (-facet.count.toLong,facet.value))(using Ordering.Tuple2(using Ordering.Long,TextOrder.codePoints))
  /** The fields of an instant's text that [[microsecond]] reads beside the instant: the year with its sign, the second,
    * the digits of the fraction and the hours of the offset. Every text `java.time.Instant.parse` accepts has this form. */
  private val instantFields = java.util.regex.Pattern.compile("([+-]?[0-9]{4,10})-[0-9]{2}-[0-9]{2}[Tt][0-9]{2}:[0-9]{2}:([0-9]{2})(?:\\.([0-9]{0,9}))?(?:[Zz]|[+-]([0-9]{2}):[0-9]{2}(?::[0-9]{2})?)")
  /** Whether the time rule places `text`: the ''domain'' of [[microsecond]], defined here once. It is the texts that
    * `java.time.Instant.parse` reads (a date, `T`, a time with its seconds and at most nine digits of a fraction, then
    * `Z` or an offset `+HH:MM` or `+HH:MM:SS`, the letters in either case), less those that PostgreSQL's cast to
    * `timestamptz` refuses:
    *
    *  - a year not written as the four digits `0001` to `9999`: the year `0000`, and any year with a sign;
    *  - an offset of 16 hours or more, in either direction;
    *  - the second `60` with a fraction that [[microsecond]] takes to one microsecond or more.
    *
    * Every place where a time of a filter enters or is read asks this one predicate (owner decision Q282). A bound
    * outside it is `invalid` ([[validate]]). An ingest and an upload refuse a start outside it `invalid`
    * (UploadValidation.metadata), so every start stored from then on is one a filter compares. A start stored before,
    * which may be any text `Instant.parse` reads, is no start to a filter when it is outside it ([[SearchIndex]],
    * ''Times''). It stands beside the rule whose domain it is, in the policy every backend applies: a backend that
    * computes the rule by other means (PostgreSQL: by its cast) has to place exactly these texts, and
    * SearchRulesPostgresTest holds PostgreSQL to it over generated texts of every form. */
  def places(text: String): Boolean = microsecond(text).isDefined
  /** Where a time filter places `text`, a bound or a session's stored `startedAt`: its microseconds since
    * 1970-01-01T00:00:00Z. The definition is what PostgreSQL's cast of the text to `timestamptz` computes (the two
    * sides of the comparison in PostgresSearch.filter), stated here so that any backend can compute it. None for a
    * text outside the domain, [[places]].
    *
    *  - '''The second.''' The date and the time of the text's own fields, less its offset. `24:00:00` is the start of
    *    the next day. The second `60`, which the JVM accepts as `23:59:60` only and reads as `23:59:59`, is the start
    *    of the next minute: `2026-02-03T23:59:60Z` is `2026-02-04T00:00:00Z`.
    *  - '''The fraction''' is ''not'' rounded as a decimal number. Its digits with the point before them are read as
    *    the nearest IEEE 754 binary64 number (`strtod`), that number is multiplied by 1,000,000 in binary64 arithmetic
    *    (to the nearest, a tie to the even one), and the product is rounded to the nearest whole number, a half to the
    *    even one (`rint`). The result, 0 to 1,000,000 microseconds, is added to the second: 1,000,000 is the next
    *    second. For a fraction that is not a whole number of microseconds and a half this is the nearest microsecond,
    *    as any rounding gives it. At a half the two binary steps decide: `.0001265` is 127 microseconds (its binary64
    *    number times 1,000,000 is 126.50000000000001), where the decimal rounding to the even one gives 126, and
    *    `.0001255` is 125 (125.49999999999999), where that gives 126. Of the 1,000,000 fractions `.dddddd5`, 11,550 are
    *    not at the even microsecond, 5,776 of them above it. Zeros after the last digit change nothing: `.0001265`
    *    and `.000126500` are one number.
    *
    * So a start `2026-02-03T00:00:00.000127Z` passes `before` `2026-02-03T00:00:00.0001265Z`. SearchRulesPostgresTest
    * holds PostgreSQL's cast equal to this function over every such half and over generated texts, and its time
    * filters over generated starts and bounds. */
  def microsecond(text: String): Option[Long] = scala.util.Try(java.time.Instant.parse(text)).toOption.flatMap { instant =>
    val fields=instantFields.matcher(text)
    if(!fields.matches()) None else {
      val year=fields.group(1); val leap=fields.group(2)=="60"
      val digits=Option(fields.group(3)).getOrElse(""); val offsetHours=Option(fields.group(4)).fold(0)(_.toInt)
      val fraction=if(digits.isEmpty) 0L else Math.rint(java.lang.Double.parseDouble("0."+digits)*1000000.0).toLong
      // The JVM's instant of a second 60 is that of the second 59.
      Option.when(year.length==4 && year!="0000" && offsetHours<16 && !(leap && fraction>0))((instant.getEpochSecond+(if(leap) 1L else 0L))*1000000L+fraction)
    }
  }
  /** Refuses a malformed filter (`invalid`): a project or a branch that is empty or longer than 256 characters, a time
    * that is no ISO-8601 instant or that the time rule does not place ([[places]]: a filter compares every bound it
    * admits), more than 32 tags, a tag that is empty or longer than 128 characters. */
  def validate(f: SearchFilter): Unit = {
    List(f.project,f.gitBranch).foreach(_.foreach(Check.text(_,256)))
    List(f.after,f.before).foreach(_.foreach { s =>
      Check(scala.util.Try(java.time.Instant.parse(s)).isSuccess,"invalid","invalid time filter")
      Check(places(s),"invalid","time filter out of range")
    })
    Check(f.tags.size<=32,"invalid","tag filter limit")
    f.tags.foreach(Check.text(_,128))
  }
  def validateQuery(q: SearchQuery,legacy: Boolean): Unit = {
    Check.page(q.offset,q.limit); Check(q.query.length<=2048,"invalid","query too long")
    Check(legacy || q.mode==SearchMode.Lexical || q.offset<rankingLimit(q.mode),"invalid","offset exceeds candidate ranking window")
  }
  def dimensions(config: Config): Int = {
    val n=config.embedding.dimensions
    Check(n>0 && n<=maxDimensions,"config",s"indexed embeddings require 1..$maxDimensions dimensions")
    n
  }
  /** The check of a query's vector, of an embedding space of `dimensions` dimensions, in its one place: that many
    * components, each finite as a 4-byte float, not all zero as 4-byte floats; else `invalid`. */
  def queryVector(values: List[Double],dimensions: Int): Unit =
    Check(values.size==dimensions && values.forall(v => v.isFinite && v.toFloat.isFinite) && values.exists(_.toFloat!=0.0f),"invalid","invalid search vector dimension/value")
  def vector(values: List[Double],config: Config): String = {
    queryVector(values,dimensions(config))
    values.mkString("[",",","]")
  }
  def configure(c: Connection): Unit = {
    CandidateSql.configureStatements.foreach(Sql.exec(c,_))
  }
  /** The least `work_mem` under which a lexical search with a text runs ([[configureLists]]). The statements that
    * read the word lists build the bitmap of every list that holds a word, and the statement for many matches
    * intersects it with the bitmap of the reader's sessions ([[Database.placeIndex]]). A bitmap that does not fit
    * `work_mem` keeps whole pages, and every list on such a page is read and tested again: measured on a copy of
    * 6.2 million lists (2026-12-06), with 4 MB the statement for many matches of a frequent word did not end within
    * 60 s, with 16 MB the one that reads through the index did not, and with 32 MB and with 64 MB both ran as with
    * any larger value. 64 MB is what the deployment measured gives the service's role. A threshold of cost: no
    * answer depends on it. */
  val minimumListWorkMemory = "64MB"
  /** Gives the transaction of `c` at least [[minimumListWorkMemory]] of `work_mem`, to its end and for it alone,
    * as [[ArchiveSearchPolicy.configureLexical]] gives the archive's search its own floor: a session that has more
    * keeps what it has, and the session's own value is back when the transaction ends. For a lexical search with a
    * text only. A hybrid search keeps the session's value: there `work_mem` is also what the vector scan's memory is
    * a multiple of ([[SearchPolicy.scanMemoryMultiplier]]), which is not the lists' to change. The statement's
    * one row is read to its end and nothing of it is taken: a read under a budget admits nothing while a result of
    * its transaction is open or was left unread. */
  def configureLists(c: Connection): Unit = {
    Sql.rows(c,"SELECT set_config('work_mem',greatest(pg_size_bytes(current_setting('work_mem')),pg_size_bytes(?))::text||'B',true)",minimumListWorkMemory)(_ => ())
    ()
  }
}
/** The sessions that carry a producer's session id, on PostgreSQL: one statement for [[SessionScope]]'s resolution
  * ([[PostgresSearch]]) and for the lookup of a read by that id ([[PostgresArchiveIndex.producerSessions]]). */
private[chronicle] object ProducerSessionRows {
  /** By each of `ids` that names a session, the sessions it names for `reader` ([[SessionScopePolicy.named]]): of the
    * sessions the reader may read whose source carries it, the reader's own or, when the reader owns none of that id,
    * all of them (`visible`: the archive's predicate of visibility over `ch_sources s`, with its three arguments),
    * each as its head revision describes it. At most [[SessionScopePolicy.resolutionRows]] rows are selected; more
    * than [[SessionScopePolicy.maximumSessions]] sessions named are refused `invalid`, never cut, by `bounded`, which
    * is given the count of the rows: [[SessionScopePolicy.bounded]] where a scope is resolved,
    * [[SessionScopePolicy.lookupBounded]], the same bound in the lookup's own words, where a read by the id is looked
    * up. The identity of a source is the same in every revision; the head's row is read. No index holds the
    * id: the statement reads the sources and, of each session the reader may read, the head's row of
    * `ch_revision_info`, so its cost is that of the reader's sessions and the same whether or not a session the reader
    * may not read carries an id (docs/drafts/20261202-1955-chronicle-session-scoped-search.md, 5.3, has the measure
    * and the index that would replace the scan). */
  def named(c: Connection,visible: String,reader: String,ids: List[String],bounded: Int => Unit): Map[String,List[ProducerSession]] = if(ids.isEmpty) Map.empty else {
    // The rule of names in the statement, so that its row bound cuts nothing the rule would have kept: of the sessions
    // that carry an id, the reader's own, or all of them when the reader owns none of that id.
    val rows=Sql.rows(c,s"WITH carrying AS MATERIALIZED(SELECT i.source->>'producerSessionId' AS producer,s.id,s.owner,i.source->>'subagentId' AS subagent FROM ch_revision_info i JOIN ch_sources s ON s.id=i.session_id AND s.revision=i.revision WHERE i.source->>'producerSessionId'=ANY(ARRAY(SELECT jsonb_array_elements_text(?::jsonb))) AND $visible) "+
      s"SELECT c.producer,c.id,c.owner,c.subagent FROM carrying c WHERE c.owner=? OR NOT EXISTS(SELECT 1 FROM carrying own WHERE own.producer=c.producer AND own.owner=?) LIMIT ${SessionScopePolicy.resolutionRows}",
      io.circe.Json.arr(ids.map(io.circe.Json.fromString)*).noSpaces,reader,reader,reader,reader,reader)(r => r.getString("producer") -> ProducerSession(r.getObject("id",classOf[UUID]),r.getString("owner"),Option(r.getString("subagent"))))
    bounded(rows.size)
    rows.groupMap(_._1)(_._2)
  }
}
/** How [[PostgresSearch]] ranks for a text that matches very many pieces, in lexical mode (owner decision Q83). To rank every matching piece a statement reads the piece's word list, computes
  * its score and decides the reader's access, piece by piece; a single word that stands in 1.5 million pieces ran
  * into the statement deadline that way.
  *
  *  - While the text matches at most `rankedPieces` pieces of the reader's corpus (after authorization, the filter
  *    and the scope) every one of them is ranked.
  *  - Above that every session with a matching piece is still found and counted, and a session is ranked by its first
  *    `sessionPieces` matching pieces alone, "first" in the order of [[SearchPolicy.tieBreak]] (a piece's place in its
  *    session, then its id): its score and the piece that represents it are the best of those. A session with at
  *    most `sessionPieces` matching pieces is ranked as ever.
  *
  * Two statements serve this ([[PostgresSearch.statement]]). `manyAbove` chooses between them before either runs, by
  * one count that reads no list ([[PostgresSearch.together]]): the number of word lists that hold the text's words
  * together, an upper bound of the matching pieces. At most `manyAbove` such lists: the statement that ranks every
  * matching piece, which is the only one a search ran before this rule and is unchanged by it. More: the statement
  * for many matches, which counts the reader's matching pieces itself and ranks every one of them while they are at
  * most `rankedPieces`. The product runs with `manyAbove` equal to `rankedPieces`; a test sets it apart, and -1 sends
  * every search with a text to the statement for many matches.
  *
  * `window` is no part of the rule: no answer depends on it. It is how the statement for many matches finds a
  * session's first `sessionPieces` matching pieces without numbering every matching piece (owner decision Q89). A
  * session with that many matching pieces at an ordinal below `window` is ranked by the first of those, and nothing
  * of it from `window` on is tested, sorted or numbered; of the other sessions alone the statement goes on to the
  * matching pieces from `window` on. At least 1; a value above every ordinal makes the first step the whole.
  *
  * `place` is no part of the rule either: no answer depends on it. It says whether a search takes the forms of the
  * statement for many matches that read the lists through the index of a list's place ([[PlaceForms]]). The
  * product does; a suite withholds them, to hold their answers to those of the statement that does not.
  *
  * `dense` is no part of the rule either: no answer depends on it. After its first step the statement through the
  * index (without a scope) goes on to its second step only for a text whose first step found more rows than `dense`
  * times the corpus' sessions, and reads every matching row once for any other ([[SearchPolicy.rankedDensity]]). At
  * least 0, with which every text that has a row below the window is dense; a suite sets it to both ends.
  *
  * `hybridPieces` is the bound of the word leg of the retrieval of pieces ([[SearchPolicy.hybridPieces]],
  * [[PieceRetrieval]]), which a hybrid search runs on, and of nothing in the statements above
  * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 4.4). The leg reads at most `hybridPieces`+1 of the
  * reader's admitted pieces of its reach whose list satisfies the text: under [[WordReach.Embedded]], which the
  * agents' search names, the pieces of a compatible profile; under [[WordReach.Every]], which only the web's Search
  * is to name, the pieces of every profile, so that a piece of a session that waits after a change of the
  * embedding model counts to the bound and may be a candidate by its words alone. At most `hybridPieces`: its
  * candidates are the best [[SearchPolicy.candidatesPerLeg]] of them. More: it has none of its own, and the text's
  * words only give the lexical credit to the vector leg's candidates that satisfy it. The leg reads in one of two
  * forms: through the word index, with the admission tested on each list it returns, where the search admits at
  * least half of the published sessions, where the text has no indexable part, or where the session's `work_mem`
  * is under [[SearchPolicy.minimumListWorkMemory]]; else through the word index and the index of a list's place
  * together, over the admitted sessions. No answer depends on the form. In a statement that walks the vector
  * index under a filter without a scope, where its door gives the relation's select for one session
  * ([[Admission.session]]: the agents' door does, and the web's for a clause with a field and no field
  * `tag:`), the leg, behind its gate (the text has a word left after its normalization, and under
  * [[WordReach.Embedded]] the vector leg has a full window) and where the text has an indexable part, first
  * reads, through the word index, at most `hybridPieces`+1 of the lists of every session that hold the text's
  * words together, and where they are at most `hybridPieces` it
  * tests the piece of each of them itself and takes neither form ([[PieceRetrieval]]); no answer depends on that
  * either. At least 0; a suite sets it apart. */
final case class LexicalRanking(rankedPieces: Int,sessionPieces: Int,manyAbove: Int,window: Int,private[chronicle] val place: PlaceForms=PlaceForms.Sent,dense: Int=SearchPolicy.rankedDensity,hybridPieces: Int=SearchPolicy.hybridPieces) {
  Check(rankedPieces>=0 && sessionPieces>=1 && manyAbove>= -1 && window>=1 && dense>=0 && hybridPieces>=0,"config","invalid lexical ranking")
}
/** Whether a search whose text takes the statement for many matches is sent the forms of that statement that read
  * the lists through the index of a list's place ([[Ranked.Placed]]; [[Database.placeIndex]], migration 042).
  * `Sent`: the product ([[LexicalRanking.production]]; nothing of a configuration or of a request sets it).
  * `Withheld`: every such search is sent the statement that reads every matching row ([[Ranked.Many]]), which the
  * product keeps for a text with a phrase and for one without an indexable part; a suite takes it as the oracle of
  * the forms through the index. It switches that choice and nothing else: not the count, not the scoped statement
  * for few matches, not the working memory. */
private[chronicle] enum PlaceForms { case Sent, Withheld }
/** The statement a lexical search with a text takes ([[PostgresSearch.statement]], [[LexicalRanking]]).
  *
  *  - `Every`: the statement that ranks every matching piece, for a text whose words stand together in at most
  *    `manyAbove` lists.
  *  - `Many`: the statement for many matches that reads the row of every matching list once (`matched`). For a
  *    text with a phrase, without a scope: a phrase's lists must be read to compare the places of its words, and the
  *    two steps would read them where this statement's own steps read rows it already has. And for a text without
  *    an indexable part, with or without a scope: the word index answers nothing for it.
  *  - `Placed`: the statement for many matches that reads the lists through the index of a list's place: without a
  *    scope, for a text without a phrase, in two steps; under a scope, for every text with an indexable part. */
private[chronicle] enum Ranked { case Every, Many, Placed }
object LexicalRanking {
  val production: LexicalRanking = LexicalRanking(SearchPolicy.rankedPieces,SearchPolicy.rankedSessionPieces,SearchPolicy.rankedPieces,SearchPolicy.rankedWindow,hybridPieces=SearchPolicy.hybridPieces)
}
/** `ann`: the statement holds a semantic leg (CTE `ann`) whose rows the page reports. */
private[chronicle] final case class SearchStatement(sql: String,args: List[Sql.Param],ann: Boolean=false)
/** [[SearchIndex]] on PostgreSQL.
  *
  * '''Time filters.''' A bound is cast to `timestamptz`: the cast is the definition of [[SearchPolicy.microsecond]],
  * and [[SearchPolicy.validate]] admits only a bound the cast reads. A stored start is compared through
  * [[PostgresSearch.start]]: cast where the cast reads it, and no start where it does not, which is the port's rule
  * for a start outside the domain ([[SearchIndex]], ''Times''). So no statement fails on a stored start, whichever
  * rows its plan casts. That matters beyond a reader's own corpus: where the corpus relation of `facets` and `tags`
  * (`facetCorpus`) is planned with the comparison as a filter of a scan of `ch_revision_info`, the start of every
  * stored revision is cast, whoever owns it and whether or not it is published. Until owner decision Q282 the cast
  * was unguarded there, and one stored start that it refuses failed every reader's time-filtered `facets` and tag
  * catalog with the statement's failure.
  *
  * Of the texts `java.time.Instant.parse` reads, the only ones an ingest has ever admitted as a start, the cast reads
  * exactly [[SearchPolicy.places]]: SearchRulesPostgresTest holds the expression equal to the rule over generated
  * texts of every form, and the filters to it over generated stored starts. */
object PostgresSearch {
  /** The start a time filter compares, in SQL, of the stored text `text` (an SQL expression): the `timestamptz` the
    * cast makes of it where the cast reads it, else NULL, which passes no bound, as the start of a session without
    * one passes none. `pg_input_is_valid` (PostgreSQL 16 and later; the service runs on 18) asks the cast's own input
    * function whether it reads the text, so the two cannot disagree, and CASE fixes their order: the cast is not
    * evaluated for a text it refuses. No stored value fails the expression, wherever a plan evaluates it. */
  private[chronicle] def start(text: String): String = s"CASE WHEN pg_input_is_valid($text,'timestamptz') THEN ($text)::timestamptz END"
  /** What `querytree` gives for a query without an indexable part (only negated terms, or a negated term beside
    * `or`): such a query may match any list. A lexeme stands in quotes in a tree, so no tree of a lexeme is this
    * text. */
  private[chronicle] val unindexable = "T"
  /** The lock statement of a search by meaning, sent before the first statement of the retrieval of pieces
    * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 4.9). A start of another process locks the tables in
    * the order of its migrations, and the retrieval's statements name these three in another order than a search of
    * the release before the stored forms did; this statement names them in that release's order first, so that a
    * search and a start wait for each other in no cycle. The mode is the one a read of them takes. */
  private[chronicle] val pieceLocks = "LOCK TABLE ch_search_chunks,ch_revision_info,ch_lineage_segments IN ACCESS SHARE MODE"
  /** The sessions that a search of `reader` admits where neither a filter nor a scope restricts, as the relation
    * `admitted` with the columns id and published alone ([[Admission.ids]]): the sources that are no tombstone and
    * whose published generation is set (`published` is not null), of the owners that the index shows the reader
    * (PostgresArchive.indexedOwners). The owners are selected once a statement, as an array, and no generation's
    * row is read: a statement that walks the vector index pays for one pass over the sources, where the relation
    * with the generations' columns asks the owner's conditions and reads a generation once a session.
    *
    * Its sessions are those of the relation that a door renders without a filter and a scope in every state in
    * which each `published` that is set names a row of ch_generations. Every writer of the server keeps that, and
    * no constraint does: the column references nothing; a publication sets it to the generation whose staged row
    * it removes in the same transaction, and a purge clears it before it deletes the source's generations. In the
    * other state a source whose `published` names no row is a row here and none there. No row of such a session
    * is found with either relation: no search row of it is a piece of its published generation
    * ([[GenerationRows.publishedPiece]]: a search row's generation references a generation's row), and no list
    * row, which carries its search row's generation (the trigger that writes the lists and the two fills of them
    * copy it; no constraint says so); and what reads a session's lineage joins the generations' rows to this
    * relation itself ([[PieceRetrieval]], `lineages`). But the count that chooses the form of the word leg
    * (`form`) counts such a source with this relation and not with the other, so the leg can read in the other
    * form there: the same rows in either form. A test of the generation's row here would make every statement
    * that holds this relation read the generations, for a state that no writer leaves and in which no answer
    * differs. Arguments: the reader, three times. */
  private[chronicle] def admittedIds(archive: PostgresArchive,reader: String): SearchStatement =
    SearchStatement(s"admitted AS MATERIALIZED(SELECT s.id,s.published FROM ch_sources s WHERE s.published IS NOT NULL AND s.owner=ANY(ARRAY(${archive.indexedOwners})) AND NOT s.tombstone)",List(reader,reader,reader))
  /** The query, in SQL, that matches every word list holding together the words of the query whose tree is `tree`
    * (an SQL expression: the text `querytree` gives for a `tsquery`, which is the query without its negated parts):
    * each phrase operator (`<->`, `<2>` ...) of the tree is read as AND. It matches every list the query matches,
    * and the index answers it without reading a list, where a phrase has every list that holds its words read to
    * compare their places. The replacement works on the tree's text; it cannot meet a lexeme: the bound text is
    * [[WordRule.websearch]]'s, whose words are of letters and digits alone, so no lexeme holds a `<`. Not for a tree
    * that is [[unindexable]]: read as a query, that text is a word. */
  private[chronicle] def together(tree: String): String = s"regexp_replace($tree,'<(-|[0-9]+)>','&','g')::tsquery"
  /** Whether the query `query` (an SQL expression of the type `tsquery`) has a phrase, in SQL: its text holds a
    * phrase operator (`<->`, `<2>` ...), also inside a negated part. This is PostgreSQL's reading of the bound text:
    * a quoted term of several lexemes, or a run that [[WordRule.websearch]] quotes, is a phrase; a quoted term of
    * which stemming and the stop words leave one lexeme is none. A lexeme holds no `<` ([[together]]). */
  private[chronicle] def phrased(query: String): String = s"$query::text ~ '<(-|[0-9]+)>'"
  /** The stored form of the vectors of the space that a semantic leg compares in: every statement with such a leg is
    * built by it, from the read that verified the space's descriptor (IndexProfiles.semantic). A statement without
    * a leg is built without one. */
  private[chronicle] def compared(stored: Option[StoredVector]): StoredVector =
    stored.getOrElse(throw DomainError("internal","a semantic leg without the stored form of its embedding space"))
  /** A query's vector as the parameter of a statement of a space whose vectors are stored as `stored` says, checked
    * as the port says ([[SearchPolicy.queryVector]]). Of the form `piece`: its components as they were given, which
    * the statement casts to `vector`. Of the form `text`: the one conversion of the server
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R15: scaled to unit length, then rounded as
    * the stored type rounds), which the statement casts to the space's stored type. */
  private[chronicle] def queryVector(stored: StoredVector,values: List[Double],config: Config): String = stored match {
    case StoredVector.Piece => SearchPolicy.vector(values,config)
    case text: StoredVector.Text => SearchPolicy.dimensions(config); text.query(values).mkString("[",",","]")
  }
  /** The type to which a statement of a space of that form casts the query's vector. */
  private[chronicle] def vectorType(stored: StoredVector): String = stored match { case StoredVector.Piece => "vector"; case text: StoredVector.Text => text.parameter }
  /** The columns of a list row that the statement for many matches and the retrieval of pieces carry. */
  private[chronicle] val listRow = "id,generation,session_id,revision,ordinal"
  /** [[listRow]] of the row `alias`. */
  private[chronicle] def listed(alias: String): String = listRow.split(',').map(alias+"."+_).mkString(",")
  /** What a row `ch` of the lists carries of its session `c` beside itself: `own`, and for a row of another
    * generation the lineage and version its test needs. */
  private[chronicle] val kept = "c.published=ch.generation AS own,CASE WHEN c.published<>ch.generation THEN c.lineage END AS lineage,CASE WHEN c.published<>ch.generation THEN c.lineage_version END AS lineage_version"
  /** The compatible profiles, selected once a statement, as a condition on the list row `ch` with its AND: a list
    * row is of one of them exactly when the test of one row (IndexProfiles.compatibleSql of its profile) passes.
    * Argument: the space. */
  private[chronicle] def compatibleProfiles: String = s"ch.profile=ANY(ARRAY(SELECT known.profile FROM ch_index_profiles known WHERE ${IndexProfiles.compatibleSql("known.profile")})) AND "
  /** The relation `name`: the matching list rows of the sessions of `sessions` (a relation of ids) at the
    * ordinals `ordinals` (a condition, or none), as `matched` has its rows, read through the index of a list's
    * place. Inside the fence (OFFSET 0) nothing but the lists is read: the sessions are an array that a subquery
    * makes, whose length the planner does not know, the ordinals a range of the same index, and the words a
    * query it cannot see, so that it has one fixed estimate for each and intersects the two indexes. The rows
    * are then given their sessions' rows of the corpus. That join is an inner join by its WHERE, which keeps the
    * pairs alone, and is written as a full join for its plan: PostgreSQL executes a full join by hashing or by
    * merging, never by a loop. Written as an inner join it could be planned as a loop over the fence's rows
    * with the corpus read again for each, wherever the planner takes both for a few rows: it takes a fence for
    * a few always, and the corpus under a filter (9 sessions estimated where 5,731 passed, on a copy of
    * production's size), and the loop would then compare hundreds of thousands of rows with thousands. The
    * pairs are chosen inside a CASE, which the planner does not read as a condition on either side and so does
    * not use to make the join an inner one. Should a later PostgreSQL reduce it all the same, no answer
    * changes: the rows are those of the inner join either way, and the cases of SearchManyMatchesTest that read
    * the join's kind in an executed plan fail. Which side is hashed is the planner's choice. Measured on one
    * copy of production's size (2026-12-06; that copy's plans): the corpus in 124 of 124 such joins, at most
    * 1,174 kB in one batch, also where the fence returned 584,537 rows and where the corpus was estimated at
    * 9 sessions. Were it the fence, a row of it takes about 100 bytes of the hash memory (a table of the
    * author's: 60 MB for 600,000 rows; beyond `work_mem` times `hash_mem_multiplier` in batches on disk).
    * `compatible`: a condition on the row's profile, with its AND ([[compatibleProfiles]]), or nothing. `corpus`:
    * the name of the relation of the reader's sessions with which the rows are joined, the corpus of this comment.
    * Arguments: those of `compatible`. */
  private[chronicle] def reached(name: String,sessions: String,ordinals: String,compatible: String,corpus: String): String =
    s"$name AS MATERIALIZED(SELECT ${listed("ch")},$kept FROM (SELECT ${listed("ch")} FROM ch_search_words ch WHERE uuid_send(ch.session_id)=ANY(ARRAY(SELECT uuid_send(x.id) FROM $sessions x))$ordinals AND ${compatible}ch.words @@ (SELECT together FROM asked) AND CASE WHEN (SELECT plain FROM asked) THEN true ELSE ch.words @@ (SELECT query FROM asked) END OFFSET 0) ch FULL JOIN $corpus c ON c.id=ch.session_id WHERE CASE WHEN ch.id IS NULL THEN false ELSE c.id IS NOT NULL END)"
}
final class PostgresSearch(db: Database, archive: PostgresArchive,config: Config,budget: SemanticLegBudget,ranking: LexicalRanking) extends SearchIndex {
  def this(db: Database,archive: PostgresArchive,config: Config,budget: SemanticLegBudget) = this(db,archive,config,budget,LexicalRanking.production)
  def this(db: Database,archive: PostgresArchive,config: Config) = this(db,archive,config,SemanticLegBudget.production)
  private val retrieval=new PieceRetrieval(config,budget,ranking)
  /** Whether a filter restricts: it has one of its five fields. */
  private def restricts(f: SearchFilter): Boolean = f.project.nonEmpty || f.gitBranch.nonEmpty || f.after.nonEmpty || f.before.nonEmpty || f.tags.nonEmpty
  /** Under a filter, what the relation `admitted` and the relation `corpus` read, from their FROM to the filter's
    * conditions (unit FR of the campaign of the embedding models, the filter's relation; migration 045): a session
    * `s` with its published generation `g` and that generation's revision's row `r` where it is not marked
    * superseded, of the owners that the index shows the reader, asked once a statement as an array
    * (PostgresArchive.indexedOwners), and no tombstone. The flag stands in the join's condition so that the planner
    * can read the rows through the index of the rows that are not marked ([[Database.projectIndex]]), whose
    * predicate it is. The row of a published generation's revision is never marked ([[SupersededRevisions]], the
    * invariant), so the join has the rows that it has without the flag. Arguments: the reader, three times, in
    * PostgresArchive.indexVisible's order. */
  private val unmarked=s"ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision AND NOT r.superseded WHERE s.owner=ANY(ARRAY(${archive.indexedOwners})) AND NOT s.tombstone"
  /** The filters of a relation with ch_sources `s`, the published revision's metadata `r.metadata` and the published
    * ch_generations row `published` (none: the tag filter reads the generation of `s.published`). `keyed`: the
    * project's condition is asked of the first [[Database.projectKeyCharacters]] characters of the row's project,
    * the first key of [[Database.projectIndex]], so that the index can answer it; else of the whole project. The
    * two are true of the same rows: [[SearchPolicy.validate]] admits a filter's project of at most 256 characters,
    * and such a text equals the first 257 characters of a row's project exactly where it equals the project
    * ([[Database.projectKeyCharacters]] says why it is 257). The argument is the filter's project in both. */
  private def filter(f: SearchFilter,published: Option[String],keyed: Boolean): (String,List[Sql.Param]) = {
    SearchPolicy.validate(f)
    val b = List.newBuilder[String]; val p = List.newBuilder[Sql.Param]
    f.project.foreach { s => b += (if(keyed) s"left(r.metadata->>'project',${Database.projectKeyCharacters})=?" else "r.metadata->>'project'=?"); p += s }
    f.gitBranch.foreach { s => b += "r.metadata->>'gitBranch'=?"; p += s }
    val started=PostgresSearch.start("r.metadata->>'startedAt'")
    f.after.foreach { s => b += s"$started>=?::timestamptz"; p += s }
    f.before.foreach { s => b += s"$started<=?::timestamptz"; p += s }
    val generated=published.fold(s"ch_generations tagged_g CROSS JOIN LATERAL ${GenerationRows.tags("tagged_g.id","tagged_g.lineage","tagged_g.lineage_version")} tagged WHERE tagged_g.id=s.published AND")(g => s"${GenerationRows.tags(s"$g.id",s"$g.lineage",s"$g.lineage_version")} tagged WHERE")
    f.tags.foreach { s => b += s"((r.metadata->'tags') @> ?::jsonb OR EXISTS(SELECT 1 FROM $generated tagged.tag=?))"; val tag=io.circe.Json.arr(io.circe.Json.fromString(s)).noSpaces; p += tag; p += s }
    (b.result().map(" AND "+_).mkString,p.result())
  }
  /** The sessions a scope names, as the statements of one read take them: the ids of the sessions the reader may read
    * that the scope names, resolved in the read's state before any of its statements ranks, counts or limits, as one
    * `uuid[]` literal in the order of the ids' texts. None: no scope, and no statement of the read differs from a read
    * without one. An id that names nothing and an id of a session the reader may not read leave the same literal, so the
    * same statements run for both. `sessionIds` cost one lookup of `ch_sources` by its key each; `producerSessionIds`
    * one statement over the reader's sessions ([[ProducerSessionRows]]). Each statement selects at most
    * [[SessionScopePolicy.resolutionRows]] rows, and a scope of more than [[SessionScopePolicy.maximumSessions]]
    * sessions is refused ([[SessionScopePolicy.bounded]]). Nothing is charged for the rows: they are ids that never
    * leave the read. */
  private def scoped(c: Connection,reader: String,scope: SessionScope): Option[String] = Option.when(!scope.isEmpty) {
    val byId=if(scope.sessionIds.isEmpty) Nil else
      Sql.rows(c,s"SELECT s.id FROM ch_sources s WHERE s.id=ANY(?::uuid[]) AND ${archive.visible} LIMIT ${SessionScopePolicy.resolutionRows}",scope.sessionIds.distinct.mkString("{",",","}"),reader,reader,reader)(_.getObject(1,classOf[UUID]))
    val byProducer=ProducerSessionRows.named(c,archive.visible,reader,scope.producerSessionIds.distinct,SessionScopePolicy.bounded).values.flatten.map(_.id)
    val ids=(byId++byProducer).map(_.toString).distinct.sorted
    SessionScopePolicy.bounded(ids.size)
    ids.mkString("{",",","}")
  }
  /** The predicate of a scope on `column`, a session's id, and its argument (none without a scope). */
  private def within(column: String,scope: Option[String]): (String,List[Sql.Param]) = scope.fold(("",List.empty[Sql.Param]))(ids => (s" AND $column=ANY(?::uuid[])",List(ids)))
  /** The predicate of a scope on `column`, the session of a list row that the word index returned, and its argument
    * (none without a scope): whether the session is one of the scope's, asked of a hashed set of their ids. The
    * set is made once a statement, by one cast of the bound literal, and a row is tested in constant time, before
    * its access is decided. [[within]] on such a row is a filter that casts the literal again for every row (the
    * driver binds it as a string, and the cast of a string is no constant to the planner): 0.45 ms a row under a
    * scope of 1,000 sessions, measured on production (2026-12-06). The membership stands inside a CASE, which is
    * never made a join, so the form does not depend on a value the planner sees or on its estimates: a cached
    * generic plan is the same plan. It is no condition of an index: such a statement reaches its rows through
    * the word index alone, as it did. */
  private def among(column: String,scope: Option[String]): (String,List[Sql.Param]) =
    scope.fold(("",List.empty[Sql.Param]))(ids => (s" AND CASE WHEN $column IN (SELECT named.id FROM unnest(?::uuid[]) named(id)) THEN true END",List(ids)))
  /** The reader's corpus as the relation `corpus`, a term of a WITH list: one row a session the reader may read whose
    * owner's indexing is on, that has a published generation, passes the filter and is in the scope, with the
    * generation's id, lineage and lineage version and the metadata of the generation's revision. Under a filter it
    * reads the revision's row that is not marked superseded, asks the owners once and asks a project by the first
    * key of the index of those rows (`unmarked`; [[filter]], `keyed`), as [[admitted]]'s relation does under a
    * filter (unit FR of the campaign of the embedding models, the filter's relation). It has a row for exactly the
    * sessions that the text of before that unit had under the same filter: the row of a published generation's
    * revision is never marked ([[SupersededRevisions]], the invariant), the owners' array admits the sources that
    * the visibility admits (PostgresArchive.indexedOwners), and a project's two conditions are true of the same
    * rows ([[filter]]). Without a filter its text is the one of before that unit: it names no flag and asks the
    * visibility of each source. */
  private def corpus(reader: String,f: SearchFilter,scope: Option[String]): SearchStatement = {
    val (in,ids)=within("s.id",scope)
    if(restricts(f)) {
      val (fs,p)=filter(f,Some("g"),true)
      SearchStatement(s"corpus AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version,r.metadata FROM $unmarked$fs$in)",List(reader,reader,reader)++p++ids)
    } else SearchStatement(s"corpus AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version,r.metadata FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision WHERE ${archive.indexVisible}$in)",List(reader,reader,reader)++ids)
  }
  /** The admission of the agents' door for the retrieval of pieces ([[PieceRetrieval]];
    * docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 4.2): the relation `admitted`, one row a session
    * the reader may read whose owner's indexing is on, that has a published generation, passes the filter and is in
    * the scope. Without a filter it joins no revision's row: the sources, their published generations, the
    * visibility and the scope. With one it is [[corpus]]'s text less the column of the metadata. Under a scope
    * also what today's scoped leg tests of a piece's session: the visibility and the filter as [[statement]] reads
    * them of each row, which reads no mark. Without a filter and without a scope also a list of ids, whose sessions
    * are the relation's in every state in which each `published` that is set names a row of ch_generations
    * ([[PostgresSearch.admittedIds]], which says what holds in the other state). With a filter and without a scope
    * also the relation's select for one session ([[Admission.session]]): the session whose id it is given with its
    * published generation and that generation's revision's row, and the filter of them, with what the visibility
    * asks of an owner asked of the owners' array, which does not depend on the session and is selected once for
    * each place of a statement that holds the select, not once for each session it is asked for
    * (PostgresArchive.indexedOwners: a source passes exactly when its owner is one of them and it is no
    * tombstone). Two things of the relation it does not have
    * (unit FR of the campaign of the embedding models, the filter's relation): it does not ask whether the
    * revision's row is marked superseded, and it asks a project of the row's whole project, where the relation
    * asks the first [[Database.projectKeyCharacters]] characters. It reads one session's row by its key, for
    * which the index of the rows that are not marked is no better path, and its text is the one of before that
    * unit. It has a row for a session exactly where the relation has one: the row of a published generation's
    * revision is never marked ([[SupersededRevisions]], the invariant), and for a filter's project the two
    * conditions are true of the same rows ([[filter]]). Arguments: the reader, three times, then the filter's,
    * as the relation has them. */
  private[chronicle] def admitted(reader: String,f: SearchFilter,scope: Option[String]): Admission = {
    val filtered=restricts(f)
    val (in,ids)=within("s.id",scope)
    val visible: List[Sql.Param]=List(reader,reader,reader)
    // Under a filter, the relation's select for one session: a session with its published generation and that
    // generation's revision, and the filter of them. The relation has them from `unmarked`.
    val revised="ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision"
    val (gs,gp)=filter(f,Some("g"),false)
    // The relation's own conditions: the project in the form of the index's first key, with the same arguments.
    val (ks,kp)=filter(f,Some("g"),true)
    val relation=if(filtered) SearchStatement(s"admitted AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version FROM $unmarked$ks$in)",visible++kp++ids)
      else SearchStatement(s"admitted AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE ${archive.indexVisible}$in)",visible++ids)
    val session=Option.when(filtered && scope.isEmpty)((id: String) => SearchStatement(s"SELECT true FROM $revised WHERE s.id=$id AND s.owner=ANY(ARRAY(${archive.indexedOwners})) AND NOT s.tombstone$gs",visible++gp))
    val (fs,fp)=filter(f,None,false)
    Admission(relation,filtered,scope.map(named => ScopedSessions(named,SearchStatement(s"${archive.indexVisible}$fs",visible++fp))),Option.when(!filtered && scope.isEmpty)(PostgresSearch.admittedIds(archive,reader)),session)
  }
  private def facetCorpus(reader: String,f: SearchFilter,scope: Option[String]): SearchStatement = {
    val relation=corpus(reader,f,scope)
    SearchStatement("WITH "+relation.sql,relation.args)
  }
  private[chronicle] def statement(reader: String,q: SearchQuery,vector: Option[List[Double]],stored: Option[StoredVector]): SearchStatement = statement(reader,q,vector,stored,LegPass.Index)
  private[chronicle] def statement(reader: String,q: SearchQuery,vector: Option[List[Double]],stored: Option[StoredVector],pass: LegPass): SearchStatement = statement(reader,q,vector,stored,pass,None)
  /** `scope`: the sessions the read is confined to ([[scoped]]). The predicate stands on the piece's own `session_id`,
    * beside the authorization of the piece's session, so that a plan reaches a scope's pieces through their index.
    *
    * A mode that ranks by meaning has the relations of the retrieval of pieces ([[PieceRetrieval.candidates]];
    * docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 5.2) over the reader's admitted sessions
    * ([[admitted]]), with the typed text as its one text, in the way that `pass` and `scope` name: the pass through
    * the index the walk of the vector index, the exact pass the admitted sessions' pieces, and the exact pass under
    * a scope the scope's ranking. The pass through the index with a scope is the walk confined to the scope's
    * admitted sessions, a statement that no search sends: [[run]] ranks a scope exactly. `stored` is the stored form of the vectors of the configured embedding space, by which those
    * relations are built; None for the lexical mode's statement, which reads no vector. No ranking chooses another
    * statement of these modes. What follows is of lexical mode.
    *
    * The text is matched against the pieces' word lists (`ch_search_words`: one row a search row, with the search
    * row's generation, session, revision and profile and the chunk's ordinal beside the list), rewritten term by term
    * as the lists are cut ([[WordRule.websearch]]). Lexical mode reads the lists alone. `ch` is the row the
    * statement selects by: a list row where the text selects.
    *
    * The empty query in lexical mode (the typed text empty) has no word to start from and reads no list: every
    * search row is a candidate, of the score `ts_rank_cd` gives an empty query, so that a scope reaches its pieces
    * through the index of their sessions (`ch_search_session`), which the lists do not have.
    *
    * `many`: the statement for many matches ([[LexicalRanking]]), which [[bound]] chooses for a text in lexical
    * mode; nothing else differs by it. Where the text selects, the other statement decides the reader's
    * access, reads the list and computes the score for every matching piece. This one decides the access once a
    * session: `corpus` is the reader's sessions, as [[facets]] has them. `picked` is the matching pieces of their
    * published generations ([[GenerationRows.piece]]): all of them while they
    * are at most `rankedPieces`, else each session's first `sessionPieces` in the order of the tie-break. Only their
    * lists are read and ranked, by the same score, and from there the statement is the other one: each session's
    * best piece is kept. Both statements admit the same
    * pieces: the access check of a piece reads the metadata of the piece's own revision where the piece is the
    * published generation's own row, and this one that of the generation's revision, which is the same revision in
    * every row a publication writes.
    *
    * How `picked` is made (owner decision Q89; before it every matching piece was tested, sorted and numbered):
    *
    *  - `matched` is the list rows of the reader's sessions that match the text, found through the lists' index and
    *    taken without their lists. It is the one read of the word index and the one join with the corpus, and nothing of it is
    *    tested here. A row has `own`: whether it is a row of its session's published generation, which is a piece
    *    without a further test; a row of another generation has its session's lineage and version beside it, which
    *    are all that its test needs ([[GenerationRows.piece]]: a probe of the lineage's segments).
    *  - `many` decides whether the pieces number more than `rankedPieces`, exactly, by the cheapest of three ways,
    *    which a CASE takes in their order. More own rows than that: they do (`above`), and no row was tested. No
    *    more rows of both kinds than that: they do not. Between the two the pieces are counted: `whole` is every
    *    piece of `matched`, each row of another generation tested once, which is what the statement before the two
    *    steps did for every search. `tested`: the second or the third way, so that `whole` is, or may be, made.
    *  - Not `above`: `picked` is `whole`, every piece.
    *  - `above`, two steps with W = `window` and K = `sessionPieces`. `win` is the pieces at an ordinal below W of
    *    every session of the corpus, `head` each session's first K of them. `unfinished` is the sessions of the
    *    corpus with fewer than K in `head` (also with none). `rest` is the pieces from W on of the unfinished
    *    sessions alone, and `picked` is each session's first K of `head` and `rest` numbered together. A finished
    *    session has its first K pieces in `head` and nothing in `rest`; an unfinished one has all its pieces below
    *    W in `head` and all from W on in `rest`, which together are all its pieces: the two steps pick what
    *    numbering every piece picked. (`head`, at most K rows a session, is so sorted twice. No relation holds a
    *    row a place that a session could still fill: nothing grows with K but what is picked.) Both steps take
    *    the pieces from `whole` where it was made for the count
    *    (`tested`), so that no row is tested twice, and test the rows of `matched` themselves where it was not: the
    *    rows of another generation below W, and from W on those of the unfinished sessions; a row from W on of a
    *    session that the first step finished is never tested, sorted or numbered.
    *
    * What the form keeps from the planner. The planner knows nothing of how many lists hold a word (no statistics
    * of `words`, by design) and little of how many sessions a filter leaves, so its estimates of `matched` and of
    * everything read from it are a few rows, whatever the millions. Nothing after `matched` is therefore left to
    * its choice:
    *
    *  - No relation after `matched` joins. A step scans `matched` (or `whole`); whether a row's session is
    *    unfinished is asked of a hashed set of their ids (`IN` inside a CASE, which is never made a join; the
    *    planner hashes the set while its estimate of the unfinished sessions, 40 bytes each, fits the hash memory:
    *    3.3 million of them under a `work_mem` of 64 MB, 209,715 under PostgreSQL's default of 4 MB).
    *    The sessions with fewer than K in `head` are found by grouping the corpus and `head` together.
    *  - Which branch runs is decided as the statement runs: each is gated by a scalar subquery of `many` (a
    *    one-time filter of the plan; a branch that is not taken is not executed).
    *  - What is tested is decided by a CASE, which evaluates in its order: a row is tested only after its ordinal
    *    and, in the second step, its session have admitted it.
    *
    * W is a literal of the text, K and `rankedPieces` are bound as they were; no branch and no test depends on a
    * value being known to the planner, so a cached generic plan does the same work.
    *
    * `ranked` ([[Ranked]]; `many` above is `Many`). What is said of the statement for many matches so far is `Many`:
    * it reads the row of every matching list, which for a word in most lists is most rows of the table. `Placed`
    * reads the lists of the reader's sessions through the index of a list's place ([[Database.placeIndex]],
    * migration 042), intersected with the word index, and picks the same pieces (owner decision Q93):
    *
    *  - Without a scope, for a text without a phrase: the first step comes first and is one read through both
    *    indexes: `below` is the matching rows at an ordinal below W of the corpus' sessions. Then a gate (owner
    *    decision Q103): the text is ''dense'' when those rows number more than `ranking.dense` times the corpus'
    *    sessions ([[SearchPolicy.rankedDensity]]). A corpus whose sessions times W are no more than `rankedPieces`
    *    makes not even the first step and is not dense: under a filter that leaves few sessions the two steps
    *    seldom find more pieces than are ranked whole, and the statement then paid both steps and the read of
    *    every matching row as well (1.19 to 1.44 times the request of before, measured on a copy of production's
    *    size, 2026-12-06). A rule of speed as the gate is: no answer depends on it.
    *    Dense: `win` is the pieces of `below`; `head` and `unfinished` are as above; `beyond` is the matching rows
    *    from W on of the unfinished sessions, a second read through both indexes, and `rest` the pieces among them.
    *    `win` and `rest` are pieces of the reader, so more of them than `rankedPieces` (`bounded`) means that the
    *    reader has more, and no other row is read. Else `matched`, `whole` and the count over them run as above,
    *    under a filter evaluated once, and decide exactly; whenever the answer is "more", `picked` is each
    *    session's first K of `head` and `rest`; else `whole`. So a dense text that the two steps do not decide pays
    *    them before the statement above: a phrase would always (its lists must be read to compare places, by the
    *    steps and then again by `matched`), which is why a text with a phrase is not sent here.
    *    Not dense: the second step is not made (for such a text it asked the index for most of the reader's lists
    *    to find a few rows). `matched` is read, once, and the answer is formed from it by the relations of the
    *    statement above, the same text under the names `read_win`, `read_head`, `read_unfinished` and `read_rest`.
    *    Such a text pays the first step before the statement above. No answer depends on the gate.
    *  - Under a scope, for every text with an indexable part: `matched` is the matching rows of the scope's sessions
    *    at every ordinal, read through both indexes; the rest is the statement above.
    *
    * What the form keeps from the planner there, beside what is said above: the sessions reach the index as an
    * array that a subquery makes (a length the planner does not know; with a bound array of a known length it left
    * the intersection for a text of two words), and the words as a query that a subquery gives (it cannot see how
    * many words; with the query visible it left the intersection for three). The index's expression has no
    * statistics, as `words` has none, so both estimates are fixed shares of the table and grow with it alike. The
    * rows are joined with the corpus by a full join, which is never a loop ([[Ranked.Placed]]'s relations say why).
    * Nothing of this is forced: that each step is one intersection, and not the index of the place alone with the
    * words tested on every list of the reader's sessions, is the planner's choice among those estimates, held by
    * SearchManyMatchesTest on an archive it builds and measured on a copy of production's size. */
  private[chronicle] def statement(reader: String,q: SearchQuery,vector: Option[List[Double]],stored: Option[StoredVector],pass: LegPass,scope: Option[String]): SearchStatement = statement(reader,q,vector,stored,pass,scope,Ranked.Every)
  /** `many`: [[Ranked.Many]], else [[Ranked.Every]]. */
  private[chronicle] def statement(reader: String,q: SearchQuery,vector: Option[List[Double]],stored: Option[StoredVector],pass: LegPass,scope: Option[String],many: Boolean): SearchStatement = statement(reader,q,vector,stored,pass,scope,if(many) Ranked.Many else Ranked.Every)
  private[chronicle] def statement(reader: String,q: SearchQuery,vector: Option[List[Double]],stored: Option[StoredVector],pass: LegPass,scope: Option[String],ranked: Ranked): SearchStatement = {
    val many=ranked!=Ranked.Every
    val (fs,fp)=filter(q.filter,None,false); val (in,ids)=within("ch.session_id",scope)
    // Where the text selects the list rows the scope is asked of a hashed set (`among`).
    val (listedIn,listedIds)=among("ch.session_id",scope)
    // OFFSET 0 keeps the live authorization check inside the ordered index scan, before its limit: the row is a piece of
    // the published generation, whose revision's metadata the filters read.
    val authorized=s"(SELECT true FROM ch_sources s CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r WHERE s.id=ch.session_id AND ${archive.indexVisible}$fs OFFSET 0)"
    val acl: List[Sql.Param]=List(reader,reader,reader)++fp
    // Every typed text but the empty one is bound rewritten.
    val text=WordRule.websearch(q.query)
    val listed="ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal"
    val sessions=s"scored AS(SELECT *,lex AS score FROM candidates),sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,${SearchPolicy.tieBreakSql("")})"
    // The pieces the statement for many matches ranks, as the relation `picked` after `corpus`.
    def picked: SearchStatement = {
      val readable=corpus(reader,q.filter,scope)
      val row=PostgresSearch.listRow
      def of(alias: String): String = PostgresSearch.listed(alias)
      // Whether the row `m` of `matched` is a piece: its published generation's own, or a row of another generation
      // that a segment of its session's lineage holds (GenerationRows.piece of a row without a generation of its own).
      val piece=s"(m.own OR ${GenerationRows.piece("NULL::uuid","m.lineage","m.lineage_version","m")})"
      def gate(condition: String): String = s"(SELECT $condition FROM many)"
      // Whether the first step found a dense text (LexicalRanking.dense), in the statement that has the relation.
      val dense="(SELECT dense FROM density)"
      def numbered(relation: String): String = s"(SELECT r.*,row_number() OVER(PARTITION BY r.session_id ORDER BY ${SearchPolicy.tieBreakSql("r.")}) AS place FROM $relation r) x"
      val (window,sessionPieces,rankedPieces)=(ranking.window,ranking.sessionPieces,ranking.rankedPieces)
      /** The two steps over the rows of `matched` (and over `whole` where the count made it): the relations `win`,
        * `head`, `unfinished` and `rest` of the statement that reads every matching row, each under the name
        * `named` gives it, their branches gated by `gated` of a condition on `many`'s `above` and `tested`.
        * Arguments: the pieces a session, twice. */
      def stepped(named: String => String,gated: String => String): String = {
        /** Whether the session of the row `of` is unfinished: asked of the hashed ids, inside a CASE alone. */
        def unfinished(of: String): String = s"$of.session_id IN (SELECT u.id FROM ${named("unfinished")} u)"
        s"${named("win")} AS(SELECT ${of("m")} FROM matched m WHERE ${gated("above AND NOT tested")} AND CASE WHEN m.ordinal<$window THEN $piece END UNION ALL SELECT ${of("w")} FROM whole w WHERE ${gated("above AND tested")} AND w.ordinal<$window),"+
        s"${named("head")} AS MATERIALIZED(SELECT ${of("x")} FROM ${numbered(named("win"))} WHERE x.place<=?),"+
        s"${named("unfinished")} AS MATERIALIZED(SELECT t.id FROM (SELECT c.id,0 AS n FROM corpus c UNION ALL SELECT h.session_id,1 FROM ${named("head")} h) t WHERE ${gated("above")} GROUP BY t.id HAVING sum(t.n)<?),"+
        s"${named("rest")} AS(SELECT ${of("m")} FROM matched m WHERE ${gated("above AND NOT tested")} AND CASE WHEN m.ordinal>=$window AND ${unfinished("m")} THEN $piece END UNION ALL SELECT ${of("w")} FROM whole w WHERE ${gated("above AND tested")} AND CASE WHEN w.ordinal>=$window THEN ${unfinished("w")} END),"
      }
      val kept=PostgresSearch.kept
      // The relations after `matched` of the statement that reads every matching row, and their arguments.
      val counted=s"whole AS MATERIALIZED(SELECT ${of("m")} FROM matched m WHERE $piece),"+
        s"many AS MATERIALIZED(SELECT n.own<=? AS tested,CASE WHEN n.own>? THEN true WHEN n.every<=? THEN false ELSE (SELECT count(*) FROM whole)>? END AS above FROM (SELECT count(*) FILTER(WHERE own) AS own,count(*) AS every FROM matched) n),"+
        stepped(identity,gate)+
        s"picked AS MATERIALIZED(SELECT ${of("x")} FROM ${numbered(s"(SELECT $row FROM head UNION ALL SELECT $row FROM rest)")} WHERE x.place<=? UNION ALL SELECT $row FROM whole WHERE ${gate("NOT above")})"
      val countedArgs=List[Sql.Param](rankedPieces,rankedPieces,rankedPieces,rankedPieces,sessionPieces,sessionPieces,sessionPieces)
      // The text's query, computed once and where the planner cannot see it: `query`, what the text asks; `together`,
      // what the index is asked; `plain`, whether the two are one. For a text without a phrase the index is asked
      // the query itself and answers it exactly, negated words included, without reading a list. For a text with a
      // phrase it is asked for the words of the query's tree together (PostgresSearch.together: the query of the
      // count), which every list the text matches holds, and the lists it returns are tested against the query.
      // A text without an indexable part is not sent here; the index would be asked its own query.
      val asked=s"asked AS MATERIALIZED(SELECT t.query,t.together,t.query::text=t.together::text AS plain FROM (SELECT w.query,CASE WHEN ${PostgresSearch.phrased("w.query")} AND querytree(w.query)<>'${PostgresSearch.unindexable}' THEN ${PostgresSearch.together("querytree(w.query)")} ELSE w.query END AS together FROM (SELECT websearch_to_tsquery('english',?) AS query) w) t)"
      def reached(name: String,sessions: String,ordinals: String): String = PostgresSearch.reached(name,sessions,ordinals,"","corpus")
      ranked match {
        case Ranked.Placed if scope.isEmpty =>
          // The first step through the index, then the gate, then the second step and the count, or one read of
          // every matching row.
          // `below` is the matching rows below the window of every session of the corpus. `density` says whether
          // the text is dense: more such rows than `ranking.dense` times the corpus' sessions (compared as numeric:
          // no value of either overflows). It asks that only of a corpus whose sessions times the window number
          // more than `rankedPieces`. A smaller corpus is not dense whatever its rows, and `below`, which is read
          // for the gate and by `win` alone, is then never executed: the index is not asked at all, and the
          // statement is the read of every matching row with the count of the corpus before it.
          // Dense: `win` is the pieces of `below`, `head` and `unfinished` are as in the other statement, `beyond`
          // is the matching rows from the window on of the unfinished sessions, read through the index, and `rest`
          // the pieces among them. Together the pieces of the two steps are pieces of the reader: more of them than
          // `rankedPieces` (`bounded`) and the reader has more, with no other row read. Else `matched`, `whole` and
          // the count over them decide as in the other statement, under a filter that is evaluated once, and
          // whenever the answer is "more" the two steps' rows are the picked ones; else every piece.
          // Not dense: `win` and `rest` are gated and empty, so that nothing of `below` is tested and `beyond`, which
          // `rest` alone reads, is never executed: the index is asked no second time. The two steps then decide
          // nothing, `matched` is read, once, and the answer is formed from it as the other statement forms it:
          // `many` has that statement's `tested` and, the steps having decided nothing, its `above`; `read_win`,
          // `read_head`, `read_unfinished` and `read_rest` are that statement's two steps over `matched` and
          // `whole`, the same text under other names, gated to a text that is not dense; no row is tested twice
          // and nothing joins after the read.
          // `picked` numbers the steps' rows of whichever kind ran, and is `whole` where the pieces are not more.
          def read(name: String): String = s"read_$name"
          SearchStatement(s"${readable.sql},$asked,"+
            s"${reached("below","corpus",s" AND ch.ordinal<$window")},"+
            s"density AS MATERIALIZED(SELECT CASE WHEN (SELECT count(*) FROM corpus)::numeric*$window>? THEN (SELECT count(*) FROM below)>?::numeric*(SELECT count(*) FROM corpus) ELSE false END AS dense),"+
            s"win AS MATERIALIZED(SELECT ${of("m")} FROM below m WHERE $dense AND $piece),"+
            s"head AS MATERIALIZED(SELECT ${of("x")} FROM ${numbered("win")} WHERE x.place<=?),"+
            s"unfinished AS MATERIALIZED(SELECT t.id FROM (SELECT c.id,0 AS n FROM corpus c UNION ALL SELECT h.session_id,1 FROM head h) t GROUP BY t.id HAVING sum(t.n)<?),"+
            s"${reached("beyond","unfinished",s" AND ch.ordinal>=$window")},"+
            s"rest AS MATERIALIZED(SELECT ${of("m")} FROM beyond m WHERE $dense AND $piece),"+
            s"bounded AS MATERIALIZED(SELECT (SELECT count(*) FROM win)+(SELECT count(*) FROM rest)>? AS decided),"+
            s"matched AS MATERIALIZED(SELECT ${of("ch")},$kept FROM ch_search_words ch JOIN corpus c ON c.id=ch.session_id WHERE (SELECT NOT decided FROM bounded) AND ch.words @@ websearch_to_tsquery('english',?)),"+
            s"whole AS MATERIALIZED(SELECT ${of("m")} FROM matched m WHERE $piece),"+
            s"many AS MATERIALIZED(SELECT $dense AS dense,n.own<=? AS tested,CASE WHEN (SELECT decided FROM bounded) THEN true WHEN n.own>? THEN true WHEN n.every<=? THEN false ELSE (SELECT count(*) FROM whole)>? END AS above FROM (SELECT count(*) FILTER(WHERE own) AS own,count(*) AS every FROM matched) n),"+
            stepped(read,condition => gate(s"NOT dense AND $condition"))+
            s"picked AS MATERIALIZED(SELECT ${of("x")} FROM ${numbered(s"(SELECT $row FROM head WHERE ${gate("dense AND above")} UNION ALL SELECT $row FROM rest WHERE ${gate("dense AND above")} UNION ALL SELECT $row FROM ${read("head")} UNION ALL SELECT $row FROM ${read("rest")})")} WHERE x.place<=? UNION ALL SELECT $row FROM whole WHERE ${gate("NOT above")})",
            readable.args++List[Sql.Param](text,rankedPieces,ranking.dense,sessionPieces,sessionPieces,rankedPieces,text,rankedPieces,rankedPieces,rankedPieces,rankedPieces,sessionPieces,sessionPieces,sessionPieces))
        case Ranked.Placed =>
          // Under a scope the corpus is the scope's sessions: `matched` is their matching rows at every ordinal,
          // read through the index, and from there the statement is the other one.
          SearchStatement(s"${readable.sql},$asked,${reached("matched","corpus","")},$counted",readable.args++List[Sql.Param](text)++countedArgs)
        case _ =>
          SearchStatement(s"${readable.sql},"+
            s"matched AS MATERIALIZED(SELECT ${of("ch")},$kept FROM ch_search_words ch JOIN corpus c ON c.id=ch.session_id WHERE ch.words @@ websearch_to_tsquery('english',?)),"+
            counted,readable.args++List[Sql.Param](text)++countedArgs)
      }
    }
    if(q.mode==SearchMode.Lexical && q.query.isEmpty) {
      SearchStatement(s"WITH candidates AS(SELECT $listed,ch.embedding,0::real AS lex FROM ch_search_chunks ch WHERE $authorized$in),$sessions",acl++ids)
    } else if(q.mode==SearchMode.Lexical && many) {
      val chosen=picked
      SearchStatement(s"WITH ${chosen.sql},candidates AS(SELECT p.id,p.generation,p.session_id,p.revision,p.ordinal,ts_rank_cd(list.words,websearch_to_tsquery('english',?)) AS lex FROM picked p JOIN ch_search_words list ON list.id=p.id),$sessions",chosen.args++List[Sql.Param](text))
    } else if(q.mode==SearchMode.Lexical) {
      SearchStatement(s"WITH candidates AS(SELECT $listed,ts_rank_cd(ch.words,websearch_to_tsquery('english',?)) AS lex FROM ch_search_words ch WHERE ch.words @@ websearch_to_tsquery('english',?) AND $authorized$listedIn),$sessions",List[Sql.Param](text,text)++acl++listedIds)
    } else {
      // A mode that ranks by meaning: the relations of the retrieval of pieces, in the way the pass and the scope name.
      val way=(pass,scope) match {
        case (LegPass.Index,_) => VectorWay.Index
        case (LegPass.Exact,None) => VectorWay.Sessions
        case (LegPass.Exact,Some(_)) => VectorWay.Scope
      }
      retrieval.candidates(admitted(reader,q.filter,scope),pieceText(q,vector),PostgresSearch.compared(stored),way)
    }
  }
  /** The one count that chooses the statement of a lexical search with a text ([[LexicalRanking]]): the word lists that hold
    * the text's words together ([[PostgresSearch.together]]), counted to one past `manyAbove` and no further; NULL,
    * and nothing counted, for a text without an indexable part, which may match any list. The count applies no
    * authorization, no filter and no scope (when it was made a scope had no index on the lists, and its predicate
    * would have made the count visit every list of a frequent word; since the index of a list's place it still
    * applies none): it decides which statement runs and never what a search returns. Every
    * matching piece of every reader is among the lists counted, so a count of at most `manyAbove` means that the
    * other statement ranks no more pieces than that. The index answers it without reading a list. Its second column
    * says whether the text has a phrase ([[PostgresSearch.phrased]]), computed from the bound text alone. */
  private[chronicle] def bound(q: SearchQuery): SearchStatement =
    SearchStatement(s"SELECT CASE WHEN bound.tree<>'${PostgresSearch.unindexable}' THEN (SELECT count(*) FROM (SELECT 1 FROM ch_search_words ch WHERE ch.words @@ ${PostgresSearch.together("bound.tree")} LIMIT ?) m) END,bound.phrase FROM (SELECT querytree(websearch_to_tsquery('english',?)) AS tree,${PostgresSearch.phrased("websearch_to_tsquery('english',?)")} AS phrase) bound",
      List(ranking.manyAbove+1L,WordRule.websearch(q.query),WordRule.websearch(q.query)))
  /** The statement a lexical search with a text takes ([[Ranked]]). The statement for many matches: more lists than
    * `manyAbove` hold its words together, or the text has no indexable part. Of its two forms, the one through the
    * index of a list's place where the text has an indexable part and either no phrase or a scope, unless the forms
    * are withheld ([[PlaceForms]]); whether the text has a phrase is the count's second column, PostgreSQL's reading
    * of the bound text, learned with the count. The count is asked in the read's transaction and state and is not
    * charged (a number and a flag that never leave the read). A search has the lists' working memory by then
    * ([[SearchPolicy.configureLists]]). */
  private def taken(c: Connection,q: SearchQuery,scoped: Boolean): Ranked = {
    val count=bound(q)
    val (lists,phrase)=Sql.one(c,count.sql,count.args*)(r => (Option(r.getObject(1)).map(_ => r.getLong(1)),r.getBoolean(2))).get
    lists match {
      case Some(held) if held<=ranking.manyAbove => Ranked.Every
      case Some(_) if ranking.place==PlaceForms.Sent && (scoped || !phrase) => Ranked.Placed
      case _ => Ranked.Many
    }
  }
  /** `stored`: as [[statement]]'s. Of the form `text` and in a mode that ranks by meaning, the corpus has each
    * piece's stored vector through its reference, and the distance is the space's. */
  private[chronicle] def legacyStatement(reader: String,q: SearchQuery,vector: Option[List[Double]],stored: Option[StoredVector]): SearchStatement = {
    val (fs,fp)=filter(q.filter,Some("g"),false)
    val semantic=q.mode!=SearchMode.Lexical
    // What the corpus reads as a piece's vector, the joins that reach it, the distance to the query's vector, and
    // that vector as the statement's parameter.
    val (embedding,vectors,distance,queryVector)=if(!semantic) ("ch.embedding","","0.0",Nil) else {
      val asked=vector.getOrElse(throw DomainError("unavailable","query embedding unavailable"))
      PostgresSearch.compared(stored) match {
        case StoredVector.Piece => ("ch.embedding","","embedding <=> ?::vector",List[Sql.Param](SearchPolicy.vector(asked,config)))
        case text: StoredVector.Text => ("v.embedding",text.referred("ch.id"),text.distance("embedding"),List[Sql.Param](PostgresSearch.queryVector(text,asked,config)))
      }
    }
    val score=q.mode match {
      case SearchMode.Lexical => "lex"
      case SearchMode.Semantic => "1.0-distance"
      case SearchMode.Hybrid => s"(CASE WHEN lex>0 THEN 1.0/(${SearchPolicy.reciprocalRankConstant}+lr) ELSE 0 END)+1.0/(${SearchPolicy.reciprocalRankConstant}+vr)"
    }
    val matches=if(q.mode==SearchMode.Lexical && q.query.nonEmpty) "WHERE lex>0" else ""
    val compatibility=if(semantic) " AND "+IndexProfiles.compatibleSql("g.profile") else ""
    val ties=SearchPolicy.tieBreakSql("")
    SearchStatement(s"WITH corpus AS MATERIALIZED(SELECT ch.id,ch.ordinal,ch_passage_words(ch.value) AS document,$embedding,s.id AS session_id,g.id AS generation,g.revision FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision CROSS JOIN LATERAL(${GenerationRows.members(GenerationRows.Kind.Piece,"g.id")}) m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi$vectors WHERE ${archive.indexVisible}$fs$compatibility),ranked AS(SELECT *,ts_rank_cd(document,websearch_to_tsquery('english',?)) AS lex,$distance AS distance FROM corpus),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,$ties) AS lr,row_number() OVER(ORDER BY distance,$ties) AS vr FROM ranked),scored AS(SELECT *,$score AS score FROM ranked2 $matches),sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,$ties)",List(reader,reader,reader)++fp++(if(semantic) List(EmbeddingSpaceDescriptor.from(config.embedding).id) else Nil)++List(WordRule.websearch(q.query))++queryVector)
  }
  private[chronicle] def pageStatement(plan: SearchStatement,q: SearchQuery): SearchStatement = {
    val annRows=if(plan.ann) "(SELECT count(*) FROM ann) AS ann_rows," else ""
    // A hit's view is its session's published generation and revision (the chunk's row may be an earlier origin's); only the
    // page's hits read it, not every ranked session.
    SearchStatement(plan.sql+s",result_sessions AS MATERIALIZED(SELECT id,session_id,score FROM sessions) SELECT counted.total,${annRows}page.id,page.generation,page.session_id,page.revision,page.score FROM (SELECT count(*) AS total FROM result_sessions) counted LEFT JOIN LATERAL(SELECT hit.id,hs.published AS generation,hit.session_id,hp.revision,hit.score FROM (SELECT * FROM result_sessions ORDER BY score DESC,session_id LIMIT ? OFFSET ?) hit JOIN ch_sources hs ON hs.id=hit.session_id JOIN ch_generations hp ON hp.id=hs.published) page ON true ORDER BY page.score DESC,page.session_id",plan.args++List(q.limit,q.offset),plan.ann)
  }
  def search(reader: String,q: SearchQuery,scope: SessionScope,vector: Option[List[Double]],readBudget: ReadBudget): SearchResult = run(reader,q,scope,vector,false,ReadMaterialization(readBudget))
  /** The exact search of this adapter, kept for its own suites as the oracle of the candidate window: every piece of the
    * corpus ranked, no window. No port and no caller in the server has it. */
  def searchLegacy(reader: String,q: SearchQuery,vector: Option[List[Double]]): SearchResult = searchLegacy(reader,q,vector,ReadBudget.unrestricted)
  def searchLegacy(reader: String,q: SearchQuery,vector: Option[List[Double]],readBudget: ReadBudget): SearchResult = run(reader,q,SessionScope.none,vector,true,ReadMaterialization(readBudget))
  private final case class Reference(id: UUID,sessionId: UUID,view: ContentView,score: Double)
  /** The typed text of `q` as the one text of the retrieval of pieces: its vector, and in hybrid mode, for a text
    * that is not empty, its word query, the typed text rewritten term by term as the lists are cut
    * ([[WordRule.websearch]]). A negated term is part of that query: it decides the word leg's candidates and the
    * lexical credit and removes no candidate of the vector leg. No exclusion is passed. */
  private def pieceText(q: SearchQuery,vector: Option[List[Double]]): PieceText = {
    val asked=vector.getOrElse(throw DomainError("unavailable","query embedding unavailable"))
    val words=Option.when(q.mode==SearchMode.Hybrid && q.query.nonEmpty)(WordQuery("websearch_to_tsquery('english',?)",List(WordRule.websearch(q.query))))
    PieceText(q.mode,asked,words,WordReach.Embedded,Nil)
  }
  private def referenceBytes(total: Int,reference: Option[Reference]): Long = JsonUtf8Size(io.circe.Json.obj(
    "total"->io.circe.Json.fromInt(total),"id"->reference.map(r => io.circe.Json.fromString(r.id.toString)).getOrElse(io.circe.Json.Null),
    "generation"->reference.flatMap(_.view.generationId).map(id => io.circe.Json.fromString(id.toString)).getOrElse(io.circe.Json.Null),
    "session_id"->reference.map(r => io.circe.Json.fromString(r.sessionId.toString)).getOrElse(io.circe.Json.Null),
    "revision"->reference.map(r => io.circe.Json.fromInt(r.view.revision)).getOrElse(io.circe.Json.Null),
    "score"->reference.map(r => io.circe.Json.fromDoubleOrNull(r.score)).getOrElse(io.circe.Json.Null)))
  private def run(reader: String,q: SearchQuery,scope: SessionScope,vector: Option[List[Double]],legacy: Boolean,materialization: ReadMaterialization): SearchResult = IndexedRead.transaction(db) { c =>
    materialization.begin(c)
    SearchPolicy.validateQuery(q,legacy)
    // The stored form of the configured space's vectors comes with the check of the space's descriptor: a mode
    // that ranks by meaning builds its statements by it, and the lexical mode reads no form.
    val stored=Option.when(q.mode!=SearchMode.Lexical) {
      val form=IndexProfiles.semantic(c,reader,archive,IndexProfileCatalog.current(config).preferred,materialization)
      SemanticLeg.configure(c,budget)
      form
    }
    // A malformed scope or filter is refused before the store is asked for the scope's sessions.
    if(!scope.isEmpty) { SessionScopePolicy.validate(scope); SearchPolicy.validate(q.filter) }
    val within=scoped(c,reader,scope)
    val semanticLeg= !legacy && q.mode!=SearchMode.Lexical
    // A text in lexical mode: one count, once a search, chooses the statement. It is taken when the statement that
    // ranks every piece is built: building it refuses what a search refuses before it reads (a malformed filter).
    // The count is the read's first statement that reads the lists: the transaction gets the lists' working memory
    // before it.
    lazy val ranked=if(!legacy && q.query.nonEmpty && q.mode==SearchMode.Lexical) {
      SearchPolicy.configureLists(c)
      taken(c,q,within.isDefined)
    } else Ranked.Every
    def read(r: ResultSet): (Int,Option[Reference],Long) = {
      // A null session ID is the LEFT JOIN padding row for an empty page, not a nullable hit.
      val reference=Option(r.getObject("session_id",classOf[UUID])).map { id =>
        Reference(r.getObject("id",classOf[UUID]),id,ContentView(r.getInt("revision"),Some(r.getObject("generation",classOf[UUID]))),r.getDouble("score"))
      }
      (r.getInt("total"),reference,if(semanticLeg) r.getLong("ann_rows") else 0L)
    }
    def execute: List[(Int,Option[Reference],Long)] = {
      val page=pageStatement(if(legacy) legacyStatement(reader,q,vector,stored) else { val every=statement(reader,q,vector,stored,LegPass.Index,within); if(ranked==Ranked.Every) every else statement(reader,q,vector,stored,LegPass.Index,within,ranked) },q)
      Sql.rows(c,page.sql,page.args*)(read)
    }
    // A mode that ranks by meaning: the retrieval of the pieces of the typed text, over the reader's admitted
    // sessions. What a search refuses before it reads a piece is refused before its lock statement: a malformed
    // filter, a missing vector, a malformed one.
    val rows=(if(!semanticLeg) execute else {
      val form=PostgresSearch.compared(stored)
      val admission=admitted(reader,q.filter,within)
      val text=pieceText(q,vector)
      PostgresSearch.queryVector(form,text.vector,config)
      Sql.exec(c,PostgresSearch.pieceLocks)
      retrieval.run(c,admission,text,form)(pageStatement(_,q))(read)(_.head._3)
    }).map((total,reference,_) => (total,reference))
    materialization.admit(ReadSources.sum(rows.map((total,reference) => referenceBytes(total,reference))))
    val references=rows.flatMap(_._2)
    val checked=references.map(reference => reference.copy(view=archive.selectView(c,reader,reference.sessionId,Some(reference.view),materialization)))
    val chunksQuery=ReadSources.Query("SELECT id,value FROM ch_chunks WHERE id IN ("+checked.map(_ => "?").mkString(",")+")",checked.map(_.id))
    materialization.admit(ReadSources.sum(checked.map(reference => ReadSources.bytes(c,archive.infoQuery(reference.sessionId,reference.view)))++
      (if(checked.isEmpty) Nil else List(ReadSources.bytes(c,chunksQuery)))))
    val chunks=if(checked.isEmpty) Map.empty[UUID,Chunk] else Sql.rows(c,chunksQuery.sql,chunksQuery.args*)(r => r.getObject("id",classOf[UUID])->Wire.decode(Chunk.codecJson,Sql.json(r,"value"))).toMap
    val hits=checked.map { reference =>
      val chunk=chunks.getOrElse(reference.id,throw DomainError("projection","search chunk projection missing")).copy(score=reference.score)
      SearchHit(archive.infoForView(c,reference.sessionId,reference.view),List(chunk),reference.score)
    }
    val exact=legacy || q.mode==SearchMode.Lexical
    SearchResult(hits,rows.head._1,if(exact) SearchCountScope.ExactMatches else SearchCountScope.CandidateWindow,if(exact) None else Some(SearchPolicy.rankingLimit(q.mode)))
  }
  def embeddingProgress(reader: String): EmbeddingProgress = IndexedRead.transaction(db) { c =>
    OwnerTargets.enabled(c,reader,false)
    IndexProfiles.visible(c,reader,archive,IndexProfileCatalog.current(config).preferred).progress
  }
  def facets(reader: String,f: SearchFilter,scope: SessionScope,readBudget: ReadBudget): FacetsResult = IndexedRead.transaction(db) { c =>
    val materialization=ReadMaterialization(readBudget)
    materialization.begin(c)
    PassageStorage.requireCurrentPublications(c,archive.indexVisible,reader)
    if(!scope.isEmpty) { SessionScopePolicy.validate(scope); SearchPolicy.validate(f) }
    val source=facetCorpus(reader,f,scoped(c,reader,scope))
    val corpus=source.sql
    val args=source.args
    def field(key: String): String = s"SELECT metadata->>'$key' AS value,count(DISTINCT id) AS n FROM corpus WHERE metadata->>'$key' IS NOT NULL GROUP BY value ORDER BY n DESC,value LIMIT ${SearchPolicy.facetValuesPerField}"
    val tags=s"SELECT tag AS value,count(DISTINCT id) AS n FROM (SELECT id,jsonb_array_elements_text(metadata->'tags') COLLATE \"default\" AS tag FROM corpus UNION SELECT corpus.id,ch.tag COLLATE \"default\" FROM corpus CROSS JOIN LATERAL ${GenerationRows.tags("corpus.published","corpus.lineage","corpus.lineage_version")} ch) t GROUP BY tag ORDER BY n DESC,value LIMIT ${SearchPolicy.facetValuesPerField}"
    val selection=corpus+s",projects AS(${field("project")}),branches AS(${field("gitBranch")}),tags AS($tags),selected AS("+
      "SELECT 0 AS kind,row_number() OVER(ORDER BY n DESC,value) AS ordinal,value,n FROM projects UNION ALL "+
      "SELECT 1 AS kind,row_number() OVER(ORDER BY n DESC,value) AS ordinal,value,n FROM branches UNION ALL "+
      "SELECT 2 AS kind,row_number() OVER(ORDER BY n DESC,value) AS ordinal,value,n FROM tags) SELECT kind,ordinal,value,n FROM selected ORDER BY kind,ordinal"
    val rows=materialization.selected(c,ReadSources.Selection(ReadSources.Query(selection,args),"kind,ordinal",SearchPolicy.facetFields*SearchPolicy.facetValuesPerField)) { value =>
      val cursor=value.hcursor
      val kind=cursor.get[Int]("kind").fold(_ => throw DomainError("projection","invalid facet field"),identity)
      val text=cursor.get[String]("value").fold(_ => throw DomainError("projection","invalid facet value"),identity)
      val count=cursor.get[Int]("n").fold(_ => throw DomainError("projection","invalid facet count"),identity)
      (kind,Facet(text,count))
    }
    def values(kind: Int): List[Facet] = rows.collect { case (`kind`,facet) => facet }
    FacetsResult(values(0),values(1),values(2))
  }
  def tags(reader: String,q: TagSearchQuery,readBudget: ReadBudget): List[Facet] = {
    TagSearchPolicy.validate(q); SearchPolicy.validate(q.filter); SessionScopePolicy.validate(q.scope)
    val position=if(q.afterTag.nonEmpty) " AND tag COLLATE \"C\">? COLLATE \"C\"" else ""
    IndexedRead.transaction(db) { c =>
      val materialization=ReadMaterialization(readBudget)
      materialization.begin(c)
      PassageStorage.requireCurrentPublications(c,archive.indexVisible,reader)
      val corpus=facetCorpus(reader,q.filter,scoped(c,reader,q.scope))
      val selection=corpus.sql+",tag_sessions AS (SELECT id,jsonb_array_elements_text(metadata->'tags') COLLATE \"C\" AS tag FROM corpus UNION "+
        s"SELECT corpus.id,ch.tag COLLATE \"C\" FROM corpus CROSS JOIN LATERAL ${GenerationRows.tags("corpus.published","corpus.lineage","corpus.lineage_version")} ch) "+
        "SELECT tag AS value,count(DISTINCT id) AS n FROM tag_sessions WHERE strpos(lower(tag COLLATE pg_unicode_fast),lower(? COLLATE pg_unicode_fast))>0"+position+
        " GROUP BY tag ORDER BY tag COLLATE \"C\" LIMIT ?"
      val args=corpus.args++List[Sql.Param](q.query)++q.afterTag.toList++List(q.limit)
      materialization.selected(c,ReadSources.Selection(ReadSources.Query(selection,args),"value COLLATE \"C\"",q.limit)) { value =>
        val cursor=value.hcursor
        val text=cursor.get[String]("value").fold(_ => throw DomainError("projection","invalid tag value"),identity)
        val count=cursor.get[Long]("n").fold(_ => throw DomainError("projection","invalid tag count"),TagSearchPolicy.count)
        Facet(text,count)
      }
    }
  }
}
