package chronicle.storage.clickhouse

import chronicle.{Check, Config, DomainError, EmbeddingSpaceDescriptor, IndexPolicy, IndexProfiles, JsonUtf8Size, ReadBudget, SearchIndex, SearchPolicy, SearchWords, SessionScope, SessionScopePolicy,
  TagSearchPolicy, TagSearchQuery, TextFold, Wire}
import chronicle.api.{Chunk, ContentView, Facet, FacetsResult, SearchCountScope, SearchFilter, SearchHit, SearchMode, SearchQuery, SearchResult}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, Record, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** The statements of [[SearchIndex]] on this store (the design's 5.3, M9). Each takes the corpus from the scope rows
  * of the owners the reader may read (`ch.pub`, one declared table) inside the statement that ranks, counts or lists:
  * the filter and the scope stand in that one reading of the corpus, before every limit and every count.
  *
  * '''The corpus.''' `pub` is read once, into arrays of the statement's own (a common table expression would be read
  * again by each reference): the sources that pass the filter and the scope, each with its view and its runs of
  * pieces. A tag filter asks the tags' rows (`ch.pubtag`) for the sources that have every tag; a scope is the ids of
  * its sessions, resolved before ([[resolved]]).
  *
  * '''The pieces.''' `ch_pieces` and `ch_vectors_<d>` are ordered by owner, source and stage. A statement reads of
  * them the stages that the corpus's runs name, in the same statement (the engine's rule for staged rows), and of
  * each stage the run's range of ordinals: a repeat's copies and the rows a later version replaced lie outside it. */
