package ponygirls.retrieval.clickhouse

import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.clickhouse.{Columns, Parameter, Record, Row, SnapshotQuery, SnapshotTable, StagedTable}
import ponygirls.retrieval.{CandidatePolicy, IdPrefixes}
import scala.concurrent.duration.FiniteDuration

/** The scope of a query as the statements take it: the terms of its principals and filters ([[SourceRow.principal]],
  * [[SourceRow.attribute]]) and its time ([[Moment.code]]). */
private[clickhouse] final case class Scope(principals: Vector[String], filters: Vector[String], includeArchived: Boolean, now: String)

/** A found chunk as a statement returns it: the source (base64url form of its id), the chunk, its score, and the body
  * of the row a hit takes its names from (the source's for a query by words, the publication's otherwise). */
private[clickhouse] final case class Found(source: String, ordinal: Int, score: Double, named: String, chunkId: String, text: String, provenance: String)
private[clickhouse] final case class FoundPage(total: Long, pending: Long, hits: Vector[Found])

/** What a claim's statement found in the queue: the least key of the rows it read (empty: it read none), the key of
  * the row of the first source by id whose job is due (empty: none is), and the fence of that source's owners'
  * preferences now. */
private[clickhouse] final case class QueueHead(oldest: String, first: String, policy: Long)

/** The owners' preferences as one statement found them: how many of the owners have a row, how many of those rows
  * refuse and how many allow by themselves, and the sum of the rows' epochs. */
private[clickhouse] final case class PreferenceState(refusing: Long, allowing: Long, epoch: Long)

/** The index's own statements at a unit's snapshot (the engine's `select`). Each is one `SELECT` whose answer is one row
  * whatever it finds, or at most one row for a claim.
  *
  * How they are written. A table of the unit's state costs a read of every version of its kind in the namespace, and
  * the server evaluates a common table expression again at each place that names it. So each table is read once, in a
  * scalar subquery whose answer (arrays of the rows in scope) the rest of the statement uses as a constant. Staged
  * rows are read only through `(source, stage) IN (...)` over the stages those rows name (invariant I5 of the design),
  * which is a condition on the staged tables' primary key.
  *
  * What travels as a parameter is text the server's array form need not escape: terms and owner keys are digests,
  * sources and stages are base64url text and ids of the engine, words are letters and digits.
  */
