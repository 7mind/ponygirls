package ponygirls.retrieval.clickhouse

import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Columns, Parameter, Record, Row, SnapshotQuery, SnapshotTable, StagedTable}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexPlan, LexicalRule, Predicate}
import scala.concurrent.duration.FiniteDuration

/** A found chunk as a statement returns it: the source (base64url form of its id), the chunk, its score, and the body
  * of the row a hit takes its names from (the source's for a query by words, the publication's otherwise). */
private[clickhouse] final case class Found(source: String, ordinal: Int, tieOrdinal: Long, named: String, chunk: InputChunk, distance: Double, nearest: Boolean, credit: Option[Long]) {
  def candidate(position: Int): Fusion.Candidate = Fusion.Candidate(source, position, credit.getOrElse(0L), distance)
}
private[clickhouse] final case class FoundPage(total: Long, pending: Long, hits: List[(Found, Double)])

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
private[clickhouse] final class RetrievalStatements(namespace: String, profile: Option[String], vectors: Option[StagedTable], window: Int, preferences: Option[PreferenceRows], manifest: Boolean = false) {
  /** The beginning of every key of this namespace. */
  val prefix: String = namespace + "/"
  private val jobs = SnapshotTable("jobs", Names.Job, prefix)
  private[clickhouse] val preferenceTable = preferences.map(rows => SnapshotTable("preferences", rows.kind, rows.prefix))
  private[clickhouse] val sourceKind = if (manifest) ManifestRows.Head else Names.Source
  private[clickhouse] val ruleDigest = LexicalRule.id.specSha256 + (if (manifest) ":manifest-2" else "")
  private[clickhouse] def dataKinds: Vector[String] = ClickHouseRetrieval.DataKinds ++ (if (manifest) ManifestRows.Kinds else Vector(Names.AdmissionEnabled, Names.AdmissionMembership))
  private[clickhouse] def bindsLayout(kind: String): Boolean = kind != Names.AdmissionEnabled && kind != Names.AdmissionMembership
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
  private[clickhouse] def common: List[(String, Parameter)] = List("namespace" -> Parameter.Text(namespace), "skip" -> after(prefix)) ++
    preferences.map(rows => "preference_skip" -> after(rows.prefix))
  private val Id = "substring(key, {skip:UInt64})"

  def visible(scope: Scope, key: String): SnapshotQuery = {
    val in = ScopeSql(scope, prefix)
    val pairs = manifest && scope.filters.steps.nonEmpty
    val from = ManifestSql.heads("sources", pairs)
    SnapshotQuery(s"SELECT toUInt8(count() = 1) AS visible FROM $from WHERE key = {point:String} AND ${in.predicate}",
      SnapshotTable("sources", sourceKind, key) :: in.tables ++ Option.when(pairs)(ManifestSql.metadata(key + "/")).toList,
      common ++ in.parameters ++ List("point" -> Parameter.Text(key)))
  }
  /** Only scoped head names may leave the server: denied and nonexistent ids contribute nothing to the reply. */
  def headNames(scope: Scope, ids: Vector[String], targeted: Boolean): SnapshotQuery = {
    val in = ScopeSql(scope.copy(among = Some(IdScope.Keys(ids))), prefix)
    // T3 binds each exact id once. Repeating it as a scan hint can exhaust the target even for a single id.
    val sources = if (targeted) SnapshotTable.under("sources", sourceKind, ids.map(key).toList) else SnapshotTable("sources", sourceKind, prefix)
    val pairs = manifest && scope.filters.steps.nonEmpty
    val from = ManifestSql.heads("sources", pairs)
    SnapshotQuery(s"SELECT JSONExtractString(body, 'generation') AS generation FROM $from WHERE ${in.predicate} AND generation != ''",
      sources :: in.tables ++ Option.when(pairs)(ManifestSql.metadata(prefix)).toList, common ++ in.parameters)
  }

  /** For pages with their own deadline, every layout read is a statement that takes that bound. */
  def ruleBinding: SnapshotQuery = SnapshotQuery(
    s"SELECT toUInt8(body = {rule_digest:String} AND n1 = ${ClickHouseRetrieval.Layout}) AS compatible FROM rule_binding WHERE key = {namespace:String}",
    List(SnapshotTable("rule_binding", Names.Rule, namespace)), List("namespace" -> Parameter.Text(namespace), "rule_digest" -> Parameter.Text(ruleDigest)))
  /** Carry the largest indivisible scope on the first layout read. The engine admits the complete request
    * (including its fields and overlays) before sending it. LIMIT 0 declares the scope's tables without scanning
    * their rows. The lexical binding is the only result, independent of the contents of the scope. */
  def scopedRuleBinding(in: ScopeSql): SnapshotQuery = {
    val binding = ruleBinding
    val scopeTables = SnapshotTable("scope_heads", sourceKind, prefix) :: in.tables
    val empty = scopeTables.map(t => s"NOT exists(SELECT 1 FROM ${t.name} LIMIT 0)").mkString(" AND ")
    binding.copy(text = s"SELECT compatible FROM (${binding.text}) WHERE $empty", tables = binding.tables ++ scopeTables,
      parameters = binding.parameters ++ in.parameters)
  }
  def hasLayout: SnapshotQuery = SnapshotQuery("SELECT toUInt8(count() != 0) AS found FROM layout_marker WHERE key = {namespace:String}",
    List(SnapshotTable("layout_marker", Names.Layout, namespace)), List("namespace" -> Parameter.Text(namespace)))
  def hasUnmarkedData: SnapshotQuery = {
    val tables = dataKinds.zipWithIndex.map((kind, i) => SnapshotTable(s"unmarked_$i", kind, prefix)).toList
    val present = tables.zip(dataKinds).map { (table, kind) =>
      val count = if (bindsLayout(kind)) 1 else 0 // keep the Direct declaration; facts alone don't bind
      s"exists(SELECT 1 FROM ${table.name} LIMIT $count)"
    }.mkString(" OR ")
    SnapshotQuery(s"SELECT toUInt8($present) AS found", tables, Nil)
  }

  private val IsParked = s"bitAnd(n1, ${SourceRow.ParkedHead}) = ${SourceRow.ParkedHead}"

  /** The owners whose rows decide against the service's default: those that refuse where it allows, those that allow
    * where it refuses. An owner without a row, or whose row leaves the choice open, gets the default. */
  private[clickhouse] val marked: List[String] = preferences.toList.map(rows =>
    s"(SELECT groupArray(owner) FROM (SELECT substring(key, {preference_skip:UInt64}) AS owner, (${rows.enabled}) AS setting FROM preferences) " +
      s"WHERE setting = ${if (rows.defaultEnabled) 0 else 1}) AS marked")
  /** Each of `owners` allows indexing, and there is one: a source without owners is not allowed. */
  private def allowed(rows: PreferenceRows, owners: String): String =
    if (rows.defaultEnabled) s"(notEmpty($owners) AND NOT hasAny($owners, marked))" else s"(notEmpty($owners) AND hasAll(marked, $owners))"
  private[clickhouse] def allowedOr(owners: String, otherwise: String): String = preferences.fold(otherwise)(allowed(_, owners))
  def valuePage(scope: Scope, corpus: ValueCorpus, selection: ValueSelection): SnapshotQuery = {
    val in = ScopeSql(scope, prefix)
    val publications = corpus == ValueCorpus.Publications
    val readers = if (manifest) {
      val allowed = allowedOr("a2", "1")
      if (publications) s" AND $allowed"
      else if (controlled) s" AND (NOT JSONExtractBool(body, 'restored') OR $allowed)"
      else ""
    } else if (publications) s" AND key IN (SELECT key FROM publications WHERE ${allowedOr("a2", "1")})" else ""
    val usesPreference = publications || (manifest && controlled)
    val from = ManifestSql.heads("sources", manifest)
    val heads = s"${ValueSelection.Heads} AS (SELECT a1 FROM $from WHERE ${in.predicate}$readers)"
    val steps = (if (usesPreference) marked else Nil) :+ heads
    val tables = SnapshotTable("sources", sourceKind, prefix) :: in.tables ++ Option.when(manifest)(ManifestSql.metadata(prefix)).toList ++
      Option.when(publications && !manifest)(SnapshotTable("publications", Names.Publication, prefix)).toList ++ (if (usesPreference) preferenceTable.toList else Nil)
    val text = s"SELECT * FROM (WITH ${steps.mkString(", ")} SELECT * FROM (${selection.sql}))"
    SnapshotQuery(text, tables, common ++ in.parameters ++ selection.parameters)
  }

  /** Web items have one spelling. Intersecting spelling terms keeps this only a necessary condition even for alternatives. */
  private def filter(plan: LexPlan, positiveOnly: Boolean): (String, List[(String, Parameter)]) = plan.predicate match {
    case Predicate.AnyOf(clauses) =>
      val branches = clauses.filter(c => !positiveOnly || c.positive.nonEmpty).map(_.positive.flatMap { item =>
        item.spellings.map(_.terms.toSet).reduce(_ intersect _).toVector.sorted
      }.distinct.map(ChunkRows.key)).distinct
      if (branches.isEmpty) ("0", Nil)
      else if (branches.exists(_.isEmpty)) ("1", Nil)
      else if (branches.size > RetrievalStatements.DirectBranches) {
        // A maximum-length series of alternatives must still fit beside all the query's scope hints, even in a
        // write unit (then the SQL text itself travels in a request field). Pass the long disjunction as one value.
        val keys = branches.map(_.map(k => s"'$k'").mkString("[", ",", "]")).mkString("[", ",", "]")
        ("arrayExists(ks -> hasAll(term_keys, ks), {clauses:Array(Array(String))})", List("clauses" -> Parameter.Text(keys)))
      } else {
        val parameters = branches.zipWithIndex.map((keys, n) => s"keys_$n" -> array(keys, plain = true)).toList
        (parameters.map((name, _) => s"hasAll(term_keys, {$name:Array(String)})").mkString("(", " OR ", ")"), parameters)
      }
    case Predicate.ListChunks if !positiveOnly => ("1", Nil)
    case _ => ("0", Nil)
  }

  /** The one row of a statement whose answer is one row whatever it finds. */
  def answer[A](rows: Vector[A]): A = rows match {
    case Vector(row) => row
    case _ => throw new IllegalStateException("retrieval invariant: a statement of one row answered otherwise")
  }
  private val Fields = "source, ordinal, chunk_id, body, provenance, segments, rule, terms, posting_data"

  /** A page of a stage named by the head in this view. Only widths enter the ordinal probe. A single row
    * above the frame travels in slices; no escape expansion of a user string enters the wire size. */
  def chunkPage(table: StagedTable, source: String, stage: String, from: Long, offset: Int): SnapshotQuery = {
    val frame = RetrievalStatements.ChunkFrameBytes
    val staged = s"namespace = {namespace:String} AND source = {source:String} AND stage = {stage:String}"
    val columns = table.columns.map(_.name).mkString(", ")
    val text = s"""SELECT * FROM (WITH
      |  (SELECT arraySort(groupArray((ordinal, width))) FROM (SELECT ordinal, read_sizes[3] AS width FROM ${table.name}
      |   WHERE $staged AND ordinal >= {from:UInt32} ORDER BY ordinal LIMIT ${RetrievalViews.ChunksPerStatement})) AS sized,
      |  arrayFilter((entry, total) -> total <= $frame OR entry.1 = {from:UInt32}, sized, arrayCumSum(sized.2)) AS page
      |SELECT ordinal, read_sizes[3] AS width,
      |  base64URLEncode(substring(formatRow('RowBinary', tuple($columns)), {offset:UInt64} + 1, $frame)) AS fragment FROM ${table.name}
      |WHERE $staged AND ordinal IN (SELECT arrayJoin(page.1)) AND
      |  (SELECT count() FROM binding WHERE key = {namespace:String} AND body = {rule:String} AND n1 = ${ClickHouseRetrieval.Layout}) = 1 ORDER BY ordinal)""".stripMargin
    SnapshotQuery(text, List(SnapshotTable("binding", Names.Rule, namespace)), List("namespace" -> Parameter.Text(namespace), "rule" -> Parameter.Text(LexicalRule.id.specSha256),
      "source" -> Parameter.Text(source), "stage" -> Parameter.Text(stage), "from" -> Parameter.Whole(from), "offset" -> Parameter.Whole(offset.toLong)))
  }

  /** A bounded answer, not a bounded (and hence possibly incorrect) ranking. The extra row detects overflow;
    * the server omits the entire payload if it would not fit. There is still one answer for an empty scope. */
  private def candidates(steps: List[String], from: String, pending: String, tables: List[SnapshotTable], params: List[(String, Parameter)],
    plan: Option[LexPlan], mode: RetrievalMode, offset: Int, limit: Int): (SnapshotQuery, Record => FoundPage) = {
    // Two passes at the same snapshot. The first projects only persisted byte counts and the dynamic names;
    // the second cannot contribute even one tuple to serialization unless the entire set fits. The two String
    // length prefixes need at most five bytes each, the ordinal, distance and nearby flag thirteen together.
    val tie = if (manifest) ", tie_ordinal" else ""
    val tieWidth = if (manifest) s" + ${java.lang.Long.BYTES}" else ""
    val binary = s"(packed_width + length(source) + name_width + 2 * 5 + 13$tieWidth)"
    val charge = s"(intDiv(4 * $binary + 2, 3) + 3)" // unpadded base64, quotes and separator
    val guard = s"(SELECT (count(), sum($charge)) FROM (SELECT source, name_width, packed_width FROM ($from) LIMIT ${RetrievalStatements.SearchRows + 1})) AS measured"
    val text = s"""SELECT * FROM (WITH ${(steps :+ guard).mkString(",\n")}
      |SELECT $pending AS pending, measured.1 AS n, measured.2 AS bytes,
      |  (SELECT arrayMap(t -> base64URLEncode(formatRow('RowBinary', t)), groupArray(tuple($Fields, named, d, nearby$tie))) FROM ($from)
      |   WHERE measured.1 <= ${RetrievalStatements.SearchRows} AND measured.2 <= ${RetrievalStatements.SearchBytes}) AS candidates)
      |SETTINGS join_use_nulls = 0""".stripMargin
    (SnapshotQuery(text, tables ++ preferenceTable.toList, params), record => {
      val fits = record.whole("n") <= RetrievalStatements.SearchRows && record.whole("bytes") <= RetrievalStatements.SearchBytes
      if (manifest) ManifestWire.requireRoom(fits)
      else RetrievalChecks(fits, "unavailable", "scoped retrieval candidates exceed the single-search read bound")
      val rows = record.texts("candidates").map { payload =>
        val in = new ChunkWire.Reader(ChunkWire.bytes(payload))
        val (source, ordinal, id, body, prov, segments) = (in.text(), in.ordinal(), in.text(), in.text(), in.text(), in.texts())
        val (rule, terms, data, named, distance, near) = (in.text(), in.texts(), in.wholes(), in.text(), in.distance(), in.nearest())
        val tieOrdinal = if (manifest) in.whole() else ordinal.toLong
        in.end()
        val credit = plan.flatMap(LexicalRule.evaluate(_, ChunkRows.document(rule, terms, data)))
        Found(source, ordinal, tieOrdinal, named, ChunkRows.chunk(id, body, prov, segments), distance, near, credit)
      }
      val union = if (mode == RetrievalMode.Lexical) rows.filter(_.credit.nonEmpty) else {
        val words = rows.filter(_.credit.exists(_ > 0L)).sortBy(r => (-r.credit.get, r.source, r.tieOrdinal, r.chunk.id)).take(window)
        (rows.filter(_.nearest) ++ words).distinctBy(r => (r.source, r.ordinal))
      }
      // Fusion uses an integer tie position, not the dense slot. String ordering here compares the same
      // UTF-16 code units as the SQL cut's big-endian tie key.
      val candidates = if (manifest) union.sortBy(r => (r.source, r.tieOrdinal, r.chunk.id)).zipWithIndex.map((r, n) => r.candidate(n) -> r)
        else union.map(r => r.candidate(r.ordinal) -> r)
      val byKey = candidates.iterator.map((candidate, found) => candidate.key -> found).toMap
      val ranked = Fusion.rank(candidates.toList.map(_._1), mode)
      FoundPage(ranked.size.toLong, record.whole("pending"), ranked.drop(offset).take(limit).map(r => byKey(r.candidate.key) -> r.score))
    })
  }

  def lexical(scope: Scope, plan: LexPlan, offset: Int, limit: Int, under: Vector[String] = Vector.empty): (SnapshotQuery, Record => FoundPage) = {
    if (manifest) return manifestSearch(scope, Nil, Some(plan), RetrievalMode.Lexical, offset, limit, under)
    val (sourceTables, fromSources) = declared("sources", Names.Source, under)
    val in = ScopeSql(scope, prefix)
    val stage = if (controlled) "s1" else s"if($IsParked, JSONExtractString(body, 'indexed'), s1)"
    val origin = if (controlled) s"toUInt8($IsParked)" else "toUInt8(0)"
    val (holds, parameters) = filter(plan, positiveOnly = false)
    def matching(table: StagedTable, parked: Int): String =
      s"SELECT $Fields, read_sizes[2] AS packed_width, transform(source, scoped.1, arrayMap(x -> length(x), scoped.3), toUInt64(0)) AS name_width, transform(source, scoped.1, scoped.3, '') AS named, toFloat64(0) AS d, toUInt8(0) AS nearby FROM ${table.name} " +
        s"WHERE namespace = {namespace:String} AND (source, stage) IN (SELECT z.1, z.2 FROM (SELECT arrayJoin(arrayZip(scoped.1, scoped.2, scoped.4)) AS z) WHERE z.3 = $parked) AND $holds"
    val read = matching(Names.Chunks, 0) :: Option.when(controlled)(matching(Names.Parked, 1)).toList
    val steps = marked :+ s"""(SELECT (groupArray(id), groupArray(stage), groupArray(head), groupArray(origin)) FROM (
      |SELECT $Id AS id, $stage AS stage, body AS head, $origin AS origin FROM $fromSources WHERE ${in.predicate} AND ${allowedOr("a2", "1")})) AS scoped""".stripMargin
    candidates(steps, read.mkString(" UNION ALL "), "toUInt64(0)", sourceTables ++ in.tables, common ++ in.parameters ++ parameters, Some(plan), RetrievalMode.Lexical, offset, limit)
  }

  def ranked(scope: Scope, vector: List[Float], plan: Option[LexPlan], offset: Int, limit: Int, under: Vector[String] = Vector.empty): (SnapshotQuery, Record => FoundPage) = {
    if (manifest) return manifestSearch(scope, vector, plan, if (plan.isDefined) RetrievalMode.Hybrid else RetrievalMode.Semantic, offset, limit, under)
    val (sourceTables, fromSources) = declared("sources", Names.Source, under)
    val in = ScopeSql(scope, prefix)
    val (publicationTables, fromPublications) = declared("publications", Names.Publication, under)
    val table = vectors.getOrElse(throw new IllegalStateException("retrieval invariant: a ranked query without a profile")).name
    val servedChunks = "(SELECT z.1, z.2 FROM (SELECT arrayJoin(arrayZip(scoped.1, scoped.3)) AS z))"
    val servedVectors = "(SELECT z.1, arrayJoin(z.2) FROM (SELECT arrayJoin(arrayZip(scoped.1, scoped.2)) AS z))"
    val distances = s"SELECT source, ordinal, cosineDistance(arrayMap(x -> toFloat64(x), embedding), wanted) AS d FROM $table WHERE namespace = {namespace:String} AND (source, stage) IN $servedVectors"
    val steps = List("arrayMap(x -> toFloat64(x), {wanted:Array(Float32)}) AS wanted") ++ marked ++ List(
      s"""(SELECT (groupArrayIf(id, served), groupArrayIf(stages, served), groupArrayIf(chunks, served), groupArrayIf(publication, served), countIf(counted AND NOT (served AND current))) FROM (
         |  SELECT s.id AS id, p.stages AS stages, p.chunks AS chunks, p.publication AS publication, (p.present = 1 AND ${allowedOr("p.owners", "1")}) AS served,
         |    p.version = s.version AS current, ${allowedOr("s.owners", "1")} AS counted
         |  FROM (SELECT key, $Id AS id, JSONExtractString(body, 'version') AS version, a2 AS owners FROM $fromSources WHERE ${in.predicate}) AS s
         |  LEFT JOIN (SELECT key, 1 AS present, a1 AS stages, s1 AS chunks, body AS publication, JSONExtractString(body, 'version') AS version, a2 AS owners
         |    FROM $fromPublications WHERE s2 = {profile:String}) AS p ON p.key = s.key)) AS scoped""".stripMargin,
      s"""(SELECT groupArray((source, first)) FROM (SELECT source, min(d) AS best, argMin(ordinal, (d, ordinal)) AS first FROM ($distances)
         | GROUP BY source ORDER BY best ASC, source ASC LIMIT {window:UInt64})) AS nearest""".stripMargin)
    val (holds, parameters) = plan.fold(("0", List.empty[(String, Parameter)]))(filter(_, positiveOnly = true))
    val selected = if (plan.isDefined) Fields else "source, ordinal, chunk_id, body, provenance, segments, '' AS rule, emptyArrayString() AS terms, emptyArrayUInt64() AS posting_data"
    val chunks = s"SELECT $selected, read_sizes[${if (plan.isDefined) 2 else 1}] AS packed_width, has(nearest, (source, ordinal)) AS nearby FROM ${Names.Chunks.name} " +
      s"WHERE namespace = {namespace:String} AND (source, stage) IN $servedChunks AND (nearby OR $holds)"
    val read = s"SELECT $Fields, packed_width, transform(source, scoped.1, arrayMap(x -> length(x), scoped.4), toUInt64(0)) AS name_width, transform(source, scoped.1, scoped.4, '') AS named, d, nearby FROM ($chunks) AS c INNER JOIN ($distances) AS v USING (source, ordinal)"
    val params = common ++ in.parameters ++ parameters ++ List("profile" -> Parameter.Text(profile.get),
      "wanted" -> Parameter.Text(vector.map(java.lang.Float.toString).mkString("[", ",", "]")), "window" -> Parameter.Whole(window.toLong))
    candidates(steps, read, "toUInt64(scoped.5)", sourceTables ++ publicationTables ++ in.tables, params, plan,
      if (plan.isDefined) RetrievalMode.Hybrid else RetrievalMode.Semantic, offset, limit)
  }

  private def manifestSearch(scope: Scope, vector: List[Float], plan: Option[LexPlan], mode: RetrievalMode, offset: Int, limit: Int,
    under: Vector[String]): (SnapshotQuery, Record => FoundPage) = {
    val (heads, input) = declared("sources", sourceKind, under)
    val (ranges, _) = declared(ManifestSql.Ranges, ManifestRows.Range, Vector.empty)
    val pairs = scope.filters.steps.nonEmpty
    val from = ManifestSql.heads(input, pairs)
    val in = ScopeSql(scope, prefix)
    val lexical = mode == RetrievalMode.Lexical
    val compatible = if (lexical) "1" else "JSONExtractString(body, 'profile') = {profile:String}"
    val label = if (lexical) "'generation'" else "'id'"
    val names = s"toJSONString(map('version', JSONExtractString(body, 'version'), $label, JSONExtractString(body, 'id'), 'space', JSONExtractString(body, 'space')))"
    val selected = s"SELECT $Id AS id, JSONExtractString(body, 'id') AS root, $names AS named FROM $from WHERE ${in.predicate} AND ${allowedOr("a2", "1")} AND $compatible"
    val scoped = s"(SELECT (groupArray(id), groupArray(root), groupArray(named)) FROM ($selected)) AS scoped"
    val roots = "SELECT arrayJoin(scoped.2)"
    val keepAnalysis = plan.isDefined
    val fields = if (keepAnalysis) "chunk_id, body, provenance, segments, rule, terms, posting_data, read_sizes, term_keys"
      else "chunk_id, body, provenance, segments, read_sizes"
    val body = ManifestSql.payload(Names.ManifestChunks.name, roots, vector = false, fields, ties = true)
    val projected = if (keepAnalysis) Fields else "source, ordinal, chunk_id, body, provenance, segments, '' AS rule, emptyArrayString() AS terms, emptyArrayUInt64() AS posting_data"
    val (holds, parameters) = plan.fold(("0", List.empty[(String, Parameter)]))(filter(_, positiveOnly = !lexical))
    val named = "transform(source, scoped.1, scoped.3, '')"
    val width = s"read_sizes[${if (keepAnalysis) 2 else 1}] AS packed_width"
    val sql = s"SELECT $projected, $width, length($named) AS name_width, $named AS named, tie_ordinal"
    val base = heads ++ ranges ++ in.tables ++ Option.when(pairs)(ManifestSql.metadata(prefix)).toList
    if (lexical) candidates(marked :+ scoped, s"$sql, toFloat64(0) AS d, toUInt8(0) AS nearby FROM ($body) WHERE $holds",
      "toUInt64(0)", base, common ++ in.parameters ++ parameters, plan, mode, offset, limit)
    else {
      val vectors = ManifestSql.vectorPayload(this.vectors.get.name, roots)
      val distances = s"SELECT source, ordinal, cosineDistance(${ManifestSql.components("embedding")}, wanted) AS d FROM ($vectors)"
      val steps = marked ++ List("arrayMap(x -> toFloat64(x), {wanted:Array(Float32)}) AS wanted", scoped,
        s"""(SELECT groupArray((source, first)) FROM (
           | SELECT source, min(v.d) AS best, argMin(ordinal, (v.d, c.tie_ordinal, ${ManifestSql.chunkIdTie("c.chunk_id")})) AS first
           | FROM ($distances) AS v ALL INNER JOIN ($body) AS c USING (source, ordinal)
           | GROUP BY source ORDER BY best ASC, source ASC LIMIT {window:UInt64})) AS nearest""".stripMargin)
      val chunks = s"$sql, has(nearest, (source, ordinal)) AS nearby FROM ($body) WHERE nearby OR $holds"
      val read = s"SELECT $Fields, packed_width, name_width, named, d, nearby, tie_ordinal FROM ($chunks) AS c INNER JOIN ($distances) AS v USING (source, ordinal)"
      val params = common ++ in.parameters ++ parameters ++ List("profile" -> Parameter.Text(profile.get),
        "wanted" -> Parameter.Text(vector.map(java.lang.Float.toString).mkString("[", ",", "]")), "window" -> Parameter.Whole(window.toLong))
      candidates(steps, read, "toUInt64(0)", base, params, plan, mode, offset, limit)
    }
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
  val DirectBranches = 16
  val ChunkFrameBytes = 1024 * 1024
  val SearchRows = 8192
  val SearchBytes = 8L * 1024 * 1024
  /** `headNames` returns one unescaped UUID per matching key in JSONEachRow, including a newline per row. */
  val HeadNameAnswerRowBytes: Long = "{\"generation\":\"\"}\n".length + new UUID(0L, 0L).toString.length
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