private[clickhouse] object SearchStatements {
  import ChronicleKinds.{Producer, Pub, PubTag, SrcBy}
  /** What travels in an array parameter without an escape: an id, a stage's id, a word of the rule `words`. */
  def plain(values: Iterable[String]): Parameter = {
    values.foreach(value => require(!value.exists(char => char == '\'' || char == '\\' || char.isControl), "a value of an array parameter needs no escape"))
    Parameter.Text(values.map("'" + _ + "'").mkString("[", ",", "]"))
  }
  private val Source = "substring(key, -36)"
  /** A publication that fails `facets` and `tags`: not in a current format, and not retired. */
  private val Stale = s"(a1[${PubRow.Current}] = '0' AND a1[${PubRow.Retired}] = '0')"

  /** The corpus of `owner`'s published sources under `filter` and `scope` (None: no scope), as a predicate over the
    * rows of `pub` with the tables and the parameters it needs. A time bound is its microsecond, as the filter's
    * validation admitted it. */
  final case class Corpus(access: OwnerAccess.Relation, filter: SearchFilter, scope: Option[Vector[UUID]]) {
    private def micros(bound: String): Long = SearchPolicy.microsecond(bound).getOrElse(throw DomainError("internal", "a time bound that the filter's validation admitted is not placed"))
    private val clauses: List[(String, List[(String, Parameter)])] = List(
      filter.project.map(value => s"(a1[${PubRow.HasProject}] = '1' AND a1[${PubRow.Project}] = {project:String})" -> List("project" -> Parameter.Text(value))),
      filter.gitBranch.map(value => s"(a1[${PubRow.HasBranch}] = '1' AND a1[${PubRow.Branch}] = {branch:String})" -> List("branch" -> Parameter.Text(value))),
      filter.after.map(value => s"(n1 != ${PubRow.NoStart} AND n1 >= {after:Int64})" -> List("after" -> Parameter.Whole(micros(value)))),
      filter.before.map(value => s"(n1 != ${PubRow.NoStart} AND n1 <= {before:Int64})" -> List("before" -> Parameter.Whole(micros(value)))),
      Option.when(filter.tags.nonEmpty)(s"$Source IN (SELECT $Source FROM tags WHERE hasAll(a1, [${filter.tags.indices.map(index => s"{tag$index:String}").mkString(", ")}]))" ->
        filter.tags.zipWithIndex.map((tag, index) => s"tag$index" -> Parameter.Text(tag))),
      scope.map(ids => s"$Source IN (SELECT arrayJoin({scope:Array(String)}))" -> List("scope" -> plain(ids.map(_.toString))))).flatten
    val where: String = if (clauses.isEmpty) "1" else clauses.map(_._1).mkString(" AND ")
    val parameters: List[(String, Parameter)] = access.parameters ++ clauses.flatMap(_._2)
    val pub: SnapshotTable = access.table("pub", Pub)
    val tags: SnapshotTable = access.table("tags", PubTag)
    val admitted: String = access.admission("key", indexed = true)
    /** The tables a statement over this corpus declares; `tagged`: it reads the tags' rows itself. */
    def tables(tagged: Boolean): List[SnapshotTable] = (if (tagged || filter.tags.nonEmpty) List(pub, tags) else List(pub)) ++ access.tables(indexed = true)
  }

  /** What a read asks of the reader's whole corpus, whatever its filter and scope: the profiles its publications
    * were published under, and how many of them are not in a current format without being retired. */
  final case class Facts(profiles: Vector[String], stale: Long)
  /** The scalar of a statement that holds the corpus: the sources that pass, each with its generation, revision,
    * the two flags, the cost of its description and its runs, and the [[Facts]] of the whole of `pub`. */
  private def scoped(corpus: Corpus): String =
    s"""(SELECT (groupArrayIf(source, ok), groupArrayIf(generation, ok), groupArrayIf(revision, ok), groupArrayIf(state, ok), groupArrayIf(described, ok), groupArrayIf(runs, ok), groupUniqArray(profile), countIf(stale)) FROM (
       |  SELECT $Source AS source, s1 AS generation, n2 AS revision, concat(a1[${PubRow.Current}], a1[${PubRow.Retired}]) AS state, a1[${PubRow.Described}] AS described, a2 AS runs, s2 AS profile,
       |    $Stale AS stale, (${corpus.where}) AS ok FROM pub WHERE ${corpus.admitted})) AS scoped""".stripMargin
  /** The runs of the corpus's pieces, a row each: source, the pieces' stage, the vectors' stage, the range. */
  private val Held = "held AS (SELECT run.1 AS source, run.2 AS stage, run.3 AS vectors, run.4 AS lo, run.5 AS hi FROM (SELECT arrayJoin(arrayFlatten(arrayMap((source, runs) -> " +
    "arrayMap(i -> (source, runs[4 * i + 1], runs[4 * i + 2], toUInt64(runs[4 * i + 3]), toUInt64(runs[4 * i + 4])), range(intDiv(length(runs), 4))), scoped.1, scoped.6))) AS run))"
  /** The pieces of the corpus as rows `r` of `table` joined with their run `h`; `stage`: the column of `h` that names
    * the table's stage. `ALL`: a stage is joined with every run that names it (a later version cuts a part in two). */
  private def pieces(table: String, stage: String, corpus: Corpus): String = s"$table AS r ALL INNER JOIN held AS h ON r.source = h.source AND r.stage = h.$stage " +
    s"WHERE ${namespace(corpus, "r.")}(r.source, r.stage) IN (SELECT source, $stage FROM held) AND r.ordinal >= h.lo AND r.ordinal < h.hi"
  private def namespace(corpus: Corpus, alias: String): String = if (corpus.access.shared) "" else s"${alias}namespace = {owner:String} AND "
  /** The sessions found, each by its best piece: among pieces of one score the one of the lowest ordinal. */
  private def best(candidates: String): String =
    s"(SELECT groupArray((source, top, first, kept)) FROM (SELECT source, max(score) AS top, argMax(ordinal, (score, -toInt64(ordinal))) AS first, argMax(stage, (score, -toInt64(ordinal))) AS kept FROM ($candidates) GROUP BY source)) AS matched"
  /** The page of the sessions found, by score descending and then by the session's id, and the id and the stored cost
    * of each one's piece, read by the table's key: nothing else of a piece leaves the statement. */
  private def paged(corpus: Corpus) = List("arraySlice(arraySort(m -> (-m.2, m.1), matched), {offset:UInt64} + 1, {limit:UInt64}) AS page",
    s"(SELECT (groupArray(source), groupArray(ordinal), groupArray(id), groupArray(cost)) FROM (SELECT source, toUInt64(ordinal) AS ordinal, JSONExtractString(value, 'id') AS id, toUInt64(cost) AS cost " +
      s"FROM ${ChronicleTables.Pieces.name} WHERE ${namespace(corpus, "")}(source, stage, ordinal) IN (SELECT z.1, z.4, z.3 FROM (SELECT arrayJoin(page) AS z)))) AS found")
  private def view(place: Int): String = s"arrayMap(m -> scoped.$place[indexOf(scoped.1, m.1)], page)"
  private val Answer = s"SELECT toUInt64(length(matched)) AS total, arrayMap(m -> m.1, page) AS sources, arrayMap(m -> toString(m.2), page) AS scores, arrayMap(m -> toUInt64(m.3), page) AS ordinals, " +
    s"arrayMap(m -> m.4, page) AS stages, ${view(2)} AS generations, ${view(3)} AS revisions, ${view(4)} AS states, ${view(5)} AS described, " +
    "found.1 AS piece_sources, found.2 AS piece_ordinals, found.3 AS piece_ids, found.4 AS piece_costs, scoped.7 AS profiles, toUInt64(scoped.8) AS stale"

  /** A hit of a page as its statement answers it: the session, its view and the two flags of its publication, what
    * its description costs, and its piece: the stage and ordinal it is fetched by, its id, the stored cost of its row
    * `{"value"}`, its score. */
  final case class Found(source: UUID, generation: UUID, revision: Int, current: Boolean, retired: Boolean, described: Long, stage: String, ordinal: Long, piece: UUID, cost: Long, score: Double)
  final case class Page(total: Int, hits: Vector[Found], facts: Facts)
  private def page(record: Record): Page = {
    val kind = Pub
    val (sources, scores, ordinals, stages) = (record.texts("sources"), record.texts("scores"), record.wholes("ordinals"), record.texts("stages"))
    val (generations, revisions, states, described) = (record.texts("generations"), record.wholes("revisions"), record.texts("states"), record.texts("described"))
    val pieces = record.texts("piece_sources").zip(record.wholes("piece_ordinals")).zip(record.texts("piece_ids").zip(record.wholes("piece_costs"))).toMap
    if (Set(scores.size, ordinals.size, stages.size, generations.size, revisions.size, states.size, described.size) != Set(sources.size)) Stored.broken(kind)
    val total = record.whole("total")
    if (!total.isValidInt) Stored.broken(kind)
    Page(total.toInt, sources.indices.toVector.map { index =>
      val (id, cost) = pieces.getOrElse((sources(index), ordinals(index)), throw DomainError("projection", "search chunk projection missing"))
      Found(Stored.id(kind, sources(index)), Stored.id(kind, generations(index)), if (revisions(index).isValidInt) revisions(index).toInt else Stored.broken(kind), states(index).startsWith("1"),
        states(index).endsWith("1"), described(index).toLongOption.getOrElse(Stored.broken(kind)), stages(index), ordinals(index), Stored.id(kind, id), cost,
        scores(index).toDoubleOption.getOrElse(Stored.broken(kind)))
    }, Facts(record.texts("profiles"), record.whole("stale")))
  }
  private def statement(steps: List[String], corpus: Corpus, more: List[(String, Parameter)], offset: Int, limit: Int, bound: Option[FiniteDuration]): SnapshotQuery =
    SnapshotQuery(s"SELECT * FROM (WITH ${(steps ++ paged(corpus)).mkString(",\n")}\n$Answer)", corpus.tables(tagged = false),
      corpus.parameters ++ Option.when(!corpus.access.shared)("owner" -> Parameter.Text(corpus.access.reader)) ++ more ++ List("offset" -> Parameter.Whole(offset.toLong), "limit" -> Parameter.Whole(limit.toLong)), bound)

  /** The server's function that asks the text index takes at most this many words in a call (documented; the
    * retrieval adapter's `RetrievalStatements.WordsPerCall`): a text of more words is a conjunction of calls. */
  val WordsPerCall = 64
  /** A piece holds every word of `needles`, through the text index. */
  private def holdsAll(needles: Vector[String]): (String, List[(String, Parameter)]) = {
    val groups = needles.grouped(WordsPerCall).toVector
    groups.indices.map(group => s"hasAllTokens(r.words, {words_$group:Array(String)})").mkString(" AND ") -> groups.zipWithIndex.map((group, index) => s"words_$index" -> plain(group)).toList
  }
  /** The lexical score of a piece: how many of its words are words of the text ([[SearchWords]]). */
  private val Hit = "toFloat64(arrayCount(word -> has({words:Array(String)}, word), splitByChar(' ', r.words)))"
  /** What a text asks of a piece: nothing for the empty text, which every piece matches with score 0; every word of
    * a text that has words; and no piece at all for a text without a word. */
  private def matching(text: String): (String, String, List[(String, Parameter)]) = {
    val needles = SearchWords.of(text).distinct
    if (text.isEmpty) ("", "toFloat64(0)", Nil)
    else if (needles.isEmpty) (" AND 0", "toFloat64(0)", Nil)
    else { val (held, parameters) = holdsAll(needles); (s" AND $held", Hit, ("words" -> plain(needles)) :: parameters) }
  }

  /** A lexical search: every session of the corpus with a piece that matches `text`, by its best piece; `total`
    * counts them all, and the page is cut in the statement. No candidate bound. */
  def lexical(corpus: Corpus, text: String, offset: Int, limit: Int, bound: Option[FiniteDuration]): (SnapshotQuery, Record => Page) = {
    val (matches, score, parameters) = matching(text)
    val candidates = s"SELECT r.source AS source, r.ordinal AS ordinal, r.stage AS stage, $score AS score FROM ${pieces(ChronicleTables.Pieces.name, "stage", corpus)}$matches"
    (statement(List(scoped(corpus), Held, best(candidates)), corpus, parameters, offset, limit, bound), page)
  }
  /** A semantic or a hybrid search. The semantic leg is exact: the cosine distance of every vector of the corpus's
    * runs to the query's, the nearest `window` pieces, pieces of one distance by session and ordinal. Semantic: a
    * piece scores one less its distance. Hybrid: with a text that has words, the `window` matching pieces that
    * match best (by the lexical score, then session and ordinal) join the candidates; every candidate scores the
    * reciprocal of 60 plus its rank by distance among the candidates, and one that matches the text, whichever leg
    * brought it, the reciprocal of 60 plus its rank by lexical score among those that match as well. `total` counts
    * the sessions among the candidates. */
  def ranked(corpus: Corpus, vectors: String, wanted: Seq[Double], hybrid: Boolean, text: String, window: Int, offset: Int, limit: Int, bound: Option[FiniteDuration]): (SnapshotQuery, Record => Page) = {
    val reciprocal = SearchPolicy.reciprocalRankConstant
    val distance = "cosineDistance(arrayMap(x -> toFloat64(x), r.embedding), wanted)"
    val nearest = s"(SELECT groupArray((source, ordinal, distance, stage, vectors)) FROM (SELECT r.source AS source, r.ordinal AS ordinal, $distance AS distance, h.stage AS stage, h.vectors AS vectors " +
      s"FROM ${pieces(vectors, "vectors", corpus)} ORDER BY distance ASC, source ASC, ordinal ASC LIMIT {window:UInt64})) AS nearest"
    val needles = if (hybrid) SearchWords.of(text).distinct else Vector.empty
    val (steps, parameters) =
      if (!hybrid) (List(best("SELECT n.1 AS source, n.2 AS ordinal, n.4 AS stage, 1 - n.3 AS score FROM (SELECT arrayJoin(nearest) AS n)")), Nil)
      // No word to match: every candidate is a nearest piece, and its rank by distance is its place among them.
      else if (needles.isEmpty) (List("arraySort(n -> (n.3, n.1, n.2), nearest) AS ordered",
        best(s"SELECT c.1.1 AS source, c.1.2 AS ordinal, c.1.4 AS stage, 1 / ($reciprocal + c.2) AS score FROM (SELECT arrayJoin(arrayZip(ordered, arrayEnumerate(ordered))) AS c)")), Nil)
      else {
        val (held, words) = holdsAll(needles)
        val keys = "(SELECT c.1, c.STAGE, c.2 FROM (SELECT arrayJoin(candidates) AS c))"
        (List(
          s"(SELECT groupArray((source, ordinal, stage, vectors)) FROM (SELECT r.source AS source, r.ordinal AS ordinal, h.stage AS stage, h.vectors AS vectors, $Hit AS hit " +
            s"FROM ${pieces(ChronicleTables.Pieces.name, "stage", corpus)} AND h.vectors != '' AND $held ORDER BY hit DESC, source ASC, ordinal ASC LIMIT {window:UInt64})) AS lexical",
          "arrayDistinct(arrayConcat(arrayMap(n -> (n.1, n.2, n.4, n.5), nearest), lexical)) AS candidates",
          best(s"SELECT source, ordinal, stage, 1 / ($reciprocal + row_number() OVER (ORDER BY distance ASC, source ASC, ordinal ASC)) + " +
            s"if(matches, 1 / ($reciprocal + row_number() OVER (PARTITION BY matches ORDER BY hit DESC, source ASC, ordinal ASC)), 0) AS score FROM (" +
            s"SELECT d.source AS source, d.ordinal AS ordinal, p.stage AS stage, d.distance AS distance, p.matches AS matches, p.hit AS hit FROM " +
            s"(SELECT r.source AS source, r.ordinal AS ordinal, $distance AS distance FROM $vectors AS r WHERE ${namespace(corpus, "r.")}(r.source, r.stage, r.ordinal) IN ${keys.replace("STAGE", "4")}) AS d " +
            s"ALL INNER JOIN (SELECT r.source AS source, r.ordinal AS ordinal, r.stage AS stage, hasAll(splitByChar(' ', r.words), {words:Array(String)}) AS matches, $Hit AS hit " +
            s"FROM ${ChronicleTables.Pieces.name} AS r WHERE ${namespace(corpus, "r.")}(r.source, r.stage, r.ordinal) IN ${keys.replace("STAGE", "3")}) AS p ON p.source = d.source AND p.ordinal = d.ordinal)")),
          ("words" -> plain(needles)) :: words)
      }
    val more = List("wanted" -> Parameter.Text(wanted.map(value => java.lang.Float.toString(value.toFloat)).mkString("[", ",", "]")), "window" -> Parameter.Whole(window.toLong)) ++ parameters
    (statement("arrayMap(x -> toFloat64(x), {wanted:Array(Float32)}) AS wanted" :: scoped(corpus) :: Held :: nearest :: steps, corpus, more, offset, limit, bound), page)
  }

  /** The chunks of a page's hits, each by its source, its stage and its ordinal: the stored values, fetched once they
    * are charged. The statement reads them through the scope rows of the page's sources. */
  def chunks(access: OwnerAccess.Relation, hits: Vector[(Found, StoredSource)], bound: Option[FiniteDuration]): SnapshotQuery = {
    val namespace = if (access.shared) "" else "namespace = {owner:String} AND "
    SnapshotQuery(s"SELECT source, toUInt64(ordinal) AS ordinal, value FROM ${ChronicleTables.Pieces.name} WHERE ${namespace}source IN (SELECT $Source FROM pub) " +
      "AND (source, stage, ordinal) IN (SELECT z.1, z.2, z.3 FROM (SELECT arrayJoin(arrayZip({sources:Array(String)}, {stages:Array(String)}, {ordinals:Array(UInt32)})) AS z))",
      List(SnapshotTable.under("pub", Pub.name, hits.map((hit, source) => PubRow.key(source.owner, hit.source)).toList)),
      List("sources" -> plain(hits.map(_._1.source.toString)), "stages" -> plain(hits.map(_._1.stage)), "ordinals" -> Parameter.Text(hits.map(_._1.ordinal).mkString("[", ",", "]"))) ++
        Option.when(!access.shared)("owner" -> Parameter.Text(access.reader)), bound)
  }

  /** The three fields of `facets` over the corpus, each its `most` values of the highest counts (the statement
    * selects them; their order in the answer is the caller's), with the [[Facts]] of the whole corpus. */
  def facets(corpus: Corpus, most: Int, bound: Option[FiniteDuration]): (SnapshotQuery, Record => (Vector[List[Facet]], Facts)) = {
    def field(name: String, rows: String): String = s"(SELECT (groupArray(value), groupArray(n)) FROM (SELECT value, count() AS n FROM ($rows) GROUP BY value ORDER BY n DESC, value ASC LIMIT {most:UInt64})) AS $name"
    val text = s"""SELECT * FROM (WITH
      |(SELECT (groupArrayIf(source, ok), groupArrayIf(project, ok AND has_project), groupArrayIf(branch, ok AND has_branch), groupUniqArray(profile), countIf(stale)) FROM (
      |  SELECT $Source AS source, a1[${PubRow.HasProject}] = '1' AS has_project, a1[${PubRow.Project}] AS project, a1[${PubRow.HasBranch}] = '1' AS has_branch, a1[${PubRow.Branch}] AS branch, s2 AS profile,
      |    $Stale AS stale, (${corpus.where}) AS ok FROM pub WHERE ${corpus.admitted})) AS scoped,
      |${field("projects", "SELECT arrayJoin(scoped.2) AS value")},
      |${field("branches", "SELECT arrayJoin(scoped.3) AS value")},
      |${field("tagged", s"SELECT arrayJoin(a1) AS value FROM tags WHERE $Source IN (SELECT arrayJoin(scoped.1))")}
      |SELECT projects.1 AS project_values, projects.2 AS project_counts, branches.1 AS branch_values, branches.2 AS branch_counts, tagged.1 AS tag_values, tagged.2 AS tag_counts,
      |  scoped.4 AS profiles, toUInt64(scoped.5) AS stale)""".stripMargin
    def counted(record: Record, name: String): List[Facet] = {
      val (values, counts) = (record.texts(s"${name}_values"), record.wholes(s"${name}_counts"))
      if (values.size != counts.size) Stored.broken(Pub)
      values.zip(counts).toList.map((value, count) => Facet(value, TagSearchPolicy.count(count)))
    }
    (SnapshotQuery(text, corpus.tables(tagged = true), corpus.parameters :+ ("most" -> Parameter.Whole(most.toLong)), bound),
      record => (Vector(counted(record, "project"), counted(record, "branch"), counted(record, "tag")), Facts(record.texts("profiles"), record.whole("stale"))))
  }
  /** A page of the tag catalog over the corpus: the tags whose fold holds `needle`, the fold of the query, after
    * `after`, the first `limit` in the order of their bytes (which is the order of their code points), each with
    * the count of the sessions that have it. The cursor travels as `after_tag`: `after` is the corpus's parameter
    * for a filter's lower bound of the start, and a page after a tag under such a filter carries both. */
  def tags(corpus: Corpus, needle: String, after: Option[String], limit: Int, bound: Option[FiniteDuration]): (SnapshotQuery, Record => (List[Facet], Facts)) = {
    val text = s"""SELECT * FROM (WITH
      |(SELECT (groupArrayIf(source, ok), groupUniqArray(profile), countIf(stale)) FROM (SELECT $Source AS source, s2 AS profile, $Stale AS stale, (${corpus.where}) AS ok FROM pub WHERE ${corpus.admitted})) AS scoped,
      |(SELECT (groupArray(tag), groupArray(n)) FROM (SELECT z.1 AS tag, count() AS n FROM (SELECT arrayJoin(arrayZip(a1, a2)) AS z FROM tags WHERE $Source IN (SELECT arrayJoin(scoped.1)))
      |  WHERE position(z.2, {needle:String}) > 0${if (after.nonEmpty) " AND z.1 > {after_tag:String}" else ""} GROUP BY tag ORDER BY tag ASC LIMIT {limit:UInt64})) AS listed
      |SELECT listed.1 AS tag_values, listed.2 AS tag_counts, scoped.2 AS profiles, toUInt64(scoped.3) AS stale)""".stripMargin
    val parameters = corpus.parameters ++ List("needle" -> Parameter.Text(needle), "limit" -> Parameter.Whole(limit.toLong)) ++ after.map(tag => "after_tag" -> Parameter.Text(tag))
    (SnapshotQuery(text, corpus.tables(tagged = true), parameters, bound), { record =>
      val (values, counts) = (record.texts("tag_values"), record.wholes("tag_counts"))
      if (values.size != counts.size) Stored.broken(PubTag)
      (values.zip(counts).toList.map((value, count) => Facet(value, TagSearchPolicy.count(count))), Facts(record.texts("profiles"), record.whole("stale")))
    })
  }

  /** The sessions a scope names among `owner`'s sources, published or not, with the [[Facts]] of the owner's corpus
    * (`facts`: asked for): the ids of `sessions` that are sources of the owner (a source's row under its owner,
    * `ch.srcby`, by its key), and the sources that carry one of `producers` (`ch.producer`, under the id's
    * prefix), at most `most` of them in the order of their ids. Shared sources carrying an id are considered only
    * if none of the reader's sources carry it, before counting or cutting the scope.
    * None: nothing to ask. */
  def resolved(access: OwnerAccess.Relation, sessions: List[UUID], producers: List[String], facts: Boolean, most: Int, bound: Option[FiniteDuration]): Option[(SnapshotQuery, Record => (Vector[UUID], Facts))] = {
    val owner = access.reader
    val heads = Option.when(sessions.nonEmpty)(if (access.shared) access.table("heads", SrcBy) else SnapshotTable.under("heads", SrcBy.name, sessions.map(id => SrcByRow.kind.key(owner, id))))
    val carrying = Option.when(producers.nonEmpty)(if (access.shared) access.table("producers", Producer) else SnapshotTable.under("producers", Producer.name, producers.map(id => ProducerRow.prefix(owner, id))))
    val pub = Option.when(facts)(access.table("pub", Pub))
    val readable = access.admission("key", indexed = false)
    val named = heads.map(_ => s"SELECT $Source AS source FROM heads WHERE $readable" +
      (if (access.shared) s" AND has({session_ids:Array(String)}, $Source)" else "")).toList ++ carrying.map { _ =>
      if (!access.shared) s"SELECT $Source AS source FROM producers"
      else {
        val mine = s"${access.encoded("key")} = {reader_key:String}"
        s"SELECT source FROM (SELECT $Source AS source, $mine AS mine, max($mine) OVER (PARTITION BY s1) AS shadowed " +
          s"FROM producers WHERE $readable AND has({producer_ids:Array(String)}, splitByChar('/', key)[2])) WHERE mine OR NOT shadowed"
      }
    }
    val ids = if (named.isEmpty) "emptyArrayString()" else s"(SELECT groupArray(source) FROM (SELECT DISTINCT source FROM (${named.mkString(" UNION ALL ")}) ORDER BY source ASC LIMIT {most:UInt64}))"
    val asked = if (facts) s"(SELECT (groupUniqArray(s2), countIf($Stale)) FROM pub WHERE ${access.admission("key", indexed = true)})" else "(emptyArrayString(), toUInt64(0))"
    val parameters = access.parameters ++ Option.when(named.nonEmpty)("most" -> Parameter.Whole(most.toLong)) ++
      Option.when(access.shared && sessions.nonEmpty)("session_ids" -> plain(sessions.map(_.toString))) ++
      Option.when(access.shared && producers.nonEmpty)("producer_ids" -> plain(producers.map(ProducerRow.digest)))
    Option.when(named.nonEmpty || facts)((SnapshotQuery(s"SELECT * FROM (WITH $ids AS named, $asked AS facts SELECT named AS ids, facts.1 AS profiles, toUInt64(facts.2) AS stale)",
      List(heads, carrying, pub).flatten ++ access.tables(indexed = facts), parameters, bound),
      record => (record.texts("ids").map(Stored.id(SrcBy, _)), Facts(record.texts("profiles"), record.whole("stale")))))
  }


  /** The published generation's own tags of `owner`'s sources whose fold begins with `prefix`, a folded text: the
    * `limit` first that are 1 to `bytes` bytes long, by their folds and then by themselves, and whether another was
    * left out for its size; with the [[Facts]] of the owner's corpus. What the expression hints offer beside a
    * head's own tags (`ExpressionHintStore`). */
  def generated(access: OwnerAccess.Relation, prefix: String, bytes: Int, limit: Int, bound: Option[FiniteDuration]): (SnapshotQuery, Record => (Vector[String], Boolean, Facts)) = {
    val text = s"""SELECT * FROM (WITH
      |(SELECT groupArray((tag, fold)) FROM (SELECT DISTINCT z.1 AS tag, z.2 AS fold FROM (
      |  SELECT arrayJoin(arrayZip(arraySlice(a1, 1, n1), arraySlice(a2, 1, n1))) AS z FROM tags WHERE ${access.admission("key", indexed = true)}) WHERE startsWith(z.2, {prefix:String}))) AS found,
      |(SELECT (groupUniqArray(s2), countIf($Stale)) FROM pub WHERE ${access.admission("key", indexed = true)}) AS facts,
      |arrayFilter(t -> length(t.1) >= 1 AND length(t.1) <= {bytes:UInt64}, found) AS fitting
      |SELECT arrayMap(t -> t.1, arraySlice(arraySort(t -> (t.2, t.1), fitting), 1, {limit:UInt64})) AS tag_values, toUInt8(length(fitting) < length(found)) AS omitted, facts.1 AS profiles, toUInt64(facts.2) AS stale)""".stripMargin
    (SnapshotQuery(text,
      List(access.table("tags", PubTag), access.table("pub", Pub)) ++ access.tables(indexed = true),
      access.parameters ++ List("prefix" -> Parameter.Text(prefix), "bytes" -> Parameter.Whole(bytes.toLong), "limit" -> Parameter.Whole(limit.toLong)), bound),
      record => (record.texts("tag_values"), record.whole("omitted") == 1L, Facts(record.texts("profiles"), record.whole("stale"))))
  }
}

