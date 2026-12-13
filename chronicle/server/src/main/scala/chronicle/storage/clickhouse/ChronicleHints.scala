package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, ExpressionHintBounds, ExpressionHintStore, HintField, HintValues, StorageFailure, StorageFailureClass, TextFold, TextOrder}
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock, Instant, ZoneOffset}
import java.time.format.DateTimeFormatter
import ponygirls.clickhouse.{Parameter, ReadView, Record, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.*

/** Whole-string lowercase, using the same scalar mappings and properties as [[TextFold]]. `translateUTF8` does the
  * one-to-one mappings in one pass. For sigma, classify the surrounding code points, then carry the closest
  * non-ignorable class from either side. The two scans avoid walking the same run of combining marks per sigma. */
private[clickhouse] object ActivityFoldSql {
  private val sigma = 0x03a3
  private val capitalDottedI = 0x0130
  private val otherCaseIgnorables = Set(0x0027,0x002e,0x003a,0x00b7,0x0387,0x055f,0x05f4,0x2018,0x2019,0x2024,0x2027,0xfe13,0xfe52,0xfe55,0xff07,0xff0e,0xff1a)
  private def ignorable(cp: Int): Boolean = Character.getType(cp) match {
    case Character.NON_SPACING_MARK | Character.ENCLOSING_MARK | Character.FORMAT | Character.MODIFIER_LETTER | Character.MODIFIER_SYMBOL => true
    case _ => otherCaseIgnorables(cp)
  }
  private def cased(cp: Int): Boolean = Character.isLowerCase(cp) || Character.isUpperCase(cp) || Character.isTitleCase(cp)
  private def scalars: Iterator[Int] = (1 to Character.MAX_CODE_POINT).iterator.filterNot(cp => cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)
  private def pattern(predicate: Int => Boolean): String = {
    val out = new StringBuilder("[")
    def escape(cp: Int): Unit = { out.append(s"\\x{${cp.toHexString}}"); () }
    var first = -1
    var last = -1
    def emit(): Unit = if (first >= 0) { escape(first); if (last > first) { out.append('-'); escape(last) } }
    scalars.filter(predicate).foreach { cp =>
      if (cp != last + 1 || first < 0) { emit(); first = cp }
      last = cp
    }
    emit()
    out.append(']').toString
  }
  lazy val parameters: List[(String, Parameter)] = {
    val from = new java.lang.StringBuilder
    val to = new java.lang.StringBuilder
    scalars.foreach { cp =>
      val lower = Character.toLowerCase(cp)
      if (cp != lower && cp != sigma && cp != capitalDottedI) { from.appendCodePoint(cp); to.appendCodePoint(lower) }
    }
    List("fold_from" -> Parameter.Text(from.toString), "fold_to" -> Parameter.Text(to.toString),
      "fold_ignorable" -> Parameter.Text(pattern(ignorable)), "fold_cased" -> Parameter.Text(pattern(cased)))
  }
  val definitions: String =
    "(s -> translateUTF8(replaceAll(s, 'İ', 'i̇'), {fold_from:String}, {fold_to:String})) AS pg_simple, " +
    "(p -> if(match(p, {fold_ignorable:String}), 0, if(match(p, {fold_cased:String}), 2, 1))) AS pg_class, " +
    "((points, flags) -> arrayStringConcat(arrayMap((p, left_c, right_c) -> if(p != 'Σ', p, if(left_c = 2 AND right_c != 2, 'ς', 'σ')), points, " +
    "arrayPopBack(arrayPushFront(arrayFill(c -> c != 0, flags), 0)), arrayPopFront(arrayPushBack(arrayReverseFill(c -> c != 0, flags), 0))))) AS pg_sigma, " +
    "(s -> extractAll(s, '(?s).')) AS pg_points, " +
    "(p -> pg_sigma(p, arrayMap(c -> pg_class(c), p))) AS pg_context, " +
    "(s -> pg_simple(if(position(s, 'Σ') = 0, s, pg_context(pg_points(s))))) AS pg_fold"
}

/** A call-local, monotonic budget. Runtime-owned statements retain their bounds; no background reader survives
  * a refusal at a checkpoint. */
private[clickhouse] final class HintDeadline(statementLimit: FiniteDuration, monotonic: () => Long) {
  private val until = monotonic() + HintDeadline.CallLimit.toNanos
  private def elapsed(): Nothing = throw StorageFailure(StorageFailureClass.DeadlineExceeded, None, new java.util.concurrent.TimeoutException("expression hint deadline exceeded"))
  def check(): Unit = if (until - monotonic() <= 0L) elapsed()
  def remaining: FiniteDuration = {
    val millis = (until - monotonic()) / 1000000L
    // A sub-millisecond remainder cannot be passed to SnapshotQuery without extending the deadline.
    if (millis < 1L) elapsed()
    millis.millis.min(statementLimit)
  }
  def select[A](view: ReadView, query: SnapshotQuery)(decode: Record => A): Vector[A] = {
    val rows = view.select(query.copy(within = Some(remaining)))(decode)
    check()
    rows
  }
}
private[clickhouse] object HintDeadline {
  val CallLimit: FiniteDuration = 5.seconds
}

/** SQL over existing snapshot relations. In particular a head's revision is its exact `(id, revision)` key,
  * not the newest revision that happens to join its source. */
private[clickhouse] object ActivityProjections {
  import ChronicleKinds.{JobBy, Rev, SrcBy}

  private final val RevisionDigits = 10
  def revisionKey(id: String, revision: String): String = s"concat($id, '/', leftPad(toString($revision), $RevisionDigits, '0'))"
  def jsonText(json: String, field: String): String = s"JSONExtract($json, '$field', 'Nullable(String)')"
  def envelope(body: String): String = s"JSONExtractRaw($body, 'envelope')"
  def metadata(body: String): String = s"JSONExtractRaw(${envelope(body)}, 'metadata')"
  def source(body: String): String = s"JSONExtractRaw(${envelope(body)}, 'source')"
  def latest(body: String, info: String): String = s"coalesce(instant_order(${jsonText(body, "messageTime")}), " +
    s"instant_order(${jsonText(info, "endedAt")}), instant_order(${jsonText(info, "startedAt")}))"
  def namespace(body: String): String = s"JSONExtractString(${source(body)}, 'collectorNamespace')"

  final case class Plan(tables: List[SnapshotTable], ctes: List[String], parameters: List[(String, Parameter)]) {
    def query(select: String): SnapshotQuery = SnapshotQuery(s"SELECT * FROM (WITH ${ctes.mkString(", ")} $select)", tables, parameters, None)
  }
  private def admittedHeads(access: OwnerAccess.Relation): String = {
    val owner = access.raw(access.encoded("key"))
    s"visible_heads AS (SELECT substring(key, -36) AS sid, $owner AS owner_id, n1 AS head, ${revisionKey("sid", "head")} AS rev_key " +
      s"FROM head_index WHERE ${access.admission("key", indexed = false)})"
  }
  private def knownRevisions(keys: String): String = s"known_revisions AS (SELECT key, body FROM revision_index WHERE key IN ($keys))"

  def archive(access: OwnerAccess.Relation): Plan = Plan(List(access.table("head_index", SrcBy), SnapshotTable("revision_index", Rev.name, "")) ++ access.tables(indexed = false),
    List(admittedHeads(access), knownRevisions("SELECT rev_key FROM visible_heads"),
      "archive_heads AS (SELECT sid, owner_id, head, r.body AS revision_body FROM visible_heads AS h INNER JOIN known_revisions AS r ON h.rev_key = r.key)"), access.parameters)

  private def ownHeadKeys: String =
    s"visible_heads AS (SELECT substring(key, -36) AS sid, n1 AS head, ${revisionKey("sid", "head")} AS rev_key FROM head_index)"

  private def assignment(reports: List[(CollectorProgressUpdate, Instant)]): (String, List[(String, Parameter)]) = {
    // Longest literal match. With one namespace, two distinct matching reports cannot have the same length.
    val candidates = reports.map(_._1.collectorId).sortBy(id => -id.length).zipWithIndex.map { case (id, index) =>
      val parameter = s"collector_$index"
      (s"{$parameter:String}", parameter -> Parameter.Text(id))
    }
    val select = if (candidates.isEmpty) "ns" else {
      val ids = candidates.map(_._1).mkString("[", ",", "]")
      s"ifNull(nullIf(arrayFirst(c -> ns = c OR startsWith(ns, concat(c, '/')), $ids), ''), ns)"
    }
    select -> candidates.map(_._2)
  }
  private def headTables(owner: String): List[SnapshotTable] =
    List(SnapshotTable("head_index", SrcBy.name, SrcBy.prefix(owner)), SnapshotTable("revision_index", Rev.name, ""))
  def headCollectors(owner: String, reports: List[(CollectorProgressUpdate, Instant)]): Plan = {
    val (choose, args) = assignment(reports)
    Plan(headTables(owner), List(ownHeadKeys, knownRevisions("SELECT rev_key FROM visible_heads"),
      s"head_collectors AS (SELECT sid, head, ${namespace("r.body")} AS ns, $choose AS collector_id " +
        "FROM visible_heads AS h INNER JOIN known_revisions AS r ON h.rev_key = r.key)"), args)
  }

  def jobs(owner: String, profile: String, reports: List[(CollectorProgressUpdate, Instant)], assignCollector: Boolean): Plan = {
    val tables = headTables(owner) :+ SnapshotTable("job_index", JobBy.name, JobBy.prefix(owner))
    val owned = s"owned_jobs AS (SELECT substring(key, -36) AS jid, s2 AS sid, JSONExtractInt(body, 'revision') AS revision, ${revisionKey("sid", "revision")} AS rev_key, " +
      "JSONExtractString(body, 'profile') AS profile, n1 AS job_state, body AS job_body FROM job_index)"
    val target = "target_profile" -> Parameter.Text(profile)
    val comparison = "(revision = head AND profile = {target_profile:String}) AS is_current, (revision = head) AS revision_current"
    val ctes = List(ownHeadKeys, owned)
    if (!assignCollector) Plan(tables, ctes ++ List(knownRevisions("SELECT rev_key FROM owned_jobs"),
      s"activity_jobs AS (SELECT j.jid AS jid, j.sid AS sid, j.revision AS revision, j.profile AS profile, j.job_state AS job_state, j.job_body AS job_body, " +
        s"r.body AS revision_body, h.head AS head, '' AS collector_id, $comparison FROM owned_jobs AS j " +
        "INNER JOIN visible_heads AS h ON h.sid = j.sid INNER JOIN known_revisions AS r ON j.rev_key = r.key)"), List(target))
    else {
      val (choose, args) = assignment(reports)
      // A synthetic entry for each live head supplies its namespace even when it has no job. The revision key
      // semi-join covers both kinds of entry in one revision scan; the source partition attaches the namespace.
      val entries = "activity_entries AS (SELECT jid, sid, revision, rev_key, profile, job_state, job_body FROM owned_jobs UNION ALL " +
        "SELECT '', sid, head, rev_key, '', toInt64(0), '' FROM visible_heads)"
      val revisions = knownRevisions("SELECT rev_key FROM activity_entries")
      val joined = s"activity_joined AS (SELECT e.*, r.body AS revision_body, anyIf(${namespace("r.body")}, e.jid = '') OVER (PARTITION BY e.sid) AS ns, " +
        "maxIf(e.revision, e.jid = '') OVER (PARTITION BY e.sid) AS head FROM activity_entries AS e INNER JOIN known_revisions AS r ON e.rev_key = r.key)"
      Plan(tables, ctes ++ List(entries, revisions, joined,
        s"activity_jobs AS (SELECT *, $choose AS collector_id, $comparison FROM activity_joined WHERE jid != '' AND head > 0)"), args :+ target)
    }
  }
}

/** Expression hints keep a single snapshot of authorized candidates. SQL returns only fitting ordered values
  * and at most one marker for an omitted value, not head or job envelopes. */
final class ClickHouseExpressionHints private[clickhouse] (storage: ClickHouseStorage, activity: ClickHouseActivity, clock: Clock,
    monotonic: () => Long) extends ExpressionHintStore {
  private[clickhouse] def this(storage: ClickHouseStorage, activity: ClickHouseActivity, clock: Clock) = this(storage, activity, clock, () => System.nanoTime())
  import ActivityProjections.*
  import ChronicleKinds.{Pub, PubTag, User}
  private val received = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC)
  private val generatedTagFields: Set[HintField] = Set(HintField.Tag, HintField.Tags)
  private final case class Candidates(values: List[String], omitted: Boolean)
  private val empty = Candidates(Nil, false)
  private val ranking = Ordering.Tuple2(using TextOrder.codePoints, TextOrder.codePoints)

  private def describe(owner: String, body: String, last: String, field: HintField): String = field match {
    case HintField.User => owner
    case HintField.Project => jsonText(metadata(body), "project")
    case HintField.Branch => jsonText(metadata(body), "gitBranch")
    case HintField.Producer => jsonText(metadata(body), "producer")
    case HintField.Model => jsonText(metadata(body), "model")
    case HintField.YoloProfile =>
      val root = s"JSONExtractString(${source(body)}, 'discoveryRootId')"
      val name = s"substring($root, 6)"
      s"if(startsWith($root, 'yolo:') AND match($name, '^[A-Za-z0-9._-]+$$') AND $name NOT IN ('.', '..'), $name, NULL)"
    case HintField.Tag | HintField.Tags => s"arrayJoin(JSONExtract(${metadata(body)}, 'tags', 'Array(String)'))"
    case HintField.After | HintField.Before => last
    case _ => throw DomainError("internal", "unsupported description hint field")
  }

  /** Collapse oversized candidates to an omission marker *before* distinct/order. An omission does not consume an
    * output position, and must still be found when all fitting positions were filled by earlier values. */
  private def ordered(universe: String): String =
    s"SELECT DISTINCT if(omitted, '', assumeNotNull(value)) AS val, if(omitted, '', assumeNotNull(folded)) AS ord, omitted FROM " +
      s"(SELECT value, folded, NOT (length(value) BETWEEN 1 AND {literal_bytes:UInt64}) AS omitted FROM ($universe) " +
      "WHERE value IS NOT NULL AND startsWith(folded, {hint_prefix:String})) " +
      "ORDER BY omitted DESC, ord ASC, val ASC LIMIT {hint_lookahead:UInt64}"

  private def timed(plan: Plan): Plan = plan.copy(ctes = plan.ctes :+ ActivityTimeSql.definitions, parameters = plan.parameters ++ ActivityTimeSql.parameters)

  private def params(folded: String, limit: Int): List[(String, Parameter)] = List("hint_prefix" -> Parameter.Text(folded),
    "literal_bytes" -> Parameter.Whole(ExpressionHintBounds.literalBytes.toLong), "hint_lookahead" -> Parameter.Whole(limit.toLong + 1L))

  private def selected(view: ReadView, plan: Plan, universe: String, folded: String, limit: Int, deadline: HintDeadline): Candidates = {
    val sql = plan.copy(ctes = plan.ctes :+ ActivityFoldSql.definitions, parameters = plan.parameters ++ params(folded, limit) ++ ActivityFoldSql.parameters)
    val rows = deadline.select(view, sql.query(s"SELECT /* Expression hint candidates */ val, toUInt8(omitted) AS omitted FROM (${ordered(s"SELECT value, pg_fold(ifNull(value, '')) AS folded FROM ($universe)")}) ORDER BY omitted DESC, ord, val"))(r => r.text("val") -> (r.whole("omitted") != 0L))
    Candidates(rows.collect { case (value, false) => value }.take(limit).toList, rows.exists(_._2))
  }

  private def published(view: ReadView, access: OwnerAccess.Relation, folded: String, limit: Int, deadline: HintDeadline): Candidates = {
    if (!access.shared && !access.own.allowed) return empty
    val admitted = access.admission("key", indexed = true)
    val stale = s"a1[${PubRow.Current}] = '0' AND a1[${PubRow.Retired}] = '0'"
    val tables = List(access.table("tags", PubTag), access.table("pub", Pub)) ++ access.tables(indexed = true)
    val universe = s"SELECT candidate_tag.1 AS value, candidate_tag.2 AS folded FROM (SELECT arrayJoin(arrayZip(arraySlice(a1, 1, n1), arraySlice(a2, 1, n1))) AS candidate_tag FROM tags WHERE $admitted)"
    val query = SnapshotQuery(s"SELECT * FROM (WITH (SELECT countIf($stale) FROM pub WHERE $admitted) AS stale " +
      s"SELECT toUInt8(0) AS fact, val, toUInt8(omitted) AS omitted, toUInt64(0) AS stale_count FROM (${ordered(universe)}) AS fitting_and_omissions UNION ALL " +
      "SELECT toUInt8(1), '', toUInt8(0), stale) AS `published tags`", tables, access.parameters ++ params(folded, limit), None)
    val rows = deadline.select(view, query)(r => (r.whole("fact"), r.text("val"), r.whole("omitted"), r.whole("stale_count")))
    Check(rows.count(_._1 == 1L) == 1, "projection", "hint projection missing")
    Check(rows.forall(_._4 == 0L), "unavailable", "a visible publication is not in the current passage format")
    val values = rows.collect { case (0L, value, 0L, _) => value }.sortBy(v => TextFold.fold(v) -> v)(using ranking).take(limit).toList
    Candidates(values, rows.exists(_._3 != 0L))
  }

  private def finish(now: Instant, one: Candidates, other: Candidates, limit: Int): HintValues =
    HintValues(now, (one.values ++ other.values).distinct.sortBy(v => TextFold.fold(v) -> v)(using ranking).take(limit), one.omitted || other.omitted)

  /** Only report times use the fixed six-digit receipt format, including trailing zeros. */
  private def local(values: Iterator[String], folded: String, limit: Int, deadline: HintDeadline): Candidates = {
    val best = scala.collection.mutable.TreeSet.empty[(String, String)](using ranking)
    var omitted = false
    values.foreach { value =>
      deadline.check()
      val key = TextFold.fold(value)
      if (key.startsWith(folded)) {
        val bytes = value.getBytes(UTF_8).length
        if (bytes == 0 || bytes > ExpressionHintBounds.literalBytes) omitted = true
        else { best += key -> value; if (best.size > limit) best.remove(best.last) }
      }
    }
    Candidates(best.iterator.map(_._2).toList, omitted)
  }

  def read(reader: String, target: ExpressionHintTarget, field: Option[HintField], prefix: String, limit: Int): HintValues = {
    val deadline = new HintDeadline(storage.limits.admittedStatement, monotonic)
    val now = clock.instant()
    val folded = TextFold.fold(prefix)
    deadline.check()
    val answer = field match {
      case None =>
        storage.reading { view =>
          deadline.check()
          Check(Users.get(view, reader).exists(_.enabled), "unauthorized", "reader disabled")
        }
        finish(now, empty, empty, limit)
      case Some(selectedField) => target match {
        case _: ExpressionHintTarget.Archive =>
          def archive(view: ReadView): (HintValues, Long) = {
            deadline.check()
            Check(Keys.fits(reader), "unauthorized", "reader disabled")
            val found = Reads.all(view, Vector(User.name -> User.key(reader), ChronicleKinds.Epoch.name -> ChronicleKinds.IndexingKey, OwnerAccess.preference(reader)),
              Vector(OwnerAccess.firstGroups(reader).copy(limit = 1)))
            deadline.check()
            Check(found.rows(0).map(UserRow.value).exists(_.enabled), "unauthorized", "reader disabled")
            val access = OwnerAccess.Relation(reader, found.ranges(0).nonEmpty, OwnerAccess.indexing(found.rows(2), storage.indexingPolicy), storage.indexingPolicy)
            val tags = if (generatedTagFields(selectedField)) published(view, access, folded, limit, deadline) else empty
            val date = selectedField == HintField.After || selectedField == HintField.Before
            val last = if (date) s"instant_text(${latest("revision_body", metadata("revision_body"))})" else "NULL"
            val value = describe("owner_id", "revision_body", last, selectedField)
            val plan = ActivityProjections.archive(access)
            val own = selected(view, if (date) timed(plan) else plan, s"SELECT $value AS value FROM archive_heads", folded, limit, deadline)
            deadline.check()
            finish(now, own, tags, limit) -> found.rows(1).map(EpochRow.value).getOrElse(Epochs.indexing(view))
          }
          if (generatedTagFields(selectedField)) storage.indexed(archive) else storage.reading(view => archive(view)._1)
        case _: ExpressionHintTarget.ActivityCollectors => activity.hintReading(reader, deadline) { (view, _, reports) =>
          val result = selectedField match {
            case HintField.Collector =>
              val fromHeads = selected(view, headCollectors(reader, reports), "SELECT collector_id AS value FROM head_collectors", folded, limit, deadline)
              finish(now, fromHeads, local(reports.iterator.map(_._1.collectorId), folded, limit, deadline), limit)
            case HintField.After | HintField.Before => finish(now, local(reports.iterator.map(report => received.format(report._2)), folded, limit, deadline), empty, limit)
            case _ => throw DomainError("internal", "unsupported collector hint field")
          }
          result
        }
        case ExpressionHintTarget.ActivityJobs(scope, collector) => activity.hintReading(reader, deadline) { (view, viewer, reports) =>
          val date = selectedField == HintField.After || selectedField == HintField.Before
          val value = selectedField match {
            case HintField.After | HintField.Before => s"instant_text(${latest("revision_body", metadata("revision_body"))})"
            case HintField.Collector => "collector_id"
            case HintField.Profile => "profile"
            case HintField.Reason => jsonText("job_body", "error")
            case _ => describe("{hint_owner:String}", "revision_body", "NULL", selectedField)
          }
          val scopeSql = scope match {
            case ActivityJobScope.All => "1"
            case ActivityJobScope.Current => "is_current"
            case ActivityJobScope.Historical => "NOT is_current"
          }
          val plan = jobs(reader, viewer.profile, reports, assignCollector = collector.nonEmpty || selectedField == HintField.Collector)
          val restricted = plan.copy(parameters = plan.parameters ++ Option.when(selectedField == HintField.User)("hint_owner" -> Parameter.Text(reader)) ++
            collector.map("hint_collector" -> Parameter.Text(_)))
          val where = scopeSql + collector.fold("")(_ => " AND collector_id = {hint_collector:String}")
          finish(now, selected(view, if (date) timed(restricted) else restricted, s"SELECT $value AS value FROM activity_jobs WHERE $where", folded, limit, deadline), empty, limit)
        }
      }
    }
    deadline.check()
    answer
  }
}