private[clickhouse] final class RetrievalStatements(namespace: String, profile: Option[String], vectors: Option[StagedTable], window: Int, preferences: Option[PreferenceRows]) {
  /** The beginning of every key of this namespace. */
  val prefix: String = namespace + "/"
  private val jobs = SnapshotTable("jobs", Names.Job, prefix)
  private val preferenceTable = preferences.map(rows => SnapshotTable("preferences", rows.kind, rows.prefix))
  private val controlled = preferences.nonEmpty

  /** The key of a source's rows. */
  def key(source: String): String = prefix + source
  /** The greatest text below `key` that no key of a source lies between: the key with its last character replaced by
    * the character before it, then `~`. A key of a source is the namespace's beginning, which ends in `/`, and the
    * source in base64url form, which is letters, digits, `-` and `_`: all of them are below `~`, and a text between
    * the result and `key` would begin as the result does and go on after its `~`. For a range of keys that begins at
    * `key` itself, where a range of the engine begins after a key. */
  def before(key: String): String = key.substring(0, key.length - 1) + (key.last - 1).toChar + "~"
  /** The source of a key of this namespace. */
  def source(key: String): String = key.substring(prefix.length)

  /** The beginning that the keys of every source under an id prefix share: the namespace's beginning and the
    * characters of the prefix's base64url form that every longer id keeps. Those are all of them where the prefix's
    * UTF-8 bytes are a multiple of three, and all but the last otherwise: that one also holds bits of an id's next
    * byte. The key of every source under the prefix begins so; where a character was left off, so do the keys of the
    * ids that differ from the prefix only in the last two bits of its last byte (one byte beyond a multiple of three)
    * or in the last four (two bytes beyond). */
  def under(idPrefix: String): String = {
    val encoded = Names.base64(idPrefix)
    prefix + (if (idPrefix.getBytes(UTF_8).length % 3 == 0) encoded else encoded.dropRight(1))
  }
  /** The beginnings of keys that a query's statement declares its tables under, for a query that gives id prefixes
    * (`RetrievalQuery.under`): one for each prefix ([[under]]), without those that another one holds, so that no key
    * begins with two of them. None, which is the whole namespace, for a query without prefixes and for one whose
    * prefixes do not fit its statement: more than [[RetrievalStatements.MaxPrefixTerms]] terms over the `kinds` of rows
    * the statement reads under them, or more than [[RetrievalStatements.MaxPrefixBytes]] as they travel. The namespace
    * is always a right answer to a hint, and costs what the namespace holds. */
  def beginnings(under: Option[IdPrefixes], kinds: Int): Vector[String] = under.fold(Vector.empty[String]) { prefixes =>
    val sorted = prefixes.values.toVector.map(this.under).distinct.sorted
    // In this order a beginning that another one holds follows it, with nothing but such beginnings between the two.
    val apart = sorted.foldLeft(Vector.empty[String])((kept, next) => if (kept.lastOption.exists(next.startsWith)) kept else kept :+ next)
    val terms = apart.size.toLong * kinds
    val bytes = apart.iterator.map(RetrievalStatements.travelling).sum * kinds
    if (terms > RetrievalStatements.MaxPrefixTerms || bytes > RetrievalStatements.MaxPrefixBytes) Vector.empty else apart
  }
  /** The tables a statement declares for the rows of `kind`, and what its text reads them as. Without `beginnings`:
    * the table `name` under the namespace's beginning. With them: tables under the beginnings, at most
    * `SnapshotTable.MaxPrefixes` each; one table has the name `name`, and several are `name_0`, `name_1` and so on,
    * read as their union, in which no row occurs twice because no key begins with two of the beginnings. */
  private def declared(name: String, kind: String, beginnings: Vector[String]): (List[SnapshotTable], String) =
    if (beginnings.isEmpty) (List(SnapshotTable(name, kind, prefix)), name)
    else beginnings.grouped(SnapshotTable.MaxPrefixes).toList match {
      case List(all) => (List(SnapshotTable.under(name, kind, all.toList)), name)
      case several =>
        val tables = several.zipWithIndex.map((group, index) => SnapshotTable.under(s"${name}_$index", kind, group.toList))
        (tables, tables.map(table => s"SELECT * FROM ${table.name}").mkString("(", " UNION ALL ", ")"))
    }

  private def array(values: Iterable[String], plain: Boolean): Parameter = {
    values.foreach(value => require(if (plain) value.matches(Names.Plain) else !value.exists(char => char == '\'' || char == '\\' || char.isControl), "a value of an array parameter needs no escape"))
    Parameter.Text(values.map("'" + _ + "'").mkString("[", ",", "]"))
  }
  /** Where the rest of a key begins after `beginning`, for the server's `substring`, which counts bytes from 1. */
  private def after(beginning: String): Parameter = Parameter.Whole(beginning.getBytes(UTF_8).length + 1L)
  private def common: List[(String, Parameter)] = List("namespace" -> Parameter.Text(namespace), "skip" -> after(prefix)) ++
    preferences.map(rows => "preference_skip" -> after(rows.prefix))
  private def scoped(scope: Scope): List[(String, Parameter)] = List("archived" -> Parameter.Whole(if (scope.includeArchived) 1L else 0L), "now" -> Parameter.Text(scope.now),
    "principals" -> array(scope.principals, plain = true), "filters" -> array(scope.filters, plain = true))

  private val Id = "substring(key, {skip:UInt64})"
  /** A source is in the query's scope: eligible, not archived unless the query includes archived sources, not expired at
    * the query's time, with a principal of the query in its audience and an attribute equal to each filter. */
  private val InScope = s"bitAnd(n1, ${SourceRow.Eligible}) = ${SourceRow.Eligible} AND ({archived:UInt8} = 1 OR bitAnd(n1, ${SourceRow.Archived}) = 0) AND (s2 = '' OR s2 > {now:String}) " +
    "AND hasAny(a1, {principals:Array(String)}) AND hasAll(a1, {filters:Array(String)})"
  private val IsParked = s"bitAnd(n1, ${SourceRow.ParkedHead}) = ${SourceRow.ParkedHead}"

  /** The owners whose rows decide against the service's default: those that refuse where it allows, those that allow
    * where it refuses. An owner without a row, or whose row leaves the choice open, gets the default. */
  private val marked: List[String] = preferences.toList.map(rows =>
    s"(SELECT groupArray(owner) FROM (SELECT substring(key, {preference_skip:UInt64}) AS owner, (${rows.enabled}) AS setting FROM preferences) " +
      s"WHERE setting = ${if (rows.defaultEnabled) 0 else 1}) AS marked")
  /** Each of `owners` allows indexing, and there is one: a source without owners is not allowed. */
  private def allowed(rows: PreferenceRows, owners: String): String =
    if (rows.defaultEnabled) s"(notEmpty($owners) AND NOT hasAny($owners, marked))" else s"(notEmpty($owners) AND hasAll(marked, $owners))"
  private def allowedOr(owners: String, otherwise: String): String = preferences.fold(otherwise)(allowed(_, owners))
  /** The score of a chunk by words: how many of its words are words of the text. */
  private val Hit = "arrayCount(word -> has({words:Array(String)}, word), splitByChar(' ', words))"
  /** A chunk of the indexed table holds every one of `needles`, through the text index. The server's `hasAllTokens` is
    * documented to take at most [[RetrievalStatements.WordsPerCall]] words in one call, so a text of more words is a
    * conjunction of calls of at most that many each: the same condition, whatever the server's bound is. */
  private def holdsAll(needles: Vector[String]): String =
    needles.grouped(RetrievalStatements.WordsPerCall).toVector.indices.map(group => s"hasAllTokens(words, {words_$group:Array(String)})").mkString(" AND ")
  /** The words of a text as the statements take them: all of them for the score and for a scan (`has`, `hasAll`: no
    * bound), and in groups for [[holdsAll]]. */
  private def wordParameters(needles: Vector[String]): List[(String, Parameter)] =
    ("words" -> array(needles, plain = false)) :: needles.grouped(RetrievalStatements.WordsPerCall).zipWithIndex.map((group, index) => s"words_$index" -> array(group, plain = false)).toList

  /** The one row of a statement whose answer is one row whatever it finds. */
  def answer[A](rows: Vector[A]): A = rows match {
    case Vector(row) => row
    case _ => throw new IllegalStateException("retrieval invariant: a statement of one row answered otherwise")
  }
  private def aligned(sizes: Int*): Unit = if (sizes.distinct.size > 1) throw new IllegalStateException("retrieval invariant: columns of one answer differ in length")

  /** The page of a query, read from a row of the page's columns and the columns of its chunks. */
  private def page(record: Record, total: Long, pending: Long): FoundPage = {
    val found = record.texts("sources")
    val (ordinals, scores, named) = (record.wholes("ordinals"), record.texts("scores"), record.texts("named"))
    val (chunkSources, chunkOrdinals, chunkIds, texts, provenances) = (record.texts("chunk_sources"), record.wholes("chunk_ordinals"), record.texts("chunk_ids"), record.texts("texts"), record.texts("provenances"))
    aligned(found.size, ordinals.size, scores.size, named.size)
    aligned(chunkSources.size, chunkOrdinals.size, chunkIds.size, texts.size, provenances.size)
    val chunks = chunkSources.indices.map(i => (chunkSources(i), chunkOrdinals(i)) -> i).toMap
    FoundPage(total, pending, found.indices.toVector.map { i =>
      val chunk = chunks.getOrElse((found(i), ordinals(i)), throw new IllegalStateException("retrieval invariant: a found chunk has no row"))
      Found(found(i), ordinals(i).toInt, scores(i).toDouble, named(i), chunkIds(chunk), texts(chunk), provenances(chunk))
    })
  }
  private val PageColumns = "found.1 AS chunk_sources, arrayMap(ordinal -> toUInt64(ordinal), found.2) AS chunk_ordinals, found.3 AS chunk_ids, found.4 AS texts, found.5 AS provenances"

  /** A query by words: the heads in scope with a chunk that holds every word of `words` (every chunk for None), each by
    * its best chunk (the most words of the text; among equals the first of the source), ordered by score, then source.
    * `total` counts every such source. In an account-controlled index only heads whose owners each allow, a parked one
    * by the chunks it was written with, which no index holds: they are matched by a scan. `under`: the beginnings of
    * keys the sources' rows are read under ([[beginnings]]); none for the namespace. */
  def lexical(scope: Scope, words: Option[Vector[String]], offset: Int, limit: Int, under: Vector[String] = Vector.empty): (SnapshotQuery, Record => FoundPage) = {
    val (sourceTables, fromSources) = declared("sources", Names.Source, under)
    // An index without account control does not know parked heads: it reads what was indexed before one.
    val stage = if (controlled) "s1" else s"if($IsParked, JSONExtractString(body, 'indexed'), s1)"
    val origin = if (controlled) s"toUInt8($IsParked)" else "toUInt8(0)"
    val hit = words.fold("toUInt64(0)")(_ => Hit)
    def stages(parked: Int): String = s"(SELECT z.1, z.2 FROM (SELECT arrayJoin(arrayZip(scoped.1, scoped.2, scoped.4)) AS z) WHERE z.3 = $parked)"
    def matching(table: StagedTable, parked: Int, holds: String): String =
      s"SELECT source, ordinal, $hit AS hit, toUInt8($parked) AS origin FROM ${table.name} WHERE namespace = {namespace:String} AND (source, stage) IN ${stages(parked)}" + words.fold("")(_ => s" AND $holds")
    def chunks(table: StagedTable, parked: Int): String =
      s"SELECT source, ordinal, chunk_id, body, provenance FROM ${table.name} WHERE namespace = {namespace:String} " +
        s"AND (source, ordinal) IN (SELECT z.1, z.3 FROM (SELECT arrayJoin(page) AS z) WHERE z.4 = $parked) AND (source, stage) IN ${stages(parked)}"
    val indexed = (matching(Names.Chunks, 0, words.fold("")(holdsAll)), chunks(Names.Chunks, 0))
    val parked = (matching(Names.Parked, 1, "hasAll(splitByChar(' ', words), {words:Array(String)})"), chunks(Names.Parked, 1))
    val read = if (controlled) List(indexed, parked) else List(indexed)
    val steps = marked ++ List(
      s"""(SELECT (groupArray(id), groupArray(stage), groupArray(head), groupArray(origin)) FROM (
         |  SELECT $Id AS id, $stage AS stage, body AS head, $origin AS origin FROM $fromSources WHERE $InScope AND ${allowedOr("a2", "1")})) AS scoped""".stripMargin,
      s"""(SELECT groupArray((source, best, first, parked)) FROM (
         |  SELECT source, max(hit) AS best, argMax(ordinal, (hit, -toInt64(ordinal))) AS first, any(origin) AS parked FROM (${read.map(_._1).mkString(" UNION ALL ")}) GROUP BY source)) AS matched""".stripMargin,
      "arraySlice(arraySort(m -> (-toInt64(m.2), m.1), matched), {offset:UInt64} + 1, {limit:UInt64}) AS page",
      s"(SELECT (groupArray(source), groupArray(ordinal), groupArray(chunk_id), groupArray(body), groupArray(provenance)) FROM (${read.map(_._2).mkString(" UNION ALL ")})) AS found")
    val text = s"""SELECT * FROM (WITH ${steps.mkString(",\n")}
      |SELECT toUInt64(length(matched)) AS total, arrayMap(m -> m.1, page) AS sources, arrayMap(m -> toUInt64(m.3), page) AS ordinals, arrayMap(m -> toString(m.2), page) AS scores,
      |  arrayMap(m -> transform(m.1, scoped.1, scoped.3, ''), page) AS named, $PageColumns)""".stripMargin
    val parameters = common ++ scoped(scope) ++ words.toList.flatMap(wordParameters) ++
      List("offset" -> Parameter.Whole(offset.toLong), "limit" -> Parameter.Whole(limit.toLong))
    (SnapshotQuery(text, sourceTables ++ preferenceTable.toList, parameters), record => page(record, record.whole("total"), 0L))
  }

  /** A semantic or a hybrid query, over the publications under the index's profile of the sources in scope, in an
    * account-controlled index those whose own owners each allow. `words`: the words of a hybrid query's text.
    *
    * The semantic leg is an exact scan: the cosine distance of every vector the publications in scope name, each source
    * by its nearest chunk (among equals the first of the source), the nearest `window` sources. A semantic query scores
    * a source one minus that distance. A hybrid query adds the `window` chunks that match the text best and fuses both
    * ranks as `Fusion.rank` does: a candidate scores the reciprocal of its rank by distance plus, when it matches, the
    * reciprocal of its rank by words (each rank over every candidate, `CandidatePolicy.reciprocalRankConstant` added;
    * equal candidates in the order of their sources, then of their chunks), and a source is found by its best
    * candidate. `total` counts the sources among the candidates. `pending` counts the sources in scope whose head (in
    * an account-controlled index: whose owners each allow) has no such publication of its own version. `under`: the
    * beginnings of keys the sources' rows and the publications are read under ([[beginnings]]); none for the
    * namespace. */
  def ranked(scope: Scope, vector: List[Float], hybrid: Boolean, words: Vector[String], offset: Int, limit: Int, under: Vector[String] = Vector.empty): (SnapshotQuery, Record => FoundPage) = {
    val (sourceTables, fromSources) = declared("sources", Names.Source, under)
    val (publicationTables, fromPublications) = declared("publications", Names.Publication, under)
    val table = vectors.getOrElse(throw new IllegalStateException("retrieval invariant: a ranked query without a profile")).name
    val distance = "cosineDistance(arrayMap(x -> toFloat64(x), embedding), wanted)"
    val servedChunks = "(SELECT z.1, z.2 FROM (SELECT arrayJoin(arrayZip(scoped.1, scoped.3)) AS z))"
    val servedVectors = "(SELECT z.1, arrayJoin(z.2) FROM (SELECT arrayJoin(arrayZip(scoped.1, scoped.2)) AS z))"
    val candidates = "(SELECT z.1, z.2 FROM (SELECT arrayJoin(candidates) AS z))"
    val reciprocal = CandidatePolicy.reciprocalRankConstant
    val fused =
      if (!hybrid) List("arrayMap(m -> (m.1, m.3, 1 - m.2), nearest) AS ranked")
      // No word to match: every candidate is a nearest chunk, and its rank by distance is its place among them.
      else if (words.isEmpty) List("arraySort(m -> (m.2, m.1), nearest) AS ordered", s"arrayMap((m, rank) -> (m.1, m.3, 1 / ($reciprocal + rank)), ordered, arrayEnumerate(ordered)) AS ranked")
      else List(
        s"""(SELECT groupArray((source, ordinal)) FROM (
           |  SELECT source, ordinal, $Hit AS hit FROM ${Names.Chunks.name} WHERE namespace = {namespace:String} AND (source, stage) IN $servedChunks AND ${holdsAll(words)}
           |  ORDER BY hit DESC, source ASC, ordinal ASC LIMIT {window:UInt64})) AS matching""".stripMargin,
        "arrayDistinct(arrayConcat(arrayMap(m -> (m.1, m.3), nearest), matching)) AS candidates",
        s"""(SELECT groupArray((source, ordinal, lex)) FROM (
           |  SELECT source, ordinal, if(hasAll(splitByChar(' ', words), {words:Array(String)}), $Hit, 0) AS lex FROM ${Names.Chunks.name}
           |  WHERE namespace = {namespace:String} AND (source, ordinal) IN $candidates AND (source, stage) IN $servedChunks)) AS lexical""".stripMargin,
        s"""(SELECT groupArray((source, ordinal, d)) FROM (
           |  SELECT source, ordinal, $distance AS d FROM $table WHERE namespace = {namespace:String} AND (source, ordinal) IN $candidates AND (source, stage) IN $servedVectors)) AS distances""".stripMargin,
        s"""(SELECT groupArray((entity, chunk, score)) FROM (
           |  SELECT entity, chunk, if(lex > 0, 1 / ($reciprocal + lr), 0) + 1 / ($reciprocal + vr) AS score FROM (
           |    SELECT entity, chunk, lex, row_number() OVER (ORDER BY lex DESC, entity ASC, chunk ASC) AS lr, row_number() OVER (ORDER BY d ASC, entity ASC, chunk ASC) AS vr FROM (
           |      SELECT a.entity AS entity, a.chunk AS chunk, a.lex AS lex, b.d AS d
           |      FROM (SELECT l.1 AS entity, l.2 AS chunk, l.3 AS lex FROM (SELECT arrayJoin(lexical) AS l)) AS a
           |      INNER JOIN (SELECT v.1 AS entity, v.2 AS chunk, v.3 AS d FROM (SELECT arrayJoin(distances) AS v)) AS b ON a.entity = b.entity AND a.chunk = b.chunk))
           |  ORDER BY entity ASC, score DESC, chunk ASC LIMIT 1 BY entity)) AS ranked""".stripMargin)
    val steps = List("arrayMap(x -> toFloat64(x), {wanted:Array(Float32)}) AS wanted") ++ marked ++ List(
      s"""(SELECT (groupArrayIf(id, served), groupArrayIf(stages, served), groupArrayIf(chunks, served), groupArrayIf(publication, served), countIf(counted AND NOT (served AND current))) FROM (
         |  SELECT s.id AS id, p.stages AS stages, p.chunks AS chunks, p.publication AS publication, (p.present = 1 AND ${allowedOr("p.owners", "1")}) AS served,
         |    p.version = s.version AS current, ${allowedOr("s.owners", "1")} AS counted
         |  FROM (SELECT key, $Id AS id, JSONExtractString(body, 'version') AS version, a2 AS owners FROM $fromSources WHERE $InScope) AS s
         |  LEFT JOIN (SELECT key, 1 AS present, a1 AS stages, s1 AS chunks, body AS publication, JSONExtractString(body, 'version') AS version, a2 AS owners
         |    FROM $fromPublications WHERE s2 = {profile:String}) AS p ON p.key = s.key)) AS scoped""".stripMargin,
      s"""(SELECT groupArray((source, best, first)) FROM (
         |  SELECT source, min(d) AS best, argMin(ordinal, (d, ordinal)) AS first FROM (
         |    SELECT source, ordinal, $distance AS d FROM $table WHERE namespace = {namespace:String} AND (source, stage) IN $servedVectors)
         |  GROUP BY source ORDER BY best ASC, source ASC LIMIT {window:UInt64})) AS nearest""".stripMargin) ++ fused ++ List(
      "arraySlice(arraySort(m -> (-m.3, m.1), ranked), {offset:UInt64} + 1, {limit:UInt64}) AS page",
      s"""(SELECT (groupArray(source), groupArray(ordinal), groupArray(chunk_id), groupArray(body), groupArray(provenance)) FROM (
         |  SELECT source, ordinal, chunk_id, body, provenance FROM ${Names.Chunks.name} WHERE namespace = {namespace:String}
         |  AND (source, ordinal) IN (SELECT z.1, z.2 FROM (SELECT arrayJoin(page) AS z)) AND (source, stage) IN $servedChunks)) AS found""".stripMargin)
    // The join leaves a source without a publication its row, with the defaults of the publication's columns.
    val text = s"""SELECT * FROM (WITH ${steps.mkString(",\n")}
      |SELECT toUInt64(scoped.5) AS pending, toUInt64(length(ranked)) AS total, arrayMap(m -> m.1, page) AS sources, arrayMap(m -> toUInt64(m.2), page) AS ordinals,
      |  arrayMap(m -> toString(m.3), page) AS scores, arrayMap(m -> transform(m.1, scoped.1, scoped.4, ''), page) AS named, $PageColumns) SETTINGS join_use_nulls = 0""".stripMargin
    val needles = if (hybrid && words.nonEmpty) wordParameters(words) else Nil
    val parameters = common ++ scoped(scope) ++ needles ++ List(
      "profile" -> Parameter.Text(profile.getOrElse(throw new IllegalStateException("retrieval invariant: a ranked query without a profile"))),
      "wanted" -> Parameter.Text(vector.map(java.lang.Float.toString).mkString("[", ",", "]")), "window" -> Parameter.Whole(window.toLong),
      "offset" -> Parameter.Whole(offset.toLong), "limit" -> Parameter.Whole(limit.toLong))
    (SnapshotQuery(text, sourceTables ++ publicationTables ++ preferenceTable.toList, parameters), record => page(record, record.whole("total"), record.whole("pending")))
  }

  /** The state of the index for the models' readings (`MemoryRetrieval.indexState` states the numbers): of the
    * sources that are eligible, not expired at `now` and, in an account-controlled index, allowed by each owner,
    * whatever profile they were last projected for, how many there are, how many have a publication of their
    * head's version under the index's profile (in an account-controlled index one whose own owners each allow: what
    * [[ranked]] serves), and of the rest how many have the job of their head under the profile queued with an
    * attempt made, which is a job that a failed attempt returned. One row whatever the namespace holds.
    *
    * It reads the sources, the publications and the jobs of the namespace, each table once, and the accounts'
    * preferences in an account-controlled index: every version of those rows, as [[ranked]] reads the first two for
    * each query without id prefixes. `within`: the statement's own bound, after which the server ends it. */
  def state(now: String, within: Option[FiniteDuration]): (SnapshotQuery, Record => (Long, Long, Long)) = {
    val own = profile.getOrElse(throw new IllegalStateException("retrieval invariant: the state of an index without a profile"))
    // The joins leave a source without a publication, or without such a job, its row, with the defaults of their columns.
    // The inner columns have other names than the answer's: the server reads a name of the answer inside the same
    // SELECT as that column, which here would be an aggregate inside an aggregate.
    val text = s"""SELECT * FROM (${if (marked.isEmpty) "" else marked.mkString("WITH ", ",\n", "\n")}SELECT toUInt64(count()) AS sources, toUInt64(countIf(served)) AS embedded, toUInt64(countIf(NOT served AND returned)) AS failed FROM (
      |  SELECT (p.present = 1 AND p.version = s.version AND ${allowedOr("p.owners", "1")}) AS served, (j.present = 1 AND j.epoch = s.epoch) AS returned
      |  FROM (SELECT key, JSONExtractString(body, 'version') AS version, n2 AS epoch FROM sources
      |    WHERE bitAnd(n1, ${SourceRow.Eligible}) = ${SourceRow.Eligible} AND (s2 = '' OR s2 > {now:String}) AND ${allowedOr("a2", "1")}) AS s
      |  LEFT JOIN (SELECT key, 1 AS present, JSONExtractString(body, 'version') AS version, a2 AS owners FROM publications WHERE s2 = {profile:String}) AS p ON p.key = s.key
      |  LEFT JOIN (SELECT key, 1 AS present, n2 AS epoch FROM jobs WHERE s1 = {profile:String} AND s2 = '${JobState.Queued.code}' AND JSONExtractInt(body, 'attempts') > 0) AS j ON j.key = s.key)) SETTINGS join_use_nulls = 0""".stripMargin
    val parameters = preferences.map(rows => "preference_skip" -> after(rows.prefix)).toList ++ List("profile" -> Parameter.Text(own), "now" -> Parameter.Text(now))
    (SnapshotQuery(text, List(SnapshotTable("sources", Names.Source, prefix), SnapshotTable("publications", Names.Publication, prefix), jobs) ++ preferenceTable.toList, parameters, within),
      record => (record.whole("sources"), record.whole("embedded"), record.whole("failed")))
  }

  /** The beginning of the keys of the queue of `profile` in this namespace ([[Queue]]). */
  def queue(profile: String): String = prefix + profile + "/"
  /** The key of the row that a job of `profile` has in the queue: put by the unit of the head `at`, for `source` (the
    * base64url form of its id). */
  def queued(profile: String, at: Long, source: String): String = queue(profile) + Queue.digits(at) + "/" + source
  /** The head and the source of a key of the queue of the index's own profile. */
  def queuedAt(key: String): (Long, String) = {
    val digits = queue(own).length
    (Queue.head(key.substring(digits, digits + Queue.Digits)), key.substring(digits + Queue.Digits + 1))
  }
  private def own: String = profile.getOrElse(throw new IllegalStateException("retrieval invariant: a claim without a profile"))

  /** The queue of the index's profile from the rows of the head `floor` on, and in it the first source by id whose
    * job is due (`RetrievalUnit.claim`): queued with its retry not after `retry`, or running with its lease ended
    * before `stamp` or, in an account-controlled index, taken under another fence of the owners' preferences than
    * they have now; of a source that is not expired at `now` and, in an account-controlled index, is allowed by each
    * owner. A job has a row in the queue only while it is the unfinished job of the head of an eligible source that
    * targets the profile ([[DueRow]]), so the statement reads neither the jobs nor the sources of the namespace.
    *
    * One row whatever the queue holds: the least key read, the key of that first source's row, and the fence of its
    * owners' preferences. The order is that of the sources' ids in base64url form, which is the end of each key;
    * the digits before it take no part. */
  def due(now: String, retry: Long, stamp: Long, floor: Long): (SnapshotQuery, Record => QueueHead) = {
    val beginning = queue(own)
    val epochs = preferences.map(rows =>
      s"(SELECT (groupArray(owner), groupArray(toInt64(epoch))) FROM (SELECT substring(key, {preference_skip:UInt64}) AS owner, (${rows.epoch}) AS epoch FROM preferences)) AS epochs")
    val policy = if (controlled) "arraySum(owner -> transform(owner, epochs.1, epochs.2, toInt64(0)), a2)" else "toInt64(0)"
    val changed = if (controlled) " OR n2 != fence" else ""
    val steps = marked ++ epochs
    val text = s"""SELECT * FROM (${if (steps.isEmpty) "" else steps.mkString("WITH ", ",\n", "\n")}SELECT min(key) AS oldest, argMinIf(key, id, claimable) AS claimed, argMinIf(fence, id, claimable) AS policy FROM (
      |  SELECT key, substring(key, {id:UInt64}) AS id, $policy AS fence,
      |    ((s2 = '' OR s2 > {now:String}) AND ${allowedOr("a2", "1")}
      |      AND ((s1 = '${JobState.Queued.code}' AND n1 <= {retry:Int64}) OR (s1 = '${JobState.Running.code}' AND (n1 < {stamp:Int64}$changed)))) AS claimable
      |  FROM due))""".stripMargin
    val parameters = preferences.map(rows => "preference_skip" -> after(rows.prefix)).toList ++ List("id" -> Parameter.Whole(beginning.getBytes(UTF_8).length + Queue.Digits + 2L),
      "now" -> Parameter.Text(now), "retry" -> Parameter.Whole(retry), "stamp" -> Parameter.Whole(Math.multiplyExact(stamp, JobRow.MicrosPerMilli)))
    (SnapshotQuery(text, SnapshotTable.under("due", Names.Due, Queue.from(floor).map(beginning + _).toList) :: preferenceTable.toList, parameters),
      record => QueueHead(record.text("oldest"), record.text("claimed"), record.whole("policy")))
  }

  /** Whether the namespace holds an unfinished job of layout 1: one whose body does not say where its row of the
    * queue is ([[JobRow.QueueField]]). It reads every job of the namespace, once for an index that finds no layout's
    * row ([[RetrievalWrites.laidOut]]). */
  def unqueued: (SnapshotQuery, Record => Boolean) = (SnapshotQuery(
    s"SELECT toUInt64(count()) AS found FROM jobs WHERE s2 IN ('${JobState.Queued.code}', '${JobState.Running.code}') AND NOT JSONHas(body, '${JobRow.QueueField}')", List(jobs), Nil),
    record => record.whole("found") > 0L)

  /** Which of `owners` (their keys) have a row that refuses, and which a row that allows by itself: what
    * [[preferenceState]] counts, for owners of many sources in one statement. */
  def preferenceChoices(rows: PreferenceRows, owners: Vector[String]): (SnapshotQuery, Record => (Vector[String], Vector[String])) = {
    val text = s"""SELECT groupArrayIf(owner, setting = 0) AS refusing, groupArrayIf(owner, setting = 1) AS allowing FROM (
      |  SELECT substring(key, {preference_skip:UInt64}) AS owner, (${rows.enabled}) AS setting FROM preferences) WHERE has({owners:Array(String)}, owner)""".stripMargin
    (SnapshotQuery(text, List(SnapshotTable("preferences", rows.kind, rows.prefix)), List("preference_skip" -> after(rows.prefix), "owners" -> array(owners, plain = true))),
      record => (record.texts("refusing"), record.texts("allowing")))
  }

  /** What the preference rows say of `owners` (their keys). */
  def preferenceState(rows: PreferenceRows, owners: Vector[String]): (SnapshotQuery, Record => PreferenceState) = {
    val text = s"""SELECT toUInt64(countIf(setting = 0)) AS refusing, toUInt64(countIf(setting = 1)) AS allowing, toInt64(sum(toInt64(epoch))) AS epoch FROM (
      |  SELECT substring(key, {preference_skip:UInt64}) AS owner, (${rows.enabled}) AS setting, (${rows.epoch}) AS epoch FROM preferences) WHERE has({owners:Array(String)}, owner)""".stripMargin
    (SnapshotQuery(text, List(SnapshotTable("preferences", rows.kind, rows.prefix)), List("preference_skip" -> after(rows.prefix), "owners" -> array(owners, plain = true))),
      record => PreferenceState(record.whole("refusing"), record.whole("allowing"), record.whole("epoch")))
  }
}
private[clickhouse] object RetrievalStatements {
  /** The most words one call of the server's `hasAllTokens` is given: ClickHouse documents 64 as the function's bound.
    * The pinned server (26.10.4.207) took 400 in one call (observed), so nothing failed there; a server that enforces
    * the bound refuses the statement, and the port takes a text of up to `RetrievalUnit.MaxQueryLength` characters. */
  val WordsPerCall = 64
  /** The most terms on the beginnings of keys that the tables of one statement are declared with, all its tables
    * together. Each is a field of the statement's request, of which the server takes 1 000 with everything else the
    * request carries (the engine's bound on a request), and a term of the statement's text. A query by words reads the
    * sources' rows under its prefixes, so it takes as many as the port lets a query give (`IdPrefixes.Max`); a
    * semantic or hybrid query reads the publications under them as well, and takes half as many. With this bound the
    * largest statement of the index is a request of about 600 fields. */
  val MaxPrefixTerms = 512
  /** The most that the beginnings of one statement's tables travel in, all together, as the line of the request holds
    * them: what the server takes of one field (131 072 bytes), so that each of them fits one, and an eighth of what it
    * takes of a line. */
  val MaxPrefixBytes = 131072L
  /** The bytes a beginning of keys travels in: a letter, a digit, `-` and `_` are a byte each in a request's line, and
    * the `/` after the namespace is three. */
  def travelling(beginning: String): Long = beginning.iterator.map(char => if (char.isLetterOrDigit || char == '-' || char == '_') 1L else 3L).sum
}