/** [[SearchIndex]] of the storage on ClickHouse (the design's slice A4b, first part).
  *
  * '''One state.''' A read is one unit that only reads, and as every read that can return indexed content it ends
  * with a second unit that reads the indexing epoch again. In order: the reader's row and the indexing epoch (one
  * statement of the engine's); under a scope, the scope's sessions ([[SearchStatements.resolved]]), refused beyond
  * `SessionScopePolicy.maximumSessions` and never cut; the statement that ranks, counts or lists; for a search, the
  * rows of the page's sources (each hit's view), the charge of the hits' rows from stored costs, and then the
  * revisions' rows and the chunks.
  *
  * '''The corpus''' is the published sources of every owner whose sessions the enabled reader may read and whose
  * indexing is on. A reader without memberships uses its own prefix; shared reads use the membership relation
  * in the same statements, without limiting how many owners it can read.
  *
  * '''What this backend defines''' (owner decision Q254): the lexical language `words` ([[SearchWords]]), evaluated
  * by the server over the stored words of each piece (the text index for the match, the stored words for the score);
  * the scores of [[SearchStatements.ranked]]; and a semantic leg that is exact, an ordered scan of the vectors of
  * the corpus's runs, under a scope too, so that no read fails for a leg that came short.
  *
  * '''Bounds.''' Every statement of the storage's own in an admitted read is ended after
  * `StorageLimits.admittedStatement` and the read fails `DeadlineExceeded`; the reads by key (the reader's row, the
  * rows of the page's sources, the revisions) are the engine's statements, under the engine's bound, and fail
  * `Unavailable`. The ranking evaluates on the server; what reaches the process is a page: at most 100
  * hits, 300 facet values, 100 tags, or the 1,001 ids of a scope. */
