package chronicle
import chronicle.api.*
import java.util.UUID
import java.sql.Connection
import ponygirls.retrieval.{CandidatePolicy,CandidateSql,RetrievalMode,Vectors}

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
  *    was replaced or is still staged. The corpus of a reader that is not an enabled user is empty.
  *  - '''Filters.''' A [[chronicle.api.SearchFilter]] narrows the corpus before ranking, counting and limits, as
  *    authorization does: `project` and `gitBranch` are the metadata's values, exactly; `after` and `before` bound its
  *    `startedAt`, both inclusively, and a session without one passes neither; each of `tags` is one of the session's
  *    tags, exactly, and all of them must be. [[SearchPolicy.validate]] refuses a malformed filter as `invalid` before
  *    the store is asked.
  *  - '''Times.''' A start and a bound are compared as the microseconds [[SearchPolicy.microsecond]] gives each text:
  *    what PostgreSQL's `timestamptz` makes of it, which is the nearest microsecond except at half a microsecond, where
  *    it is not the decimal rounding. A bound that [[SearchPolicy.validate]] admits and that rule does not place (one
  *    outside its domain: a year other than `0001` to `9999`, an offset of 16 hours or more) cannot be compared: the
  *    read fails, whatever its corpus, with `invalid` from a backend that refuses the bound itself, or with a
  *    [[StorageFailure]] from one whose own statement fails on it. A ''stored'' start can be outside the domain as
  *    well (an ingest admits every instant), and what it may do to a read depends on whose it is:
  *     - ''The start a session of the reader's corpus is filtered by'' (its published revision's). A backend may
  *       refuse a time-filtered read that has to compare it, as the in-memory index does (`projection`), or fail
  *       it with a [[StorageFailure]] where its own statement fails on it. The port fixes no more of it.
  *     - ''Any other stored start'': of a session outside the reader's corpus (another owner's that the reader may
  *       not read, one with nothing published, one whose owner's indexing is off), or of a revision that is not the
  *       published one. It is nothing of the reader's corpus, so no read may fail for it; otherwise one owner's
  *       upload could take the time-filtered reads from every reader. PostgreSQL's `facets` and `tags` do fail for
  *       it: a known deviation of [[PostgresSearch]], stated there and recorded with owner decision Q282, which
  *       has it corrected in a slice of its own; it is not corrected yet. No other backend may share it. The
  *       in-memory index is held to both halves by MemorySearchRulesTest: "a stored start outside the domain of
  *       the port's time rule fails `projection` the time-filtered reads that compare it ..." (the reader's own
  *       published session fails her reads; another reader, who may not read it, is answered) and "a stored start
  *       outside the domain that is not of the reader's corpus fails no read ..." (the other kinds of the list
  *       above).
  *  - '''What a backend defines''' (owner decision Q254): which pieces a non-empty text matches (the lexical query
  *    language) and every score. So two backends may answer one text with different sessions in a different order.
  *    What follows holds for each of them.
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
    *    most as many pieces that match the text best. `total` is the count of distinct sessions in the window, not of
    *    the corpus (`CandidateWindow`, `rankingLimit` the window's bound in pieces, [[SearchPolicy.rankingLimit]]); an
    *    `offset` at or above that bound is `invalid`. A semantic leg is complete or the read fails: when the corpus
    *    holds no more pieces than the leg's bound, every one of them is in the window, so every session of the corpus
    *    with a piece in the configured space is found and counted; a backend that cannot give a leg its nearest pieces
    *    fails `unavailable` and returns no partial window. These modes also fail `unauthorized` for a reader that is not
    *    an enabled user and `unavailable` while a session of the corpus is published under, or its owner targets, a
    *    profile of another or an unknown embedding space.
    *  - '''A hit''' is the session as its published view shows it (`session.view` is that view: pass it to the session
    *    reads) with the one piece that represents it, the best scored of its pieces in the window, and that score.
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
  def search(reader: String,q: SearchQuery,vector: Option[List[Double]],readBudget: ReadBudget): SearchResult
  final def search(reader: String,q: SearchQuery,vector: Option[List[Double]]): SearchResult = search(reader,q,vector,ReadBudget.unrestricted)
  /** The values of the corpus `f` leaves, in three fields: the projects and the branches of the sessions' metadata (a
    * session without one counts nowhere) and the sessions' tags. A value's count is the number of distinct sessions
    * that have it, however many of a session's pieces carry a tag. Each field lists its [[SearchPolicy.facetValuesPerField]]
    * values of the highest counts, ordered by count descending and, of equal count, by value by code point
    * ([[SearchPolicy.facetOrder]]). Fails `unavailable` while a publication of the reader's corpus is not in the current
    * passage format. Charges, in one charge: the rows `{"kind","ordinal","value","n"}` of the values returned (`kind` 0
    * for a project, 1 for a branch, 2 for a tag; `ordinal` the value's place in its field from 1; `n` the count). */
  def facets(reader: String,f: SearchFilter,readBudget: ReadBudget): FacetsResult
  final def facets(reader: String,f: SearchFilter): FacetsResult = facets(reader,f,ReadBudget.unrestricted)
  /** A page of the tag catalog: the tags of the corpus `q.filter` leaves that match `q.query`
    * ([[TagSearchPolicy.matches]]: the fold of the query occurs in the fold of the tag; the empty query matches every
    * tag), each as it is stored (tags that differ only in case are two entries) with the count of distinct sessions
    * that have it. Tags are ordered by code point ([[TagSearchPolicy.order]]); the page is the first `q.limit` of them
    * after `q.afterTag`, exclusively (none: from the first). The cursor of a page is its last tag: it need not be a tag
    * of the corpus any more, and the empty tag is a position like any other. [[TagSearchPolicy.validate]] refuses a
    * malformed query as `invalid` before the store is asked. Fails `unavailable` as [[facets]] does. Charges, in one
    * charge: the rows `{"value","n"}` of the page. */
  def tags(reader: String,q: TagSearchQuery,readBudget: ReadBudget): List[Facet]
  final def tags(reader: String,q: TagSearchQuery): List[Facet] = tags(reader,q,ReadBudget.unrestricted)
}
object SearchPolicy {
  val maxDimensions = Vectors.maxDimensions
  val candidatesPerLeg = CandidatePolicy.candidatesPerLeg
  val efSearch = CandidatePolicy.efSearch
  val maxScanTuples = CandidatePolicy.maxScanTuples
  val scanMemoryMultiplier = CandidatePolicy.scanMemoryMultiplier
  val reciprocalRankConstant = CandidatePolicy.reciprocalRankConstant
  val facetValuesPerField = 100
  val facetFields = 3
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
  /** Where a time filter places `text`, a bound or a session's stored `startedAt`: its microseconds since
    * 1970-01-01T00:00:00Z. The definition is what PostgreSQL's cast of the text to `timestamptz` computes (the two
    * sides of the comparison in PostgresSearch.filter), stated here so that any backend can compute it. None for a
    * text outside the ''domain''.
    *
    *  - '''Domain.''' The texts `java.time.Instant.parse` accepts (what [[validate]] and an ingest admit: a date, `T`,
    *    a time with its seconds and at most nine digits of a fraction, then `Z` or an offset `+HH:MM` or `+HH:MM:SS`),
    *    less those the cast refuses: a year not written as the four digits `0001` to `9999` (the year `0000`, any year
    *    with a sign); an offset of 16 hours or more; the second `60` with a fraction that the rule below takes to one
    *    microsecond or more.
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
    * that is no ISO-8601 instant, more than 32 tags, a tag that is empty or longer than 128 characters. A time it
    * admits may still be one that a time filter cannot compare ([[microsecond]]: outside the domain). */
  def validate(f: SearchFilter): Unit = {
    List(f.project,f.gitBranch).foreach(_.foreach(Check.text(_,256)))
    List(f.after,f.before).foreach(_.foreach(s => Check(scala.util.Try(java.time.Instant.parse(s)).isSuccess,"invalid","invalid time filter")))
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
  def vector(values: List[Double],config: Config): String = {
    Check(values.size==dimensions(config) && values.forall(v => v.isFinite && v.toFloat.isFinite) && values.exists(_.toFloat!=0.0f),"invalid","invalid search vector dimension/value")
    values.mkString("[",",","]")
  }
  def configure(c: Connection): Unit = {
    CandidateSql.configureStatements.foreach(Sql.exec(c,_))
  }
}
/** `ann`: the statement holds a semantic leg (CTE `ann`) whose rows the page reports. */
private[chronicle] final case class SearchStatement(sql: String,args: List[Sql.Param],ann: Boolean=false)
/** [[SearchIndex]] on PostgreSQL.
  *
  * '''Time filters.''' Both sides of `after` and `before` are casts of a text to `timestamptz` (`filter`): the cast is
  * the definition of [[SearchPolicy.microsecond]]. What a text outside that rule's domain does, as measured on
  * PostgreSQL 18.7 through this adapter:
  *
  *  - A bound the cast refuses fails every read that carries it, in an empty database too, with a [[StorageFailure]]
  *    of class `Fault` whose state is the cast's SQLSTATE: 22008 for the year `0000` and for a second 60 with a
  *    fraction, 22009 for an offset of 16 hours or more, 22009 or 22007 for a year with a sign.
  *  - A ''stored'' start the cast refuses fails, the same way, the statement that casts it, and only a statement
  *    with a time bound casts one. Which rows a statement casts is the planner's choice. Measured on small tables:
  *    `search` failed for a session of the reader's corpus that the filter's project did not exclude, in every mode;
  *    `facets` and `tags` failed for a stored revision of ''any'' session that the filter's project did not exclude:
  *    another owner's that the reader may not read, an unpublished head, a revision before or after the published one,
  *    a session whose owner's indexing is off (not a purged one, whose revisions are gone).
  *
  * '''A known deviation from the port''' (owner decision Q282: to be corrected by a slice of its own; not corrected
  * yet, and no statement changed for it). The port lets a time-filtered read fail for the start that a session of
  * the reader's corpus is filtered by, and for no other stored start ([[SearchIndex]], ''Times''). `search` kept to
  * that in every measurement.
  * `facets` and `tags` do not: wherever their corpus relation (`facetCorpus`) is planned with the cast as a filter
  * of a scan of `ch_revision_info`, every stored revision's start is cast, whoever owns it and whether or not it is
  * published. An ingest admits such a start (UploadValidation.metadata admits what `java.time.Instant.parse`
  * accepts), so while one such revision is stored, one owner's upload takes the time-filtered facets and tag catalog
  * from every reader, those who may not read that session included. Reproduced for the year `0000`, a year with a
  * sign, an offset of 17 hours and a second 60 with a fraction: through this adapter with tables of four sessions and
  * of several hundred with statistics, and through the HTTP layer with four. The other owner's `facets` and `tags`
  * under a time bound failed with a [[StorageFailure]] of class `Fault` (state 22008, 22009 or 22007), which her
  * WebSocket and her MCP tool call answer as `unavailable`, "operation failed". Her reads without a time bound, her
  * `facets` and `tags` under a project filter that the stored revision does not pass, and her `search` under a time
  * bound answered. Which reads fail remains the planner's choice: on the larger tables a reader without a published
  * session was answered under one bound and failed under two. No other backend may fail so, and the in-memory index
  * does not (MemorySearchRulesTest). */
final class PostgresSearch(db: Database, archive: PostgresArchive,config: Config,budget: SemanticLegBudget) extends SearchIndex {
  def this(db: Database,archive: PostgresArchive,config: Config) = this(db,archive,config,SemanticLegBudget.production)
  /** The filters of a relation with ch_sources `s`, the published revision's metadata `r.metadata` and the published
    * ch_generations row `published` (none: the tag filter reads the generation of `s.published`). */
  private def filter(f: SearchFilter,published: Option[String]): (String,List[Sql.Param]) = {
    SearchPolicy.validate(f)
    val b = List.newBuilder[String]; val p = List.newBuilder[Sql.Param]
    List(("project",f.project),("gitBranch",f.gitBranch)).foreach { case (key,v) => v.foreach { s => b += s"r.metadata->>'$key'=?"; p += s } }
    f.after.foreach { s => b += "(r.metadata->>'startedAt')::timestamptz>=?::timestamptz"; p += s }
    f.before.foreach { s => b += "(r.metadata->>'startedAt')::timestamptz<=?::timestamptz"; p += s }
    val generated=published.fold(s"ch_generations tagged_g CROSS JOIN LATERAL ${GenerationRows.tags("tagged_g.id","tagged_g.lineage","tagged_g.lineage_version")} tagged WHERE tagged_g.id=s.published AND")(g => s"${GenerationRows.tags(s"$g.id",s"$g.lineage",s"$g.lineage_version")} tagged WHERE")
    f.tags.foreach { s => b += s"((r.metadata->'tags') @> ?::jsonb OR EXISTS(SELECT 1 FROM $generated tagged.tag=?))"; val tag=io.circe.Json.arr(io.circe.Json.fromString(s)).noSpaces; p += tag; p += s }
    (b.result().map(" AND "+_).mkString,p.result())
  }
  private def facetCorpus(reader: String,f: SearchFilter): SearchStatement = {
    val (fs,p)=filter(f,Some("g"))
    SearchStatement(s"WITH corpus AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version,r.metadata FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision WHERE ${archive.indexVisible}$fs)",List(reader,reader,reader)++p)
  }
  private[chronicle] def statement(reader: String,q: SearchQuery,vector: Option[List[Double]]): SearchStatement = statement(reader,q,vector,LegPass.Index)
  private[chronicle] def statement(reader: String,q: SearchQuery,vector: Option[List[Double]],pass: LegPass): SearchStatement = {
    val (fs,fp)=filter(q.filter,None)
    // OFFSET 0 keeps the live authorization check inside the ordered index scan, before its limit: the row is a piece of
    // the published generation, whose revision's metadata the filters read.
    val authorized=s"(SELECT true FROM ch_sources s CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r WHERE s.id=ch.session_id AND ${archive.indexVisible}$fs OFFSET 0)"
    val acl: List[Sql.Param]=List(reader,reader,reader)++fp
    val lexicalPredicate=if(q.query.nonEmpty) "ch.document @@ websearch_to_tsquery('english',?) AND " else ""
    val lexicalArgs: List[Sql.Param]=(if(q.query.nonEmpty) List(q.query) else Nil)++acl
    val fields="ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal,ch.document,ch.embedding"
    if(q.mode==SearchMode.Lexical) {
      SearchStatement(s"WITH candidates AS(SELECT $fields,ts_rank_cd(ch.document,websearch_to_tsquery('english',?)) AS lex FROM ch_search_chunks ch WHERE $lexicalPredicate$authorized),scored AS(SELECT *,lex AS score FROM candidates),sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,${SearchPolicy.tieBreakSql("")})",List(q.query)++lexicalArgs)
    } else {
      val dimensions=SearchPolicy.dimensions(config)
      val queryVector=SearchPolicy.vector(vector.getOrElse(throw DomainError("unavailable","query embedding unavailable")),config)
      val (ann,annArgs)=pass match {
        case LegPass.Index =>
          (s"ann AS MATERIALIZED(SELECT $fields FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND ${IndexProfiles.compatibleSql("ch.profile")} AND $authorized ORDER BY ${CandidateSql.annDistance(dimensions,"ch.embedding")} LIMIT ${SearchPolicy.candidatesPerLeg})",
            List[Sql.Param](EmbeddingSpaceDescriptor.from(config.embedding).id)++acl++List(queryVector))
        case LegPass.Exact =>
          (s"ann AS MATERIALIZED(SELECT $fields FROM ${visibleChunks(fs)} AND vector_dims(ch.embedding)=$dimensions ORDER BY ch.embedding <=> ?::vector,${SearchPolicy.tieBreakSql("ch.")} LIMIT ${SearchPolicy.candidatesPerLeg})",
            acl++List(EmbeddingSpaceDescriptor.from(config.embedding).id,queryVector))
      }
      val (legs,legArgs)=if(q.mode==SearchMode.Hybrid && q.query.nonEmpty) {
        (s",lexical AS MATERIALIZED(SELECT $fields FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND ${IndexProfiles.compatibleSql("ch.profile")} AND $lexicalPredicate$authorized ORDER BY ts_rank_cd(ch.document,websearch_to_tsquery('english',?)) DESC,${SearchPolicy.tieBreakSql("ch.")} LIMIT ${SearchPolicy.candidatesPerLeg}),candidates AS(SELECT * FROM ann UNION SELECT * FROM lexical)",List(EmbeddingSpaceDescriptor.from(config.embedding).id)++lexicalArgs++List(q.query))
      } else (",candidates AS(SELECT * FROM ann)",Nil)
      // Shared executable reranking retains the exact original-vector/RRF/entity algorithm.
      val mode=if(q.mode==SearchMode.Semantic) RetrievalMode.Semantic else RetrievalMode.Hybrid
      SearchStatement(s"WITH $ann$legs,"+CandidateSql.rerankCtes(mode,"session_id",SearchPolicy.tieBreak),annArgs++legArgs++List(q.query,q.query,queryVector),ann=true)
    }
  }
  /** The leg's visible set from the source side (the session index, not the vector index): pieces of the published
    * generations of visible sessions passing the filters (read as the authorization reads them), of a compatible
    * profile. Arguments: the ACL's and filters', then the space. */
  private def visibleChunks(fs: String): String =
    s"ch_sources s JOIN ch_search_chunks ch ON ch.session_id=s.id CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r WHERE ${archive.indexVisible}$fs AND ${IndexProfiles.compatibleSql("ch.profile")}"
  private def visibleCount(c: Connection,reader: String,q: SearchQuery): Long = {
    val (fs,fp)=filter(q.filter,None)
    Sql.one(c,s"SELECT count(*) FROM (SELECT 1 FROM ${visibleChunks(fs)} AND vector_dims(ch.embedding)=${SearchPolicy.dimensions(config)} LIMIT ?) visible",
      (List[Sql.Param](reader,reader,reader)++fp++List(EmbeddingSpaceDescriptor.from(config.embedding).id,SemanticLeg.visibleCap(budget)))*)(_.getLong(1)).get
  }
  private[chronicle] def legacyStatement(reader: String,q: SearchQuery,vector: Option[List[Double]]): SearchStatement = {
    val (fs,fp)=filter(q.filter,Some("g"))
    val semantic=q.mode!=SearchMode.Lexical
    val distance=if(semantic) "embedding <=> ?::vector" else "0.0"
    val score=q.mode match {
      case SearchMode.Lexical => "lex"
      case SearchMode.Semantic => "1.0-distance"
      case SearchMode.Hybrid => s"(CASE WHEN lex>0 THEN 1.0/(${SearchPolicy.reciprocalRankConstant}+lr) ELSE 0 END)+1.0/(${SearchPolicy.reciprocalRankConstant}+vr)"
    }
    val matches=if(q.mode==SearchMode.Lexical && q.query.nonEmpty) "WHERE lex>0" else ""
    val compatibility=if(semantic) " AND "+IndexProfiles.compatibleSql("g.profile") else ""
    val ties=SearchPolicy.tieBreakSql("")
    SearchStatement(s"WITH corpus AS MATERIALIZED(SELECT ch.id,ch.ordinal,ch.document,ch.embedding,s.id AS session_id,g.id AS generation,g.revision FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision CROSS JOIN LATERAL(${GenerationRows.members(GenerationRows.Kind.Piece,"g.id")}) m JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi WHERE ${archive.indexVisible}$fs$compatibility),ranked AS(SELECT *,ts_rank_cd(document,websearch_to_tsquery('english',?)) AS lex,$distance AS distance FROM corpus),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,$ties) AS lr,row_number() OVER(ORDER BY distance,$ties) AS vr FROM ranked),scored AS(SELECT *,$score AS score FROM ranked2 $matches),sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,$ties)",List(reader,reader,reader)++fp++(if(semantic) List(EmbeddingSpaceDescriptor.from(config.embedding).id) else Nil)++List(q.query)++(if(semantic) List(SearchPolicy.vector(vector.getOrElse(throw DomainError("unavailable","query embedding unavailable")),config)) else Nil))
  }
  private[chronicle] def pageStatement(plan: SearchStatement,q: SearchQuery): SearchStatement = {
    val annRows=if(plan.ann) "(SELECT count(*) FROM ann) AS ann_rows," else ""
    // A hit's view is its session's published generation and revision (the chunk's row may be an earlier origin's); only the
    // page's hits read it, not every ranked session.
    SearchStatement(plan.sql+s",result_sessions AS MATERIALIZED(SELECT id,session_id,score FROM sessions) SELECT counted.total,${annRows}page.id,page.generation,page.session_id,page.revision,page.score FROM (SELECT count(*) AS total FROM result_sessions) counted LEFT JOIN LATERAL(SELECT hit.id,hs.published AS generation,hit.session_id,hp.revision,hit.score FROM (SELECT * FROM result_sessions ORDER BY score DESC,session_id LIMIT ? OFFSET ?) hit JOIN ch_sources hs ON hs.id=hit.session_id JOIN ch_generations hp ON hp.id=hs.published) page ON true ORDER BY page.score DESC,page.session_id",plan.args++List(q.limit,q.offset),plan.ann)
  }
  def search(reader: String,q: SearchQuery,vector: Option[List[Double]],readBudget: ReadBudget): SearchResult = run(reader,q,vector,false,ReadMaterialization(readBudget))
  /** The exact search of this adapter, kept for its own suites as the oracle of the candidate window: every piece of the
    * corpus ranked, no window. No port and no caller in the server has it. */
  def searchLegacy(reader: String,q: SearchQuery,vector: Option[List[Double]]): SearchResult = searchLegacy(reader,q,vector,ReadBudget.unrestricted)
  def searchLegacy(reader: String,q: SearchQuery,vector: Option[List[Double]],readBudget: ReadBudget): SearchResult = run(reader,q,vector,true,ReadMaterialization(readBudget))
  private final case class Reference(id: UUID,sessionId: UUID,view: ContentView,score: Double)
  private def referenceBytes(total: Int,reference: Option[Reference]): Long = JsonUtf8Size(io.circe.Json.obj(
    "total"->io.circe.Json.fromInt(total),"id"->reference.map(r => io.circe.Json.fromString(r.id.toString)).getOrElse(io.circe.Json.Null),
    "generation"->reference.flatMap(_.view.generationId).map(id => io.circe.Json.fromString(id.toString)).getOrElse(io.circe.Json.Null),
    "session_id"->reference.map(r => io.circe.Json.fromString(r.sessionId.toString)).getOrElse(io.circe.Json.Null),
    "revision"->reference.map(r => io.circe.Json.fromInt(r.view.revision)).getOrElse(io.circe.Json.Null),
    "score"->reference.map(r => io.circe.Json.fromDoubleOrNull(r.score)).getOrElse(io.circe.Json.Null)))
  private def run(reader: String,q: SearchQuery,vector: Option[List[Double]],legacy: Boolean,materialization: ReadMaterialization): SearchResult = IndexedRead.transaction(db) { c =>
    materialization.begin(c)
    SearchPolicy.validateQuery(q,legacy)
    if(q.mode!=SearchMode.Lexical) {
      IndexProfiles.semantic(c,reader,archive,EmbeddingSpaceDescriptor.from(config.embedding),materialization)
      SemanticLeg.configure(c,budget)
    }
    val semanticLeg= !legacy && q.mode!=SearchMode.Lexical
    def execute(pass: LegPass): List[(Int,Option[Reference],Long)] = {
      val page=pageStatement(if(legacy) legacyStatement(reader,q,vector) else statement(reader,q,vector,pass),q)
      Sql.rows(c,page.sql,page.args*) { r =>
        // A null session ID is the LEFT JOIN padding row for an empty page, not a nullable hit.
        val reference=Option(r.getObject("session_id",classOf[UUID])).map { id =>
          Reference(r.getObject("id",classOf[UUID]),id,ContentView(r.getInt("revision"),Some(r.getObject("generation",classOf[UUID]))),r.getDouble("score"))
        }
        (r.getInt("total"),reference,if(semanticLeg) r.getLong("ann_rows") else 0L)
      }
    }
    val rows=if(!semanticLeg) execute(LegPass.Index).map((total,reference,_) => (total,reference)) else
      SemanticLeg.complete(c,budget,List(()))(passes => execute(passes.getOrElse((),LegPass.Index)))(rows => Map(() -> rows.head._3))(_ => visibleCount(c,reader,q))
        .map((total,reference,_) => (total,reference))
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
  def facets(reader: String,f: SearchFilter,readBudget: ReadBudget): FacetsResult = IndexedRead.transaction(db) { c =>
    val materialization=ReadMaterialization(readBudget)
    materialization.begin(c)
    PassageStorage.requireCurrentPublications(c,archive.indexVisible,reader)
    val source=facetCorpus(reader,f)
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
    TagSearchPolicy.validate(q)
    val corpus=facetCorpus(reader,q.filter)
    val position=if(q.afterTag.nonEmpty) " AND tag COLLATE \"C\">? COLLATE \"C\"" else ""
    val selection=corpus.sql+",tag_sessions AS (SELECT id,jsonb_array_elements_text(metadata->'tags') COLLATE \"C\" AS tag FROM corpus UNION "+
      s"SELECT corpus.id,ch.tag COLLATE \"C\" FROM corpus CROSS JOIN LATERAL ${GenerationRows.tags("corpus.published","corpus.lineage","corpus.lineage_version")} ch) "+
      "SELECT tag AS value,count(DISTINCT id) AS n FROM tag_sessions WHERE strpos(lower(tag COLLATE pg_unicode_fast),lower(? COLLATE pg_unicode_fast))>0"+position+
      " GROUP BY tag ORDER BY tag COLLATE \"C\" LIMIT ?"
    val args=corpus.args++List[Sql.Param](q.query)++q.afterTag.toList++List(q.limit)
    IndexedRead.transaction(db) { c =>
      val materialization=ReadMaterialization(readBudget)
      materialization.begin(c)
      PassageStorage.requireCurrentPublications(c,archive.indexVisible,reader)
      materialization.selected(c,ReadSources.Selection(ReadSources.Query(selection,args),"value COLLATE \"C\"",q.limit)) { value =>
        val cursor=value.hcursor
        val text=cursor.get[String]("value").fold(_ => throw DomainError("projection","invalid tag value"),identity)
        val count=cursor.get[Long]("n").fold(_ => throw DomainError("projection","invalid tag count"),TagSearchPolicy.count)
        Facet(text,count)
      }
    }
  }
}
