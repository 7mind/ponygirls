package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Parameter, SnapshotQuery, SnapshotTable}
import scala.collection.mutable.ListBuffer

private[clickhouse] object ManifestArchiveClickHouseFieldSql {
  import ChronicleKinds.*
  import ArchiveExpression.*

  final case class Head(key: String, revision: Int) {
    def ownerKey: String = Stored.parts(SrcBy, key)(0)
    def id: UUID = Stored.id(SrcBy, Stored.parts(SrcBy, key)(1))
    def revKey: String = RevRow.key(id, revision)
  }
  final case class Needs(tags: Boolean, job: Boolean, publication: Boolean)
  def needs(tree: ArchiveExpression, tags: Boolean, job: Boolean): Needs = {
    def uses(find: ArchivePredicate => Boolean, value: ArchiveExpression): Boolean = value match {
      case Field(p) => find(p)
      case And(a, b) => uses(find, a) || uses(find, b)
      case Or(a, b) => uses(find, a) || uses(find, b)
      case Not(v) => uses(find, v)
      case _ => false
    }
    val withTags = tags || uses({ case ArchivePredicate.Tag(_) => true; case _ => false }, tree)
    Needs(withTags, job || uses({ case ArchivePredicate.Status(_) => true; case _ => false }, tree), withTags)
  }

  private val Folded = "chaf_fold"
  private val ignorable = "chaf_ignorable"
  private val cased = "chaf_cased"
  // Derive the Unicode tables from the same JDK and oracle as the Archive. A scalar between A and Σ
  // lets the final sigma through iff the scalar is cased or case-ignorable. After Σ only a cased,
  // non-ignorable scalar stops final sigma. RE2 only recognizes our explicit ranges, not properties
  // from its own Unicode version. lowerUTF8 is neither contextual nor a full lowercase conversion.
  private lazy val unicode: List[(String, Parameter)] = {
    def cp(point: Int): String = new String(Character.toChars(point))
    val from = new StringBuilder
    val to = new StringBuilder
    val ignored = Vector.newBuilder[Int]
    val letters = Vector.newBuilder[Int]
    for (point <- 1 to Character.MAX_CODE_POINT if Character.isDefined(point) && Character.getType(point) != Character.SURROGATE) {
      val char = cp(point)
      val lower = TextFold.fold(char)
      if (lower != char && point != 0x0130) { from.append(char); to.append(lower) }
      if (TextFold.fold("AΣ" + char).startsWith("aσ")) letters += point
      else if (TextFold.fold("A" + char + "Σ").endsWith("ς")) ignored += point
    }
    def re(points: Vector[Int]): String = {
      def hex(n: Int): String = s"\\x{${n.toHexString}}"
      val ranges = points.zipWithIndex.groupBy((p, i) => p - i).values.toVector.sortBy(_.head._1)
      ranges.map(r => if (r.size == 1) hex(r.head._1) else s"${hex(r.head._1)}-${hex(r.last._1)}").mkString("[", "", "]")
    }
    List("chaf_from" -> from.result(), "chaf_to" -> to.result(), ignorable -> re(ignored.result()), cased -> re(letters.result()))
      .map((key, value) => key -> Parameter.Text(value))
  }
  private val mapping = "translateUTF8(value, {chaf_from:String}, {chaf_to:String})"
  private val classify = s"arrayMap(ch -> multiIf(match(ch, {$ignorable:String}), 0, match(ch, {$cased:String}), 1, 2), points)"
  private val sigma = "arrayStringConcat(arrayMap((ch, l, r) -> if(ch = 'Σ' AND l = 1 AND r != 1, 'ς', ch), points, " +
    "arrayPopBack(arrayFill(x -> x != 0, arrayPushFront(classes, 2))), arrayPopFront(arrayReverseFill(x -> x != 0, arrayPushBack(classes, 2)))))"
  private val contextual = s"arrayElement(arrayMap(points -> arrayElement(arrayMap(classes -> $sigma, [$classify]), 1), [extractAll(value, '(?s).')]), 1)"
  private val foldLambda = s"(input -> if(length(input) = lengthUTF8(input), lower(input), " +
    s"arrayElement(arrayMap(value -> replaceAll($mapping, 'İ', 'i̇'), [if(position(input, 'Σ') = 0, input, " +
    s"arrayElement(arrayMap(value -> $contextual, [input]), 1))]), 1))) AS $Folded"

  // The head summary keeps canonical Instant.toString, including the signed expanded year and up to
  // nine fractional digits. Split it without narrowing the year to a ClickHouse Date/DateTime domain.
  // Days are Gregorian days since 1970-01-01, counted from a March-based year in 400-year cycles.
  private val timeLambda = {
    val groups = "extractGroups(value, '^([+-]?[0-9]+)-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})([.]?[0-9]*)Z$')"
    val seconds = "(era * 146097 + yoe * 365 + intDiv(yoe, 4) - intDiv(yoe, 100) + " +
      "intDiv(153 * if(m > 2, m - 3, m + 9) + 2, 5) + d - 1 - 719468) * 86400 + hh * 3600 + mm * 60 + ss"
    val decimal = s"toDecimal128(toString($seconds), 9) + toDecimal128(concat('0.', rightPad(substring(frac, 2), 9, '0')), 9)"
    def bind(params: String, body: String, values: String): String = s"arrayElement(arrayMap(($params) -> $body, $values), 1)"
    val era = bind("era", bind("yoe", decimal, "[y - era * 400]"), "[intDiv(y - if(y < 0, 399, 0), 400)]")
    val year = bind("y", era, "[yy - (m <= 2)]")
    val parts = bind("yy,m,d,hh,mm,ss,frac", year,
      (1 to 6).map(i => s"[toInt64OrZero(p[$i])]").mkString(",") + ",[p[7]]")
    s"(value -> if(empty(value), NULL, ${bind("p", parts, s"[$groups]")})) AS chaf_time"
  }

  private def optional(json: String, key: String): String = s"JSONExtract($json, '$key', 'Nullable(String)')"
  private def text(json: String, key: String): String = s"JSONExtractString($json, '$key')"
  private def quoteKey(s: String): String = s"if(empty($s), '%', replaceAll(replaceAll($s, '%', '%25'), '/', '%2F'))"

  /** A census stores at most this many exact prefixes as a pruning hint. Larger requests still
    * evaluate the same expression once, on the store; they never partition or truncate the answer. */
  val ExactPrefixes = 64
  def census(access: OwnerAccess.Relation, hintBytes: Long): SnapshotQuery = {
    val table = access.table("field_heads", SrcBy)
    SnapshotQuery(s"SELECT n, bytes, toUInt8(arraySum(arrayMap(x -> 64 + 6*length(x.1), points)) <= $hintBytes) AS hints_fit, " +
      "arrayMap(x -> x.1, if(hints_fit, points, [])) AS keys, arrayMap(x -> toString(x.2), if(hints_fit, points, [])) AS revisions FROM " +
      s"(SELECT count() AS n, sum(length(key)+length(body)) AS bytes, groupArray($ExactPrefixes)(tuple(key,n1)) AS points " +
      s"FROM field_heads WHERE ${access.admission("key", indexed = false)})", table :: access.tables(indexed = false), access.parameters)
  }

  final class Corpus(access: OwnerAccess.Relation, exact: Vector[Head], needs: Needs) {
    private def table(name: String, kind: Kind, keys: Vector[String], otherwise: String): SnapshotTable =
      SnapshotTable.under(name, kind.name, if (keys.isEmpty) List(otherwise) else keys.distinct.toList)
    private def owned(name: String, kind: Kind): SnapshotTable = access.table(name, kind)
    private val pointKeys = exact.map(_.key)
    private val heads = table("field_heads", SrcBy, pointKeys, owned("field_heads", SrcBy).prefix)
    private val revisions = table("field_revs", Rev, exact.map(_.revKey), "")
    private val publication = List(table("field_sources", Src, exact.map(_.id.toString), ""),
      table("field_publications", Pub, pointKeys, owned("field_publications", Pub).prefix))
    private val tags = List(table("field_tags", PubTag, pointKeys, owned("field_tags", PubTag).prefix))
    private val jobs = List(table("field_targets", Target, exact.map(_.ownerKey), if (access.shared) "" else Target.key(access.reader)),
      table("field_locators", JobKey, exact.map(h => JobKey.prefix(h.id, h.revision)), ""),
      table("field_jobs", JobBy, exact.map(_.ownerKey + "/"), owned("field_jobs", JobBy).prefix))
    private val indexing = needs.job || needs.publication
    private val tables = List(heads, revisions) ++ Option.when(needs.publication)(publication).toList.flatten ++
      Option.when(needs.tags)(tags).toList.flatten ++ Option.when(needs.job)(jobs).toList.flatten ++ access.tables(indexed = indexing)
    private val admission = access.admission("key", indexed = false)
    private val consent = if (indexing) access.admission("key", indexed = true) else "0"
    private val epoch = if (!needs.job) "0" else if (!access.shared) access.own.epoch.toString else "prefs.n1"
    private val preference = if (needs.job && access.shared)
      s"ALL LEFT JOIN acl_preferences prefs ON ${access.preferenceEpoch("h.head_key")} = prefs.key" else ""
    private val revisionKey = "concat(h.id, '/', leftPad(toString(h.revision), 10, '0'))"
    private val pointer = "JSONExtractRaw(s.body, 'published')"
    private val samePub = s"p.s1 != '' AND h.consent AND p.s1 = ${text(pointer, "generation")} AND p.n2 = JSONExtractInt($pointer, 'revision') " +
      s"AND p.a1[${PubRow.Current}] = '1' AND p.a1[${PubRow.Retired}] = '0' " +
      s"AND (JSONExtractBool($pointer, 'flat') OR (p.a1[${PubRow.Lineage}] = ${text(pointer, "lineage")} AND p.a1[${PubRow.Version}] = toString(JSONExtractInt($pointer, 'version'))))"
    private val pubJoin = if (needs.publication) "ALL LEFT JOIN field_sources s ON s.key = h.id " +
      "ALL LEFT JOIN field_publications p ON p.key = h.head_key" else ""
    private val tagJoin = if (needs.tags) "ALL LEFT JOIN field_tags t ON t.key = h.head_key" else ""
    private val jobJoin = if (needs.job) "ALL LEFT JOIN field_targets target ON target.key = h.owner_key " +
      s"ALL LEFT JOIN field_locators loc ON loc.key = concat($revisionKey, '/', ${quoteKey("target.s1")}) AND target.key != '' " +
      "ALL LEFT JOIN field_jobs j ON j.key = concat(h.owner_key, '/', loc.body) AND j.s2 = h.id" else ""
    private val parked = s"job_code = ${JobRows.state(JobState.Running)} AND (NOT consent OR job_epoch != $epoch)"
    private val state = JobState.all.map(v => s"${JobRows.state(v)}, '${v.toString}'").mkString(", ")
    private val projections = List(
      if (needs.publication) s"if($samePub, p.s1, '') AS generation, if(generation != '', p.n2, 0) AS indexed" else "'' AS generation, 0 AS indexed",
      if (needs.tags) "if(generation != '', arraySlice(t.a1, 1, greatest(t.n1, 0)), []) AS generated_tags" else "CAST([], 'Array(String)') AS generated_tags",
      if (needs.job) s"j.body AS job_body, j.n1 AS job_code, toInt64OrZero(j.a1[2]) AS job_epoch, toUInt8($parked) AS parked, " +
        s"if(j.key = '', NULL, if(parked, '${JobState.Queued}', caseWithExpression(job_code, $state, NULL))) AS job_state"
      else "'' AS job_body, toUInt8(0) AS parked, CAST(NULL,'Nullable(String)') AS job_state")
    private val valid = "r.key != ''" +
      (if (needs.publication) " AND s.key != '' AND s.n1 = h.revision AND s.s1 = h.owner AND NOT JSONExtractBool(s.body, 'tombstone')" else "") +
      (if (needs.tags) " AND (generation = '' OR (t.key != '' AND t.n1 BETWEEN 0 AND length(t.a1)))" else "") +
      (if (needs.job) " AND (loc.key = '' OR (j.key != '' AND isNotNull(job_state)))" else "")
    private val input = s"""field_admitted AS (SELECT key AS head_key, ${access.encoded("key")} AS owner_key, ${access.raw(access.encoded("key"))} AS owner,
      substring(key,-36) AS id, n1 AS revision, $consent AS consent, ${text("body", "last")} AS last_at
      FROM field_heads WHERE $admission),
      field_input AS (SELECT h.*, r.n1 AS messages, JSONExtractRaw(r.body,'envelope') AS envelope,
      JSONExtractRaw(envelope,'metadata') AS metadata, JSONExtractRaw(envelope,'source') AS source,
      ${projections.mkString(", ")}, toUInt8($valid) AS valid
      FROM field_admitted h ALL LEFT JOIN field_revs r ON r.key = $revisionKey $preference $pubJoin $tagJoin $jobJoin)"""

    private val tagValues = "arrayDistinct(arrayConcat(JSONExtract(metadata,'tags','Array(String)'), generated_tags))"
    private val sortedTags = s"arraySort(tag -> ($Folded(tag), tag), $tagValues)"
    private val weight = "length(head_key) + length(envelope) + length(job_body) + " +
      "arraySum(arrayMap(x -> length(x)+16, generated_tags)) + 256"
    private val stable = access.parameters
    private def query(select: String, params: List[(String, Parameter)], aliases: List[String]): SnapshotQuery =
      SnapshotQuery(s"SELECT * FROM (WITH ${(aliases :+ input).mkString(",\n")} $select)", tables, stable ++ params)

    val preflight: SnapshotQuery = query(s"SELECT count() AS n, sum($weight) AS bytes, countIf(NOT valid) AS bad FROM field_input", Nil, Nil)

    private class Expression {
      val args = ListBuffer.empty[(String, Parameter)]
      def param(value: String): String = {
        val name = s"field_value_${args.size}"
        args += name -> Parameter.Text(value)
        s"{$name:String}"
      }
      val title = s"$Folded(${text("metadata", "title")})"
      val format = s"$Folded(${text("source", "format")})"
      def foldOptional(key: String): String = {
        val raw = optional("metadata", key)
        s"if(isNull($raw), NULL, $Folded(ifNull($raw, '')))"
      }
      def column(sort: ArchiveSort): String = sort match {
        case ArchiveSort.LastTimestamp => "chaf_time(last_at)"
        case ArchiveSort.MessageCount => "toDecimal128(messages, 9)"
        case ArchiveSort.Title => title
        case ArchiveSort.Owner => s"$Folded(owner)"
        case ArchiveSort.Project => foldOptional("project")
        case ArchiveSort.Branch => foldOptional("gitBranch")
        case ArchiveSort.Producer => s"$Folded(${text("metadata", "producer")})"
        case ArchiveSort.Format => format
        case ArchiveSort.Model => foldOptional("model")
        case ArchiveSort.Status => "job_state"
        case ArchiveSort.Tags => s"if(empty($tagValues), NULL, $Folded(arrayElement($sortedTags, 1)))"
      }
      private def equal(expr: String, v: String): String = s"ifNull($expr = ${param(TextFold.fold(v))}, 0)"
      private def time(v: Instant): String = decimal(ArchiveProjection.timestampOrder(v))
      private def decimal(value: String): String = s"toDecimal128(${param(value)}, 9)"
      private def field(value: ArchivePredicate): String = value match {
        case ArchivePredicate.User(v) => s"owner = ${param(v)}"
        case ArchivePredicate.Tag(v) => s"has(arrayMap(x -> $Folded(x), $tagValues), ${param(TextFold.fold(v))})"
        case ArchivePredicate.Project(v) => equal(foldOptional("project"), v)
        case ArchivePredicate.Branch(v) => equal(foldOptional("gitBranch"), v)
        case ArchivePredicate.Producer(v) => equal(s"$Folded(${text("metadata", "producer")})", v)
        case ArchivePredicate.Model(v) => equal(foldOptional("model"), v)
        case ArchivePredicate.Format(v) => equal(format, v.toString)
        case ArchivePredicate.YoloProfile(v) => if (!RecordedYoloProfile.fromRootId(s"yolo:$v").contains(v)) "0" else
          s"${text("source", "discoveryRootId")} = ${param(s"yolo:$v")}"
        case ArchivePredicate.Agent(v) => s"${if (v == AgentKind.Main) "isNull" else "isNotNull"}(${optional("source", "subagentId")})"
        case ArchivePredicate.Status(ArchiveStatus.Unscheduled) => "isNull(job_state)"
        case ArchivePredicate.Status(v) => s"ifNull(job_state = ${param(v.toString)}, 0)"
        case ArchivePredicate.After(v) => s"ifNull(chaf_time(last_at) >= ${time(v)}, 0)"
        case ArchivePredicate.Before(v) => s"ifNull(chaf_time(last_at) < ${time(v)}, 0)"
      }
      def predicate(tree: ArchiveExpression): String = tree match {
        case True => "1"
        case Field(p) => field(p)
        case Not(v) => s"NOT (${predicate(v)})"
        case And(a, b) => s"(${predicate(a)}) AND (${predicate(b)})"
        case Or(a, b) => s"(${predicate(a)}) OR (${predicate(b)})"
        case Text(_) => throw DomainError("internal", "Archive field statement received a text operand")
      }
      def seek(sort: ArchiveSort, direction: SortDirection, cursor: Option[ArchiveCursor]): String = cursor.fold("1") { p =>
        val tie = s"id > ${param(p.id.toString)}"
        p.last.fold(s"isNull(sort_key) AND $tie") { last =>
          val key = if (ArchiveRows.numeric(sort)) {
            Check(last.matches("-?[0-9]{1,19}(\\.[0-9]{1,9})?"), "invalid", "invalid numeric Archive cursor")
            decimal(last)
          } else param(last)
          val op = if (direction == SortDirection.Asc) ">" else "<"
          s"isNull(sort_key) OR ifNull(sort_key $op $key OR (sort_key = $key AND $tie), 0)"
        }
      }
      def statement(select: String): SnapshotQuery = {
        val aliases = Option.when(select.contains(Folded))(foldLambda).toList ++ Option.when(select.contains("chaf_time"))(timeLambda)
        query(select, args.toList ++ (if (select.contains(Folded)) unicode else Nil), aliases)
      }
    }
    def ids(tree: ArchiveExpression, maxBytes: Long): SnapshotQuery = {
      val e = new Expression
      e.statement(s"SELECT if(admitted, id, '') AS chosen, admitted FROM " +
        s"(SELECT id, toUInt8(count() OVER () * 64 <= $maxBytes) AS admitted FROM field_input WHERE (${e.predicate(tree)})) ORDER BY id")
    }
    def page(tree: ArchiveExpression, q: ArchiveQuery, cursor: Option[ArchiveCursor], maxBytes: Long): SnapshotQuery = {
      val e = new Expression
      val dir = if (q.direction == SortDirection.Asc) "ASC" else "DESC"
      e.statement(s"SELECT if(admitted AND later, head_key, '') AS address, revision, total, later, " +
        s"toUInt8(sum(96 + if(later, 6 * length(head_key), 0)) OVER () <= $maxBytes) AS admitted FROM " +
        s"(SELECT id, head_key, revision, sort_key, count() OVER () AS total, toUInt8(${e.seek(q.sort, q.direction, cursor)}) AS later " +
        s"FROM (SELECT id, head_key, revision, ${e.column(q.sort)} AS sort_key FROM field_input WHERE (${e.predicate(tree)})) " +
        s"ORDER BY later DESC, sort_key $dir NULLS LAST, id ASC LIMIT ${q.limit + 1}) " +
        s"ORDER BY later DESC, sort_key $dir NULLS LAST, id ASC")
    }
    def selected(maxBytes: Long): SnapshotQuery = {
      val e = new Expression
      val shown = s"arraySlice($sortedTags, 1, ${ArchiveRows.shownTags})"
      e.statement(s"SELECT head_key, revision, owner, last_at, messages, generation, indexed, parked, admitted, valid, " +
        s"if(admitted, metadata, '') AS shown_metadata, if(admitted, source, '') AS shown_source, " +
        s"if(admitted, ${text("envelope", "completion")}, '') AS completion, toUInt8(JSONExtractBool(envelope,'redacted')) AS redacted, " +
        s"if(admitted, job_body, '') AS shown_job, if(admitted, shown_tags, []) AS tags FROM " +
        s"(SELECT *, $shown AS shown_tags, toUInt8(sum(512 + 6 * (length(head_key) + length(owner) + length(metadata) + length(source) + " +
        s"length(job_body) + arraySum(arrayMap(x -> length(x)+8, shown_tags)))) OVER () <= $maxBytes) AS admitted FROM field_input)")
    }
  }

  def anchor(access: OwnerAccess.Relation, head: Head, revision: Int, sort: ArchiveSort): SnapshotQuery = {
    val rev = RevRow.key(head.id, revision)
    val current = access.admission("key", indexed = false)
    val read = s"SELECT ${optional("metadata", "title")} AS title, ${optional("metadata", "producer")} AS producer, " +
      s"${optional("metadata", "project")} AS project, ${optional("metadata", "gitBranch")} AS branch, ${optional("metadata", "model")} AS model " +
      "FROM (SELECT JSONExtractRaw(JSONExtractRaw(body,'envelope'),'metadata') AS metadata FROM anchor_rev WHERE key = {anchor_rev_key:String}) " +
      s"WHERE EXISTS (SELECT 1 FROM anchor_head WHERE key = {anchor_head_key:String} AND ($current))"
    // Only the historical sort field leaves this statement. Its fold uses the same oracle as the SQL lambda.
    val key = sort match {
      case ArchiveSort.Title => "title"
      case ArchiveSort.Producer => "producer"
      case ArchiveSort.Project => "project"
      case ArchiveSort.Branch => "branch"
      case ArchiveSort.Model => "model"
      case ArchiveSort.Owner => access.raw("splitByChar('/', {anchor_head_key:String})[1]")
      case _ => throw DomainError("invalid", "unexpected Archive sort anchor")
    }
    SnapshotQuery(s"SELECT ifNull($key, '') AS value, toUInt8(isNotNull($key)) AS present FROM ($read)",
      List(SnapshotTable("anchor_rev", Rev.name, rev), SnapshotTable("anchor_head", SrcBy.name, head.key)) ++ access.tables(indexed = false),
      access.parameters ++ List("anchor_rev_key" -> Parameter.Text(rev), "anchor_head_key" -> Parameter.Text(head.key)))
  }
}