private[clickhouse] trait SearchPorts extends SearchIndex with StorageUnits {
  import ChronicleKinds.*
  import SearchStatements.{Corpus, Facts, Found}
  protected def deployment: Config
  protected def storageLimits: StorageLimits
  /** A read of indexed content: `work` in one unit, which answers with the indexing epoch of its state, and then the
    * port's last step, the epoch read again. */
  private[clickhouse] def indexed[A](work: ReadView => (A, Long)): A

  private def statementBound(budget: ReadBudget): Option[FiniteDuration] = budget match { case ReadBudget.Unrestricted => None; case _ => Some(storageLimits.admittedStatement) }
  private def space: String = EmbeddingSpaceDescriptor.from(deployment.embedding).id
  private val readablePolicies = IndexPolicy.values.map(_.toString).toSet
  private def one[A](rows: Vector[A]): A = rows match { case Vector(row) => row; case _ => throw DomainError("projection", "search projection missing") }

  /** The reader as a read finds it in its first statement: whether it is an enabled user, the indexing epoch of the
    * unit's state and, for a semantic leg (`leg`), its target profile and whether it has a source. */
  private final case class Reader(enabled: Boolean, epoch: Long, target: Option[String], sources: Boolean, access: OwnerAccess.Relation,
      profiles: Map[String, StoredProfile], embedding: Option[ponygirls.clickhouse.Row]) {
    def reads: Boolean = enabled && (access.own.allowed || access.shared)
  }
  private def reader(view: ReadView, id: String, leg: Boolean): Reader = if (!Keys.fits(id))
    Reader(false, Epochs.indexing(view), None, false, OwnerAccess.Relation(id, false, OwnerAccess.indexing(None, indexingPolicy), indexingPolicy), Map.empty, None)
  else {
    val found = Reads.all(view, Vector(User.name -> User.key(id), Epoch.name -> IndexingKey, OwnerAccess.preference(id)) ++ (if (leg) Vector(Target.name -> Target.key(id), Space.name -> Space.key(space)) else Vector.empty),
      Vector(OwnerAccess.firstGroups(id)) ++ (if (leg) Vector(SrcBy.page(id)(None, 1), Registry.page) else Vector.empty))
    val access = OwnerAccess.Relation(id, found.ranges(0).nonEmpty, OwnerAccess.indexing(found.rows(2), indexingPolicy), indexingPolicy)
    val enabled = found.rows(0).map(UserRow.value).exists(_.enabled)
    val profiles = if (enabled && leg) Registry.read(view, found.ranges(2)).profiles.iterator
      .filter(profile => readablePolicies(profile.policy)).map(profile => profile.profile -> profile).toMap else Map.empty
    Reader(enabled, found.rows(1).map(EpochRow.value).getOrElse(Epochs.indexing(view)),
      if (leg) found.rows(3).map(TargetRow.value(_)._2.profile) else None, leg && found.ranges(1).nonEmpty, access, profiles, found.rows.lift(4).flatten)
  }
  private def refusal(check: => Unit): Option[DomainError] = try { check; None } catch { case refused: DomainError => Some(refused) }
  /** Every eligible shared owner with a source has a registered target, even outside the requested scope. */
  private def sharedTargets(view: ReadView, access: OwnerAccess.Relation, bound: Option[FiniteDuration]): Unit = if (access.shared) {
    val owner = access.encoded("key")
    val query = SnapshotQuery(s"SELECT toUInt8(count() > 0) AS unknown FROM heads WHERE $owner != {reader_key:String} AND ${access.admission("key", indexed = true)} " +
      s"AND $owner NOT IN (SELECT key FROM targets WHERE replaceAll(replaceAll(s1, '%', '%25'), '/', '%2F') IN " +
      "(SELECT key FROM profiles WHERE has({policies:Array(String)}, JSONExtractString(body, 'policy'))))",
      List(access.table("heads", SrcBy), SnapshotTable("targets", Target.name, ""), SnapshotTable("profiles", Profile.name, "")) ++ access.tables(indexed = true),
      access.parameters :+ ("policies" -> SearchStatements.plain(readablePolicies.toVector.sorted)), bound)
    Check(one(view.select(query)(_.whole("unknown"))) == 0L, "unavailable", "visible publications or owner targets have an unknown or incompatible embedding profile")
  }
  private def legCorpus(of: Reader, facts: Facts): Unit = if (of.reads) {
    // A worker catalog may no longer execute a retained profile on the configured space. That does not make
    // its published vectors incompatible with this query.
    def compatible(profile: String): Boolean = of.profiles.get(profile).exists(_.space == space)
    Check((!of.access.own.allowed || !of.sources || of.target.exists(compatible)) && facts.profiles.forall(compatible), "unavailable", "visible publications or owner targets have an unknown or incompatible embedding profile")
  }
  private def current(facts: Facts): Unit = Check(facts.stale == 0L, "unavailable", "a visible publication is not in the current passage format")
  /** The sessions of a scope, bounded: None for no scope. `facts`: what the read asks of the whole corpus is read by
    * the same statement and given to `check` before the scope is bounded, as the port orders a read's refusals. */
  private def scoped(view: ReadView, access: OwnerAccess.Relation, scope: SessionScope, facts: Boolean, bound: Option[FiniteDuration])(check: Facts => Unit): Option[Vector[UUID]] = {
    val asked = SearchStatements.resolved(access, scope.sessionIds.distinct, scope.producerSessionIds.distinct, facts, SessionScopePolicy.resolutionRows, bound)
    val (named, found) = asked.fold((Vector.empty[UUID], Facts(Vector.empty, 0L)))((query, decode) => one(view.select(query)(decode)))
    if (facts) check(found)
    Option.when(!scope.isEmpty) { SessionScopePolicy.bounded(named.size); named }
  }

  def search(reader: String, q: SearchQuery, scope: SessionScope, vector: Option[List[Double]], readBudget: ReadBudget): SearchResult = {
    SearchPolicy.validateQuery(q, false)
    val leg = q.mode != SearchMode.Lexical
    val bound = statementBound(readBudget)
    indexed { view =>
      val of = this.reader(view, reader, leg)
      if (leg) {
        Check(of.enabled, "unauthorized", "owner disabled")
        if (of.access.own.allowed) Check(of.target.exists(of.profiles.contains), "unavailable", "index profile has no verified descriptor")
        val descriptor = of.embedding.getOrElse(throw DomainError("unavailable", "configured embedding space descriptor is unavailable"))
        IndexProfiles.verifiedSpace(space, Wire.parse(descriptor.body))
        sharedTargets(view, of.access, bound)
      }
      // As the two other stores: a malformed scope, then a malformed filter, is refused before the scope is resolved
      // and bounded, and after what a semantic leg refuses of the reader and of the corpus as a whole.
      val malformed = refusal { SessionScopePolicy.validate(scope); SearchPolicy.validate(q.filter) }
      val wanted = if (leg) refusal { SearchPolicy.vector(vector.getOrElse(throw DomainError("unavailable", "query embedding unavailable")), deployment); () } else None
      def refused(): Unit = malformed.foreach(throw _)
      val within: Option[Vector[UUID]] =
        // A reader without a corpus: an enabled one whose indexing is off still reads its sessions, so its scope
        // is resolved and bounded as the port bounds it (by the sessions a reader may read), and names nothing of a
        // corpus; one that is no enabled user names nothing.
        if (!of.reads) { refused(); if (of.enabled) scoped(view, of.access, scope, facts = false, bound)(_ => ()).map(_ => Vector.empty[UUID]) else Option.when(!scope.isEmpty)(Vector.empty[UUID]) }
        else if (!leg) { refused(); scoped(view, of.access, scope, facts = false, bound)(_ => ()) }
        // What a semantic leg refuses of the corpus as a whole comes before a malformed scope or filter, the scope's
        // bound and the vector's refusal: where one of those is due, the corpus is asked first; else the statement
        // that ranks answers it.
        else scoped(view, of.access, if (malformed.isEmpty) scope else SessionScope.none, malformed.nonEmpty || wanted.nonEmpty || !scope.isEmpty, bound) { facts => legCorpus(of, facts); refused() }
      wanted.foreach(throw _)
      val page = if (!of.reads) SearchStatements.Page(0, Vector.empty, Facts(Vector.empty, 0L)) else {
        val corpus = Corpus(of.access, q.filter, within)
        val (query, decode) = if (!leg) SearchStatements.lexical(corpus, q.query, q.offset, q.limit, bound)
          else SearchStatements.ranked(corpus, ChronicleTables.vectors(SearchPolicy.dimensions(deployment)).name, vector.get, q.mode == SearchMode.Hybrid, q.query, SearchPolicy.candidatesPerLeg, q.offset, q.limit, bound)
        val found = one(view.select(query)(decode))
        if (leg) legCorpus(of, found.facts)
        found
      }
      answer(view, of.access, page, leg, q.mode, readBudget, bound) -> of.epoch
    }
  }
  /** The port's charges in their order, and the hits: the references; each hit's view, charged and then refused as
    * a session read refuses a view it is given; the hits' rows, from the stored costs; then the rows themselves. */
  private def answer(view: ReadView, access: OwnerAccess.Relation, page: SearchStatements.Page, leg: Boolean, mode: SearchMode, budget: ReadBudget, bound: Option[FiniteDuration]): SearchResult = {
    def reference(hit: Option[Found]): Long = JsonUtf8Size(Json.obj("total" -> Json.fromInt(page.total), "id" -> hit.fold(Json.Null)(of => Json.fromString(of.piece.toString)),
      "generation" -> hit.fold(Json.Null)(of => Json.fromString(of.generation.toString)), "session_id" -> hit.fold(Json.Null)(of => Json.fromString(of.source.toString)),
      "revision" -> hit.fold(Json.Null)(of => Json.fromInt(of.revision)), "score" -> hit.fold(Json.Null)(of => Json.fromDoubleOrNull(of.score))))
    budget.admit(if (page.hits.isEmpty) reference(None) else page.hits.iterator.map(hit => reference(Some(hit))).foldLeft(0L)(Math.addExact))
    val sources = if (page.hits.isEmpty) Vector.empty else Reads.all(view, page.hits.map(hit => Src.name -> Src.key(hit.source))).rows.map(_.map(SrcRow.value))
    val memberships = if (access.shared && page.hits.nonEmpty) view.range(OwnerAccess.firstGroups(access.reader)) else Vector.empty
    val viewed = page.hits.zip(sources).map { (hit, row) =>
      val source = row.filter(stored => !stored.tombstone && OwnerAccess.canRead(view, access.reader, stored.owner, memberships) && stored.published.exists(of => of.generation == hit.generation && of.revision == hit.revision))
        .getOrElse(throw DomainError("projection", "search session projection missing"))
      budget.admit(Reads.viewCharge(source, allowed = true))
      Check(!hit.retired, "indexed-view-retired", "indexed content view was retired by an explicit rebuild")
      Check(hit.current, "unavailable", "indexed content view is not in the current passage format")
      hit -> source
    }
    // A piece's row `{"id","value"}` costs what its stored row `{"value"}` costs and the member `id`.
    def identified(piece: UUID): Long = ReadBudget.bytes(Json.obj("id" -> Json.fromString(piece.toString), "value" -> Json.Null)) - ReadBudget.bytes(Json.obj("value" -> Json.Null))
    budget.admit(viewed.iterator.map((hit, source) => Math.addExact(RevRow.description(hit.described, source.owner, source.head, Some(hit.revision)), Math.addExact(hit.cost, identified(hit.piece))))
      .foldLeft(0L)(Math.addExact))
    val hits = if (viewed.isEmpty) Nil else {
      val revisions = Reads.all(view, viewed.map((hit, _) => Rev.name -> RevRow.key(hit.source, hit.revision))).rows
      val chunks = view.select(SearchStatements.chunks(access, viewed, bound))(record => (record.text("source"), record.whole("ordinal")) -> record.text("value")).toMap
      viewed.zip(revisions).toList.map { case ((hit, source), revision) =>
        val stored = revision.map(RevRow.value).getOrElse(throw DomainError("projection", "search session projection missing"))
        val chunk = Wire.decode(Chunk.codecJson, Wire.parse(chunks.getOrElse((hit.source.toString, hit.ordinal), throw DomainError("projection", "search chunk projection missing")))).copy(score = hit.score)
        SearchHit(Reads.info(source, ContentView(hit.revision, Some(hit.generation)), stored, allowed = true), List(chunk), hit.score)
      }
    }
    SearchResult(hits, page.total, if (leg) SearchCountScope.CandidateWindow else SearchCountScope.ExactMatches, Option.when(leg)(SearchPolicy.rankingLimit(mode)))
  }

  def facets(reader: String, f: SearchFilter, scope: SessionScope, readBudget: ReadBudget): FacetsResult = {
    val bound = statementBound(readBudget)
    indexed { view =>
      val of = this.reader(view, reader, leg = false)
      val malformed = refusal { SessionScopePolicy.validate(scope); SearchPolicy.validate(f) }
      val fields = if (!of.reads) {
        malformed.foreach(throw _)
        // No corpus: the scope of an enabled reader is bounded all the same (`search`).
        if (of.enabled) scoped(view, of.access, scope, facts = false, bound)(_ => ())
        Vector.fill(SearchPolicy.facetFields)(List.empty[Facet])
      } else {
        // The corpus's refusal comes before the scope's and the filter's: where one of those is malformed, or a
        // scope is to be resolved, it is asked first; else the statement that counts answers it.
        val within = scoped(view, of.access, if (malformed.isEmpty) scope else SessionScope.none, malformed.nonEmpty || !scope.isEmpty, bound) { facts => current(facts); malformed.foreach(throw _) }
        val (query, decode) = SearchStatements.facets(Corpus(of.access, f, within), SearchPolicy.facetValuesPerField, bound)
        val (found, facts) = one(view.select(query)(decode))
        current(facts)
        found.map(_.sorted(using SearchPolicy.facetOrder))
      }
      readBudget.admit(fields.zipWithIndex.iterator.flatMap((values, kind) => values.zipWithIndex.map((facet, index) =>
        ReadBudget.bytes(Json.obj("kind" -> Json.fromInt(kind), "ordinal" -> Json.fromInt(index + 1), "value" -> Json.fromString(facet.value), "n" -> Json.fromInt(facet.count))))).foldLeft(0L)(Math.addExact))
      FacetsResult(fields(0), fields(1), fields(2)) -> of.epoch
    }
  }

  def tags(reader: String, q: TagSearchQuery, readBudget: ReadBudget): List[Facet] = {
    TagSearchPolicy.validate(q); SearchPolicy.validate(q.filter); SessionScopePolicy.validate(q.scope)
    val bound = statementBound(readBudget)
    indexed { view =>
      val of = this.reader(view, reader, leg = false)
      val page = if (!of.reads) { if (of.enabled) scoped(view, of.access, q.scope, facts = false, bound)(_ => ()); Nil } else {
        val within = scoped(view, of.access, q.scope, !q.scope.isEmpty, bound)(current)
        val (query, decode) = SearchStatements.tags(Corpus(of.access, q.filter, within), TextFold.fold(q.query), q.afterTag, q.limit, bound)
        val (found, facts) = one(view.select(query)(decode))
        current(facts)
        found.sortBy(_.value)(using TagSearchPolicy.order)
      }
      readBudget.admit(page.iterator.map(facet => ReadBudget.bytes(Json.obj("value" -> Json.fromString(facet.value), "n" -> Json.fromInt(facet.count)))).foldLeft(0L)(Math.addExact))
      page -> of.epoch
    }
  }
}
