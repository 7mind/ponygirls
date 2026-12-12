package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.{Clock, Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, Record, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** The rows of a table of a unit's state, read whole however many they are: statement after statement in the order
  * of the keys, each from where the one before ended. A statement answers the longest run of rows whose keys and
  * bodies measure at most `bytes` together (512 bytes a row, its key and its body: a key holds an owner's id, which
  * may be long), never fewer than one and at most `rows`. A row measures at most a sixth of what the engine answers
  * ([[StorageLimits.rowBytes]]), so with that for `bytes` no statement's answer exceeds the engine's bound, whatever
  * the table holds. All of them are statements of one unit: one state, and one unit's duration (the engine ends a
  * unit's snapshot that long after its opening read, 60 s in production: a statement sent later fails
  * `unit-too-long`).
  *
  * `within`: the time bound of each statement, which its caller states. With one, the server ends a statement that
  * has run that long and the read fails `unit-too-long`, which the storage hands on as `DeadlineExceeded`; with
  * None a statement has the engine's bound of every statement (20 s in production) and fails `Unavailable` after
  * it. */
private[clickhouse] object Paged {
  val Rows = 10000
  def all[A](view: ReadView, table: SnapshotTable, columns: String, bytes: Long, within: Option[FiniteDuration], rows: Int = Rows)(decode: Record => A): Vector[A] = {
    val found = Vector.newBuilder[A]
    var after = ""
    var more = true
    while (more) {
      val page = view.select(SnapshotQuery(s"SELECT key, $columns, toUInt64(seen) AS seen FROM (SELECT key, $columns, sum(toInt64(length(body)) + toInt64(length(key)) + 512) OVER (ORDER BY key ASC ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS total, " +
        s"row_number() OVER (ORDER BY key ASC) AS place, count() OVER () AS seen FROM (SELECT key, body, s1, s2, n1, n2, t1, a1, a2 FROM ${table.name} WHERE key > {after:String} ORDER BY key ASC LIMIT {most:UInt64})) " +
        "WHERE total <= {bytes:Int64} OR place = 1 ORDER BY key ASC", List(table), List("after" -> Parameter.Text(after), "most" -> Parameter.Whole(rows.toLong), "bytes" -> Parameter.Whole(bytes)), within))(record =>
        (record.text("key"), decode(record), record.whole("seen")))
      found ++= page.map(_._2)
      // The table ends where a statement answers every row it saw, and saw fewer than it may see.
      more = page.nonEmpty && !(page.size.toLong == page.head._3 && page.head._3 < rows)
      page.lastOption.foreach(last => after = last._1)
    }
    found.result()
  }
}

/** Admits the actual directory, in the same unit, before obtaining any directory bodies. Numeric work is separate
  * from transport's envelope limit: the latter governs each fetch, not the retained directory. */
private[clickhouse] object ActivityDirectory {
  val Rows = 6144L
  val Bytes = 4L * 1024L * 1024L
  private val ArrayItemBytes = 16L
  def reportTable(owner: String): SnapshotTable = SnapshotTable("report_index", ChronicleKinds.Collector.name, ChronicleKinds.Collector.prefix(owner))
  def admit(view: ReadView, tables: List[SnapshotTable], budget: Long, deadline: Option[HintDeadline]): Unit = {
    def contribution(table: SnapshotTable): String = s"SELECT count() AS rows, sum(toUInt128(length(key)) + length(body) + length(s1) + length(s2) + " +
      s"arraySum(arrayMap(x -> length(x) + $ArrayItemBytes, a1)) + arraySum(arrayMap(x -> length(x) + $ArrayItemBytes, a2)) + ${Measure.deletion(table.kind, "")}) AS bytes FROM ${table.name}"
    val query = SnapshotQuery(s"SELECT toUInt64(least(sum(rows), ${Rows + 1L})) AS rows, toUInt64(least(sum(bytes), ${Bytes + 1L})) AS bytes FROM (${tables.map(contribution).mkString(" UNION ALL ")}) AS `activity directory preflight`", tables, Nil)
    val decode = (row: Record) => row.whole("rows") -> row.whole("bytes")
    val (rows, bytes) = deadline.fold(view.select(query)(decode))(_.select(view, query)(decode)).head
    Check(rows <= Rows && bytes <= budget.min(Bytes), "read-budget", "Activity directory exceeds its row or byte budget")
  }
  def reports(view: ReadView, owner: String, budget: Long, deadline: Option[HintDeadline]): List[(CollectorProgressUpdate, Instant)] = {
    admit(view, List(reportTable(owner)), budget, deadline)
    readReports(view, owner, deadline)
  }
  def readReports(view: ReadView, owner: String, deadline: Option[HintDeadline]): List[(CollectorProgressUpdate, Instant)] = {
    def page(after: Option[String]): Vector[ponygirls.clickhouse.Row] = {
      deadline.foreach(_.check())
      view.range(ChronicleKinds.Collector.page(owner)(after, Collectors.PageRows))
    }
    val rows = Iterator.iterate(page(None))(previous => if (previous.size < Collectors.PageRows) Vector.empty else page(Some(previous.last.key)))
      .takeWhile(_.nonEmpty).flatten.map(CollectorRow.value).map(row => row.report -> row.received).toList
    deadline.foreach(_.check())
    rows
  }
}

/** Decimal seconds ordered as Java Instants (not DateTime64, which rejects extended years and loses precision at
  * the ends of its range). The stored message time and receipt are canonical, but metadata may have a timezone,
  * fractional seconds, or no parseable time at all. */
private[clickhouse] object ActivityTimeSql {
  private val pattern = "^([+-]?[0-9]{4,10})-([0-9]{2})-([0-9]{2})[Tt]([0-9]{2}):([0-9]{2}):([0-9]{2})(?:[.]([0-9]{0,9}))?([Zz]|[+-][0-9]{2}:[0-9]{2}(?::[0-9]{2})?)$"
  val parameters: List[(String, Parameter)] = List("instant_pattern" -> Parameter.Text(pattern))
  val definitions: String =
    "(y -> (y % 4 = 0 AND (y % 100 != 0 OR y % 400 = 0))) AS leap_year, " +
    "(y -> intDiv(y - 1, 4) - intDiv(y - 1, 100) + intDiv(y - 1, 400) - toInt64(y <= 0 AND (y - 1) % 4 != 0) + " +
    "toInt64(y <= 0 AND (y - 1) % 100 != 0) - toInt64(y <= 0 AND (y - 1) % 400 != 0)) AS prior_leaps, " +
    "((y, m, d) -> (y - 1970) * 365 + prior_leaps(y) - prior_leaps(1970) + [0,31,59,90,120,151,181,212,243,273,304,334][m] + " +
    "toInt64(m > 2 AND leap_year(y)) + d - 1) AS civil_days, " +
    "((y, m) -> [31,28,31,30,31,30,31,31,30,31,30,31][m] + toInt64(m = 2 AND leap_year(y))) AS days_in_month, " +
    // The local date can be outside Instant's UTC year range even when the offset-adjusted second is valid.
    s"((seconds, ns) -> if(seconds BETWEEN ${Instant.MIN.getEpochSecond} AND ${Instant.MAX.getEpochSecond}, " +
    "toDecimal128(seconds, 9) + toDecimal128(concat('0.', substring(toString(ns), 2)), 9), NULL)) AS bounded_instant, " +
    "((y, m, d, h, mi, s, ns, z, yh, zh, zm, zs) -> if(" +
    "(length(yh) = 4 OR startsWith(yh, '-') AND y < 0 OR startsWith(yh, '+') AND length(yh) > 5) " +
    "AND m BETWEEN 1 AND 12 AND d BETWEEN 1 AND days_in_month(y, m) AND mi < 60 " +
    "AND ((h < 24 AND s < 60) OR (h = 24 AND mi = 0 AND s = 0 AND ns = 1000000000) OR (h = 23 AND mi = 59 AND s = 60)) " +
    "AND ((zh < 18 AND zm < 60 AND zs < 60) OR (zh = 18 AND zm = 0 AND zs = 0)), " +
    "bounded_instant(civil_days(y,m,d) * 86400 + h*3600 + mi*60 + least(s, 59) - if(startsWith(z,'-'), -1, 1) * (zh*3600 + zm*60 + zs), ns), NULL)) AS parsed_instant, " +
    // The fractional substring is left-padded by its source spelling, then passed as nanoseconds to the converter.
    "(a -> if(empty(a), NULL, parsed_instant(toInt64OrZero(a[1]), toInt64OrZero(a[2]), toInt64OrZero(a[3]), toInt64OrZero(a[4]), " +
    "toInt64OrZero(a[5]), toInt64OrZero(a[6]), toInt64OrZero(concat('1', rightPad(a[7], 9, '0'))), a[8], a[1], " +
    "toInt64OrZero(substring(a[8], 2, 2)), toInt64OrZero(substring(a[8], 5, 2)), toInt64OrZero(substring(a[8], 8, 2))))) AS unchecked_instant, " +
    "(x -> unchecked_instant(extractGroups(ifNull(x, ''), {instant_pattern:String}))) AS instant_order, " +
    "((x,d) -> intDiv(x,d) - toInt64(x < 0 AND x % d != 0)) AS floor_div, " +
    "((z,era) -> z - era * 146097) AS day_in_era, " +
    "(d -> intDiv(d - intDiv(d,1460) + intDiv(d,36524) - intDiv(d,146096),365)) AS year_in_era, " +
    "((d,y) -> d - (365*y + intDiv(y,4) - intDiv(y,100))) AS march_day, " +
    "(d -> intDiv(5*d + 2,153)) AS march_month, " +
    "((d,m) -> d - intDiv(153*m + 2,5) + 1) AS civil_day, " +
    "(m -> m + if(m < 10, 3, -9)) AS civil_month, " +
    "(x -> leftPad(toString(x), 2, '0')) AS digits, " +
    "(y -> concat(multiIf(y < 0, '-', y > 9999, '+', ''), leftPad(toString(abs(y)), greatest(4,length(toString(abs(y)))), '0'))) AS year_text, " +
    "(ns -> if(ns = 0, '', concat('.', substring(leftPad(toString(ns),9,'0'), 1, multiIf(ns % 1000000 = 0, 3, ns % 1000 = 0, 6, 9))))) AS fraction_text, " +
    "(rows -> arrayMap(x -> concat(year_text(x.1*400+x.2+toInt64(x.4>=10)), '-', digits(civil_month(x.4)), '-', digits(civil_day(x.3,x.4)), " +
    "'T', digits(intDiv(x.5,3600)), ':', digits(intDiv(x.5,60)%60), ':', digits(x.5%60), fraction_text(x.6), 'Z'), rows)) AS render_civil, " +
    "(rows -> arrayMap(x -> (x.1,x.2,x.3,march_month(x.3),x.4,x.5), rows)) AS add_month, " +
    "(rows -> arrayMap(x -> (x.1,x.2,march_day(x.3,x.2),x.4,x.5), rows)) AS add_day, " +
    "(rows -> arrayMap(x -> (x.1,year_in_era(x.2),x.2,x.3,x.4), rows)) AS add_year, " +
    "(rows -> arrayMap(x -> (x.1,day_in_era(x.2,x.1),x.3,x.4), rows)) AS add_day_in_era, " +
    "(rows -> arrayMap(x -> (floor_div(x.1,146097),x.1,x.2,x.3), rows)) AS add_era, " +
    "(rows -> arrayMap(x -> (floor_div(x.1,86400)+719468,x.1-floor_div(x.1,86400)*86400,x.2), rows)) AS add_days, " +
    "(rows -> arrayMap(x -> (toInt64(floor(x)),toInt64((x-floor(x))*1000000000)), rows)) AS split_seconds, " +
    "(x -> if(isNull(x), NULL, render_civil(add_month(add_day(add_year(add_day_in_era(add_era(add_days(split_seconds([ifNull(x,0)]))))))))[1])) AS instant_text"
}

/** SQL selection at the snapshot. The sort domains are those validated by ActivityCursor; ties always ascend
  * by the identity of the row and NULL is last in both directions. Count before seeking, including the empty tail. */
private[clickhouse] object ActivitySelection {
  import ActivityProjections.*
  final case class Sort(key: String, kind: ActivityPositionKind, nullable: Boolean) {
    def cursor: ActivityOrder = ActivityOrder("", kind, nullable)
  }
  final class Params(prefix: String) {
    private val values = scala.collection.mutable.ArrayBuffer.empty[(String, Parameter)]
    def text(value: String): String = {
      val name = s"${prefix}_${values.size}"
      values += name -> Parameter.Text(value)
      s"{$name:String}"
    }
    def instant(value: Instant): String = s"toDecimal128(${text(ArchiveProjection.timestampOrder(value))}, 9)"
    def parameters: List[(String, Parameter)] = values.toList
  }
  def expression[P](ast: BooleanExpression[P], term: String => String, field: P => String): String = ast match {
    case BooleanExpression.True => "1"
    case BooleanExpression.Text(value) => term(value)
    case BooleanExpression.Field(predicate) => field(predicate)
    case BooleanExpression.And(a, b) => s"(${expression(a, term, field)} AND ${expression(b, term, field)})"
    case BooleanExpression.Or(a, b) => s"(${expression(a, term, field)} OR ${expression(b, term, field)})"
    case BooleanExpression.Not(child) => s"NOT (${expression(child, term, field)})"
  }
  def folded(value: String): String = s"pg_fold(ifNull($value, ''))"
  def equalsFold(value: String, expected: String, params: Params): String =
    s"isNotNull($value) AND ${folded(value)} = ${params.text(TextFold.fold(expected))}"
  def contains(values: String, wanted: String, params: Params): String =
    s"arrayExists(v -> isNotNull(v) AND position(${folded("v")}, ${params.text(TextFold.fold(wanted))}) > 0, $values)"
  def withFunctions(plan: Plan): Plan = plan.copy(ctes = plan.ctes ++ List(ActivityFoldSql.definitions, ActivityTimeSql.definitions),
    parameters = plan.parameters ++ ActivityFoldSql.parameters ++ ActivityTimeSql.parameters)

  def seek(after: Option[ActivityPosition], sort: Sort, direction: SortDirection, identity: String, p: Params): String = after.fold("1") { a =>
    val id = p.text(a.id)
    a.value match {
      case None => s"(isNull(order_key) AND $identity > $id)"
      case Some(value) =>
        val parameter = p.text(value)
        val key = sort.kind match {
          case ActivityPositionKind.Time => s"toDecimal128($parameter, 9)"
          case ActivityPositionKind.Count => s"toInt64($parameter)"
          case _ => parameter
        }
        val cmp = if (direction == SortDirection.Asc) ">" else "<"
        s"(isNull(order_key) OR order_key $cmp $key OR (order_key = $key AND $identity > $id))"
    }
  }
  def direction(direction: SortDirection): String = if (direction == SortDirection.Asc) "ASC" else "DESC"

  def state(allowed: Boolean, epoch: Long): String =
    s"(job_state = 1 AND (${if (allowed) "0" else "1"} OR JSONExtractInt(job_body, 'indexingEpoch') != $epoch))"
  def jobFields(allowed: Boolean, epoch: Long, at: Instant, p: Params, needsTimeText: Boolean): String = {
    val now = p.instant(at)
    s"${state(allowed, epoch)} AS parked, if(parked, 0, job_state) AS shown_state, " +
      s"if(parked, NULL, ${ClickHouseJobTimes.bodySql("job_body", "until")}) AS lease_us, " +
      "toDecimal128(lease_us, 9) / 1000000 AS lease_time, " +
      s"multiIf(isNull(lease_us), 'unleased', shown_state != 1, 'inactive', lease_time > $now, 'active', 'expired') AS lease_state, " +
      "if(parked, greatest(JSONExtractInt(job_body, 'attempts') - 1, 0), JSONExtractInt(job_body, 'attempts')) AS attempts, " +
      "if(parked, 0, JSONExtractInt(job_body, 'completed')) AS completed, if(parked, NULL, JSONExtract(job_body, 'total', 'Nullable(Int64)')) AS total_windows, " +
      "arrayElement(['queued','running','failed','complete'], shown_state + 1) AS state_key, " +
      "multiIf(is_current, 'current', revision_current, 'obsoleteprofile', profile = {target_profile:String}, 'supersededrevision', 'supersededrevisionandprofile') AS class_key, " +
      s"${jsonText("job_body", "error")} AS reason, ${metadata("revision_body")} AS info, ${source("revision_body")} AS source_info, " +
      s"JSONExtractString(info, 'title') AS title, ${jsonText("info", "project")} AS project, ${jsonText("info", "gitBranch")} AS branch, " +
      s"JSONExtractString(info, 'producer') AS producer, ${jsonText("info", "model")} AS model, JSONExtract(info, 'tags', 'Array(String)') AS tags, " +
      s"JSONExtractString(source_info, 'format') AS source_format, isNotNull(${jsonText("source_info", "subagentId")}) AS subagent, " +
      "JSONExtractString(source_info, 'discoveryRootId') AS root_id, substring(root_id, 6) AS root_name, " +
      "if(startsWith(root_id, 'yolo:') AND match(root_name, '^[A-Za-z0-9._-]+$') AND root_name NOT IN ('.','..'), root_name, NULL) AS yolo_profile, " +
      s"${latest("revision_body", "info")} AS last_time" + (if (needsTimeText) ", instant_text(last_time) AS last_text" else "")
  }

  def filterJob(owner: String, q: ActivityJobsQuery, ast: BooleanExpression[ActivityJobPredicate], p: Params): String = {
    def equal(field: String, value: String): String = s"ifNull($field = ${p.text(value)}, 0)"
    def foldEq(field: String, value: String): String = s"(${equalsFold(field, value, p)})"
    def predicate(term: ActivityJobPredicate): String = term match {
      case ActivityJobPredicate.Source(filter) => filter match {
        case ArchivePredicate.User(value) => if (value == owner) "1" else "0"
        case ArchivePredicate.Tag(value) => s"arrayExists(t -> ${folded("t")} = ${p.text(TextFold.fold(value))}, tags)"
        case ArchivePredicate.Project(value) => foldEq("project", value)
        case ArchivePredicate.Branch(value) => foldEq("branch", value)
        case ArchivePredicate.Producer(value) => foldEq("producer", value)
        case ArchivePredicate.Model(value) => foldEq("model", value)
        case ArchivePredicate.YoloProfile(value) => equal("yolo_profile", value)
        case ArchivePredicate.Format(value) => equal("source_format", value.toString)
        case ArchivePredicate.Agent(value) => if (value == AgentKind.Subagent) "subagent" else "NOT subagent"
        case ArchivePredicate.Status(value) => equal("state_key", TextFold.fold(value.toString))
        case ArchivePredicate.After(value) => s"ifNull(last_time >= ${p.instant(value)}, 0)"
        case ArchivePredicate.Before(value) => s"ifNull(last_time < ${p.instant(value)}, 0)"
      }
      case ActivityJobPredicate.Collector(value) => equal("collector_id", value)
      case ActivityJobPredicate.Profile(value) => equal("profile", value)
      case ActivityJobPredicate.Classification(value) => equal("class_key", TextFold.fold(value.toString))
      case ActivityJobPredicate.Reason(value) => foldEq("reason", value)
      case ActivityJobPredicate.Lease(value) => equal("lease_state", TextFold.fold(value.toString))
    }
    val scope = q.scope match {
      case ActivityJobScope.All => "1"
      case ActivityJobScope.Current => "is_current"
      case ActivityJobScope.Historical => "NOT is_current"
    }
    val textFields = "arrayConcat([jid,sid,collector_id,state_key,toString(revision),profile,toString(attempts),toString(completed),class_key,lease_state,title,producer,source_format,toString(total_windows),reason,last_text,project,branch,model], tags)"
    val collector = q.collectorId.map(value => s" AND ${equal("collector_id", value)}").getOrElse("")
    s"$scope$collector AND (${expression(ast, value => contains(textFields, value, p), predicate)})"
  }

  def jobs(sort: ActivityJobSort): Sort = {
    import ActivityPositionKind.*
    sort match {
      case ActivityJobSort.LastTimestamp => Sort("last_time", Time, true)
      case ActivityJobSort.Title => Sort(folded("title"), RevisionText, false)
      case ActivityJobSort.Collector => Sort("collector_id", Text, false)
      case ActivityJobSort.State => Sort("state_key", State, false)
      case ActivityJobSort.Revision => Sort("revision", Count, false)
      case ActivityJobSort.Profile => Sort("profile", Text, false)
      case ActivityJobSort.Attempts => Sort("attempts", Count, false)
      case ActivityJobSort.CompletedWindows => Sort("completed", Count, false)
      case ActivityJobSort.TotalWindows => Sort("total_windows", Count, true)
      case ActivityJobSort.LeaseExpiresAt => Sort("lease_time", Time, true)
      case ActivityJobSort.LeaseState => Sort("lease_state", Lease, false)
      case ActivityJobSort.Reason => Sort("if(isNull(reason), NULL, pg_fold(assumeNotNull(reason)))", Text, true)
      case ActivityJobSort.Classification => Sort("class_key", Classification, false)
      case ActivityJobSort.JobId => Sort("jid", Uuid, false)
      case ActivityJobSort.SessionId => Sort("sid", Uuid, false)
    }
  }
}

/** The claim rules over the unfinished index only. The older-row window keeps the newest blocker of each
  * source/profile; the rank is an exact prefix count of candidates, not an ordering of the selected page. */
private[clickhouse] object ActivityQueueProjection {
  import ActivityProjections.Plan
  import ChronicleKinds.{Job, JobQ, SrcBy, Target, User}
  import ponygirls.auth.IndexingPolicy
  import ponygirls.auth.clickhouse.IndexingPreferenceLayout
  def directory: List[SnapshotTable] = {
    val preferences = OwnerAccess.preferenceRows(None)
    List(SnapshotTable("queue_users", User.name, ""), SnapshotTable("queue_targets", Target.name, ""),
      SnapshotTable("queue_preferences", preferences.kind, preferences.prefix))
  }
  def plan(viewer: QueueSnapshot.Owner, order: ActivityClaimOrderView, knownProfiles: Set[String], now: Instant, policy: IndexingPolicy): Plan = {
    val p = new ActivitySelection.Params("queue")
    val at = s"toDecimal128(${p.text(ArchiveProjection.timestampOrder(now))}, 9)"
    val executed = if (knownProfiles.isEmpty) "0" else knownProfiles.toList.sorted.map(p.text).mkString("queue_profile IN (", ",", ")")
    val access = OwnerAccess.Relation(viewer.id, true, Ingest.Indexing(viewer.allowed, viewer.indexingEpoch), policy)
    val policyDefault = if (policy.defaultEnabled) "1" else "0"
    val encodedOwner = "if(queue_owner = '', '%', replaceAll(replaceAll(queue_owner, '%', '%25'), '/', '%2F'))"
    val preference = access.preferenceEpoch("owner_key")
    val largeReason = order.mode match {
      case ClaimOrderMode.SourceId => "AwaitingLargePermit"
      case ClaimOrderMode.Waiting(_, _) => "AwaitingLargeLane"
    }
    val ranks = order.mode match {
      case ClaimOrderMode.SourceId =>
        val ranked = if (order.lanes <= 1) "candidate" else s"candidate AND (sized OR total_windows > ${LargeJobs.windows})"
        s"if($ranked, toInt64(sum(toInt64(candidate)) OVER (ORDER BY queue_owner, source_id, claim_id ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW)) - 1, -1)"
      case ClaimOrderMode.Waiting(_, _) =>
        "if(candidate AND preferred != '', toInt64(sum(toInt64(candidate)) OVER (PARTITION BY preferred ORDER BY isNull(waiting_us), waiting_us, source_id, claim_id ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW)) - 1, -1)"
    }
    val zeroIsAmbiguous = s"t1 = 0 AND (n1 = 1 OR $at < 0)"
    val reasons = ActivityQueueSql.reasonOrder.map(reason => s"'$reason'").mkString("[", ",", "]")
    val tables = directory ++ List(SnapshotTable("unfinished_index", JobQ.name, ""), SnapshotTable("queue_source_index", SrcBy.name, ""), SnapshotTable("queue_job_index", Job.name, ""))
    val ctes = List(
      "queue_sources AS (SELECT key, n1 AS queue_head FROM queue_source_index)",
      "queue_authority AS (SELECT t.key AS target_owner, t.s1 AS target_profile, JSONExtractBool(u.body, 'enabled') AS enabled FROM queue_targets AS t INNER JOIN queue_users AS u ON t.key = u.key)",
      s"queue_choices AS (SELECT key, (${IndexingPreferenceLayout.Enabled}) AS choice_enabled, n1 AS indexing_epoch FROM queue_preferences)",
      s"queue_zero_lease AS (SELECT key, ifNull(toString(${ClickHouseJobTimes.bodySql("body", "until")}), '') AS epoch_us FROM queue_job_index " +
        s"WHERE key IN (SELECT key FROM unfinished_index WHERE $zeroIsAmbiguous))",
      s"queue_joined AS (SELECT q.key AS claim_id, q.a1[1] AS source_id, q.s1 AS queue_owner, s.queue_head AS queue_head, q.s2 AS queue_profile, q.n2 AS queue_revision, q.n1 AS queue_state, " +
        s"q.a1[2] AS bulk_class, ${ClickHouseJobTimes.waitSql("q.a1[3]")} AS waiting_us, toInt64OrNull(q.a1[4]) AS total_windows, toInt64OrZero(q.a1[5]) AS attempts, " +
        s"toInt64OrZero(q.a1[6]) AS attempt_epoch, $encodedOwner AS owner_key, d.target_profile AS queue_target, d.enabled AS owner_enabled, " +
        s"if(c.key = '', $policyDefault, ifNull(c.choice_enabled, $policyDefault)) AS indexing_on, c.indexing_epoch AS policy_epoch, " +
        s"if(q.t1 = 0, toDecimal128(toInt64OrNull(z.epoch_us), 9) / 1000000, toDecimal128(q.t1, 9) / 1000000) AS lease_time " +
        "FROM unfinished_index AS q INNER JOIN queue_sources AS s ON concat(owner_key,'/',q.a1[1]) = s.key " +
        s"LEFT JOIN queue_authority AS d ON owner_key = d.target_owner LEFT JOIN queue_choices AS c ON $preference = c.key " +
        "LEFT JOIN queue_zero_lease AS z ON q.key = z.key)",
      s"queue_flags AS (SELECT *, queue_state = 1 AS running, running AND ifNull(lease_time > $at, 0) AS leased, " +
        "running AND attempt_epoch != policy_epoch AS invalidated, queue_revision = queue_head AND queue_profile = queue_target AS current_job, " +
        s"($executed) AS executed, (queue_state = 0 AND total_windows IS NOT NULL) AS sized, " +
        s"ifNull(lease_time > $at, 0) AS held, (invalidated OR attempts < ${Jobs.attemptLimit} AND " +
        s"if(running, ifNull(lease_time < $at, 0), NOT held)) AS claimable, " +
        "maxIf(queue_revision, running AND leased AND attempt_epoch >= policy_epoch AND queue_revision < queue_head) " +
        "OVER (PARTITION BY source_id, queue_profile) AS older FROM queue_joined)",
      s"queue_reasons AS (SELECT *, (owner_enabled AND indexing_on AND executed AND current_job AND claimable AND older = 0) AS candidate, " +
        s"if(sized, 'sized', bulk_class) AS preferred, multiIf(NOT current_job, '', NOT indexing_on, 'IndexingOff', NOT executed, 'ProfileNotRun', " +
        s"invalidated, 'AwaitingReclaim', leased, '', running AND isNull(lease_time), 'RunningWithoutLease', running AND attempts >= ${Jobs.attemptLimit}, 'LeaseExhaustedPending', " +
        s"running, 'LeaseExpiredAwaitingReclaim', held, 'Held', older > 0, 'BlockedByOlderRevision', sized, '$largeReason', claimable, 'Queued', '') AS waiting FROM queue_flags)",
      s"queue_ranked AS (SELECT claim_id, queue_owner, waiting, waiting_us, bulk_class, current_job, running, leased, older, candidate, " +
        s"indexOf($reasons, waiting) AS reason_ordinal, $ranks AS rank FROM queue_reasons)")
    Plan(tables, ctes, p.parameters)
  }
}

/** Activity reads the ordinary rows and the queue at one snapshot, with a second epoch check where indexed
  * results can be reported. The server counts before seeking and sends only identifiers for a page and lookahead;
  * the store fetches the selected job descriptions at that same snapshot. */
final class ClickHouseActivity private[clickhouse] (storage: ClickHouseStorage, catalog: IndexProfileCatalog, order: ActivityClaimOrderView, clock: Clock) extends ActivityIndex {
  import ChronicleKinds.{Collector, JobBy, Profile, Rev, Src, SrcBy, Target, User}
  private def instant(us: Long): Instant = ClickHouseJobTimes.instant(us)
  /** The viewing owner: `unauthorized` unless it is an enabled user with a target; where the read is Activity's own
    * (`registered`), `unavailable` when its target is no profile the store has registered: the profile's row
    * (`ch.profile`), which a start of some deployment put, read in this unit. Whether this deployment executes the
    * profile is another question, which the ordinary reads ask of their catalog ([[rows]]) and the claim-order reads
    * do not: a retained target that this deployment does not run is theirs to show. */
  private def viewer(view: ReadView, owner: String, registered: Boolean, deadline: Option[HintDeadline]): (QueueSnapshot.Owner, Long) = {
    Check(Keys.fits(owner), "unauthorized", "owner disabled")
    val rows = view.getAll(Vector(User.name -> User.key(owner), Target.name -> Target.key(owner), OwnerAccess.preference(owner), ChronicleKinds.Epoch.name -> ChronicleKinds.IndexingKey), Nil).rows
    deadline.foreach(_.check())
    val target = rows(0).map(UserRow.value).filter(_.enabled).flatMap(_ => rows(1)).map(TargetRow.value(_)._2).getOrElse(throw DomainError("unauthorized", "owner disabled"))
    Check(!registered || view.get(Profile.name, Profile.key(target.profile)).nonEmpty, "unavailable", "index profile has no verified descriptor")
    val indexing = OwnerAccess.indexing(rows(2), storage.indexingPolicy)
    QueueSnapshot.Owner(owner, true, target.profile, target.epoch, indexing.allowed, indexing.epoch) -> rows(3).map(EpochRow.value).getOrElse(Epochs.indexing(view))
  }
  private[clickhouse] def hintReading[A](owner: String, deadline: HintDeadline)(read: (ReadView, QueueSnapshot.Owner, List[(CollectorProgressUpdate, Instant)]) => A): A = storage.reading { view =>
    deadline.check()
    val (of, _) = viewer(view, owner, registered = false, Some(deadline))
    deadline.check()
    val reports = ActivityDirectory.reports(view, owner, storage.limits.rowBytes, Some(deadline))
    read(view, of, reports)
  }
  private def parsed(q: ActivityJobsQuery): BooleanExpression[ActivityJobPredicate] = {
    ActivityCursor.page(q.limit)
    q.collectorId.foreach(ActivityCursor.collectorId)
    ActivityExpression.jobs(q.expression)
  }
  private def listed(job: JobInfo, profile: String, revisionCurrent: Boolean, profileCurrent: Boolean, lease: Option[Instant],
      now: Instant, collectorId: String, session: SessionInfo, lastTimestamp: Option[String]): ActivityJob = {
    val classification = (revisionCurrent, profileCurrent) match {
      case (true, true) => ActivityJobClass.Current
      case (false, true) => ActivityJobClass.SupersededRevision
      case (true, false) => ActivityJobClass.ObsoleteProfile
      case (false, false) => ActivityJobClass.SupersededRevisionAndProfile
    }
    ActivityJob(job, profile, classification, lease.map(_.toString), job.state == JobState.Running && lease.exists(_.isAfter(now)),
      classification == ActivityJobClass.Current && job.state == JobState.Failed, collectorId, session, lastTimestamp)
  }

  private def authorized[A](owner: String, executeTarget: Boolean)(read: (ReadView, QueueSnapshot.Owner) => A): A = storage.indexed { view =>
    val (of, epoch) = viewer(view, owner, registered = true, None)
    if (executeTarget) catalog.resolve(of.profile)
    read(view, of) -> epoch
  }
  private def cursorTitle(view: ReadView, owner: String, id: UUID, anchor: RevisionSortAnchor): Option[String] = {
    val found = view.get(JobBy.name, JobBy.key(owner, id)).map(r => JobRows.value(JobBy, r.body)).filter(_.revision == anchor.revision)
      .filter(j => view.get(SrcBy.name, SrcBy.key(owner, j.source)).nonEmpty)
      .flatMap(j => view.get(Rev.name, Rev.key(j.source, j.revision))).map(RevRow.value)
    Some(TextFold.fold(found.getOrElse(throw DomainError("conflict", "sort cursor anchor unavailable; restart query")).request.metadata.title))
  }
  private final case class JobReference(id: UUID, source: UUID, revision: Int, head: Int, collector: String,
    total: Long, after: Boolean, position: Option[String], waiting: String, older: Int, rank: Long)

  /** Counts and the lookahead come from the same statement as the keys. Body fetches name only the selected keys,
    * and use the same snapshot as the selection, including across calls of the engine's small-answer fallback. */
  private def page(view: ReadView, of: QueueSnapshot.Owner, q: ActivityJobsQuery, ast: BooleanExpression[ActivityJobPredicate], now: Instant,
      reports: List[(CollectorProgressUpdate, Instant)], claim: Option[Option[ActivityClaimOrderSort]], queue: Option[ActivityProjections.Plan]): (ActivityJobsResult, List[ActivityJobClaimOrder]) = {
    import ActivitySelection.*
    val sort = claim.flatten match {
      case None => ActivitySelection.jobs(q.sort)
      case Some(ActivityClaimOrderSort.WaitingSince) => Sort(s"toDecimal128(${ClickHouseJobTimes.bodySql("job_body", "waitingSince")}, 9) / 1000000", ActivityPositionKind.Time, true)
      case Some(ActivityClaimOrderSort.JobClass) => Sort("transform(JSONExtractRaw(job_body, 'bulk'), ['true','false'], ['bulk','fresh'], CAST(NULL AS Nullable(String)))", ActivityPositionKind.Text, true)
      case Some(ActivityClaimOrderSort.WaitingReason) => Sort("nullIf(toInt64(reason_ordinal), 0)", ActivityPositionKind.Count, true)
    }
    val p = new Params("activity")
    val after = ActivityCursor.job(q, of.id, sort.cursor, claim, (id, anchor) => cursorTitle(view, of.id, id, anchor))
    val condition = seek(after, sort, q.direction, "jid", p)
    val where = filterJob(of.id, q, ast, p)
    val fields = jobFields(of.allowed, of.indexingEpoch, now, p, ast.containsText)
    val base = ActivityProjections.jobs(of.id, of.profile, reports, assignCollector = true)
    val plan = withFunctions(queue.fold(base) { extra =>
      base.copy(tables = base.tables ++ extra.tables, ctes = base.ctes ++ extra.ctes, parameters = base.parameters ++ extra.parameters)
    })
    val additions = queue.fold("toUInt64(0) AS reason_ordinal, '' AS waiting, toInt64(0) AS older, toInt64(-1) AS rank")(_ =>
      "q.reason_ordinal AS reason_ordinal, q.waiting AS waiting, q.older AS older, if(q.claim_id = '', -1, q.rank) AS rank")
    val joined = queue.fold("")(_ => " LEFT JOIN queue_ranked AS q ON a.jid = q.claim_id")
    val evaluated = s"SELECT a.*, $fields, $additions FROM activity_jobs AS a$joined"
    val showKey = if (sort.kind == ActivityPositionKind.RevisionText) "''" else "ifNull(toString(order_key), '')"
    val sql = s"SELECT /* Activity job selection */ jid, sid, revision, head, collector_id, total, toUInt8(after_cursor) AS after_cursor, " +
      s"$showKey AS position, toUInt8(isNull(order_key)) AS null_key, waiting, older, rank " +
      s"FROM (SELECT *, $condition AS after_cursor FROM (SELECT jid, sid, revision, head, collector_id, ${sort.key} AS order_key, waiting, older, rank, " +
      s"count() OVER () AS total FROM ($evaluated) WHERE $where)) ORDER BY after_cursor DESC, isNull(order_key), order_key ${direction(q.direction)}, jid ASC LIMIT ${q.limit + 1}"
    val refs = view.select(plan.copy(parameters = plan.parameters ++ p.parameters).query(sql)) { r =>
      JobReference(UUID.fromString(r.text("jid")), UUID.fromString(r.text("sid")), r.whole("revision").toInt, r.whole("head").toInt, r.text("collector_id"),
        r.whole("total"), r.whole("after_cursor") != 0, Option.when(r.whole("null_key") == 0)(r.text("position")), r.text("waiting"), r.whole("older").toInt, r.whole("rank"))
    }
    val afterRefs = refs.takeWhile(_.after)
    val kept = afterRefs.take(q.limit)
    val keys = (kept.map(r => JobBy.name -> JobBy.key(of.id, r.id)) ++ kept.map(r => Rev.name -> Rev.key(r.source, r.revision)) ++
      (if (of.allowed) kept.map(r => Src.name -> Src.key(r.source)) else Vector.empty)).distinct
    val data = keys.grouped(ReadLimits.MaxKeys).flatMap(batch => batch.zip(Reads.all(view, batch).rows)).collect { case (key, Some(row)) => key -> row }.toMap
    def required(kind: Kind, key: String): ponygirls.clickhouse.Row = data.getOrElse(kind.name -> key, Stored.broken(kind))
    val indexing = Ingest.Indexing(of.allowed, of.indexingEpoch)
    val rows = kept.map { ref =>
      val job = JobRows.value(JobBy, required(JobBy, JobBy.key(of.id, ref.id)).body)
      val revision = RevRow.value(required(Rev, Rev.key(ref.source, ref.revision)))
      val r = revision.request
      val last = revision.messageTime.orElse(ArchiveProjection.parsedTime(r.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(r.metadata.startedAt).map(_.toString))
      val indexed = data.get(Src.name -> Src.key(ref.source)).map(SrcRow.value).flatMap(_.published).map(_.revision)
      val session = SessionInfo(ContentView(ref.revision, None), ref.source, of.id, ref.head, indexed, r.metadata, r.source, r.completion, r.redacted)
      listed(Statuses.shown(job, indexing), job.profile, job.revision == ref.head, job.profile == of.profile,
        if (Statuses.parked(job, indexing)) None else job.until.map(instant), now, ref.collector, session, last) -> job
    }
    val next = Option.when(afterRefs.size > q.limit) {
      val ref = kept.last
      val position = if (sort.kind == ActivityPositionKind.RevisionText) Some(TextFold.fold(rows.last._1.session.metadata.title)) else ref.position
      ActivityCursor.encodeJob(q, of.id, sort.cursor, claim, ActivityPosition(position, ref.id.toString), ref.revision)
    }
    val ranks = if (queue.isEmpty) Nil else kept.zip(rows).map { case (ref, (_, job)) =>
      ActivityJobClaimOrder(job.id, job.waitingSince.map(instant(_).toString), job.bulk,
        ActivityQueueSql.waiting(Option.when(ref.waiting.nonEmpty)(ref.waiting), job.until.filter(_ => job.state == JobState.Queued).map(instant), Option.when(ref.older > 0)(ref.older)),
        Option.when(ref.rank >= 0)(ref.rank))
    }.toList
    ActivityJobsResult(now.toString, rows.map(_._1).toList, refs.headOption.fold(0L)(_.total), next) -> ranks
  }
  override def jobs(owner: String, q: ActivityJobsQuery): ActivityJobsResult = {
    val ast = parsed(q)
    val now = clock.instant()
    authorized(owner, executeTarget = true) { (view, of) =>
      val reports = ActivityDirectory.reports(view, owner, storage.limits.rowBytes, None)
      page(view, of, q, ast, now, reports, None, None)._1
    }
  }

  private def readCounts(values: Vector[Long]): JobCounts = {
    Check(values.size == 8, "projection", "invalid Activity count projection")
    JobCounts(values(0), values(1), values(2), values(3), values(4), values(5), values(6), values(7))
  }
  override def summary(user: UserInfo, q: ActivityQuery): ActivityResult = {
    import ActivitySelection.*
    ActivityCursor.page(q.limit)
    val predicate = ActivityExpression.collectors(q.expression)
    def count(side: String, index: Int): Sort = Sort(s"$side[$index]", ActivityPositionKind.Count, false)
    val sort = q.sort match {
      case ActivityCollectorSort.CollectorId => Sort("cid", ActivityPositionKind.Text, false)
      case ActivityCollectorSort.Phase => Sort("report_phase", ActivityPositionKind.Phase, true)
      case ActivityCollectorSort.Freshness => Sort("freshness", ActivityPositionKind.Freshness, false)
      case ActivityCollectorSort.ReceivedAt => Sort("received_at", ActivityPositionKind.Time, true)
      case ActivityCollectorSort.ArchiveHeads => Sort("archive_heads", ActivityPositionKind.Count, false)
      case ActivityCollectorSort.HeadsWithoutTargetJob => Sort("without_target", ActivityPositionKind.Count, false)
      case ActivityCollectorSort.CurrentTotal => count("current_counts", 1)
      case ActivityCollectorSort.CurrentQueued => count("current_counts", 2)
      case ActivityCollectorSort.CurrentRunning => count("current_counts", 3)
      case ActivityCollectorSort.CurrentFailed => count("current_counts", 4)
      case ActivityCollectorSort.CurrentComplete => count("current_counts", 5)
      case ActivityCollectorSort.CurrentActiveRunning => count("current_counts", 6)
      case ActivityCollectorSort.CurrentExpiredRunning => count("current_counts", 7)
      case ActivityCollectorSort.CurrentUnleasedRunning => count("current_counts", 8)
      case ActivityCollectorSort.HistoricalTotal => count("old_counts", 1)
      case ActivityCollectorSort.HistoricalQueued => count("old_counts", 2)
      case ActivityCollectorSort.HistoricalRunning => count("old_counts", 3)
      case ActivityCollectorSort.HistoricalFailed => count("old_counts", 4)
      case ActivityCollectorSort.HistoricalComplete => count("old_counts", 5)
      case ActivityCollectorSort.HistoricalActiveRunning => count("old_counts", 6)
      case ActivityCollectorSort.HistoricalExpiredRunning => count("old_counts", 7)
      case ActivityCollectorSort.HistoricalUnleasedRunning => count("old_counts", 8)
    }
    val after = ActivityCursor.collector(q, user.id, sort.cursor)
    val now = clock.instant()
    authorized(user.id, executeTarget = true) { (view, of) =>
      val reports = ActivityDirectory.reports(view, user.id, storage.limits.rowBytes, None)
      val status = reports.map((report, at) => report.collectorId -> CollectorStatus(report, at.toString, now.isAfter(at.plusSeconds(CollectorProgress.staleSeconds)))).toMap
      val headPlan = ActivityProjections.headCollectors(of.id, reports)
      val p = new Params("activity")
      val at = p.instant(now)
      val target = p.text(of.profile)
      val condition = seek(after, sort, q.direction, "cid", p)
      val where = expression(predicate, value => contains("[cid,freshness,report_phase,report_error]", value, p), {
        case ActivityCollectorPredicate.Collector(value) => s"cid = ${p.text(value)}"
        case ActivityCollectorPredicate.Phase(value) => s"ifNull(report_phase = ${p.text(TextFold.fold(value.toString))}, 0)"
        case ActivityCollectorPredicate.Freshness(value) => s"freshness = ${p.text(TextFold.fold(value.toString))}"
        case ActivityCollectorPredicate.After(value) => s"ifNull(received_at >= ${p.instant(value)}, 0)"
        case ActivityCollectorPredicate.Before(value) => s"ifNull(received_at < ${p.instant(value)}, 0)"
      })
      def counts(filter: String): String = List("1", "shown_state=0", "shown_state=1", "shown_state=2", "shown_state=3",
        s"shown_state=1 AND lease_time > $at", s"shown_state=1 AND lease_time <= $at", "shown_state=1 AND isNull(lease_time)")
        .map(condition => s"countIf(jid != '' AND ($filter) AND ($condition))").mkString("[", ",", "]")
      val zeros = "CAST([0,0,0,0,0,0,0,0] AS Array(UInt64))"
      val rawReportKey = OwnerAccess.Relation(of.id, false, Ingest.Indexing(of.allowed, of.indexingEpoch), storage.indexingPolicy).raw("splitByChar('/', key)[2]")
      val stateSql = ActivitySelection.state(of.allowed, of.indexingEpoch)
      val countCtes = List(
        s"summary_jobs AS (SELECT substring(key,-36) AS jid, s2 AS job_source, JSONExtractInt(body,'revision') AS revision, JSONExtractString(body,'profile') AS profile, " +
          s"body AS job_body, n1 AS job_state, $stateSql AS parked, if(parked, 0, job_state) AS shown_state, " +
          s"toDecimal128(${ClickHouseJobTimes.bodySql("body", "until")},9)/1000000 AS lease_time FROM summary_job_index)",
        s"source_counts AS (SELECT h.sid AS source_id, any(h.collector_id) AS cid, ${counts(s"revision = h.head AND profile = $target")} AS current_counts, " +
          s"${counts(s"revision != h.head OR profile != $target")} AS old_counts FROM head_collectors AS h LEFT JOIN summary_jobs AS j ON h.sid = j.job_source GROUP BY h.sid)",
        s"summary_reports AS (SELECT $rawReportKey AS cid, pg_fold(JSONExtractString(body,'report','phase')) AS report_phase, " +
          s"${ActivityProjections.jsonText("JSONExtractRaw(body, 'report')", "error")} AS report_error, instant_order(${ActivityProjections.jsonText("body", "received")}) AS received_at FROM summary_reports_index)",
        "summary_rows AS (SELECT cid, toUInt64(1) AS one_head, toUInt64(current_counts[1] = 0) AS no_target, current_counts, old_counts FROM source_counts UNION ALL " +
          s"SELECT cid, toUInt64(0), toUInt64(0), $zeros, $zeros FROM summary_reports)",
        "summary_counts AS (SELECT cid, sum(one_head) AS archive_heads, sum(no_target) AS without_target, sumForEach(current_counts) AS current_counts, sumForEach(old_counts) AS old_counts FROM summary_rows GROUP BY cid)",
        s"summary_visible AS (SELECT c.cid AS cid, c.archive_heads AS archive_heads, c.without_target AS without_target, c.current_counts AS current_counts, c.old_counts AS old_counts, " +
          s"nullIf(s.report_phase,'') AS report_phase, s.report_error AS report_error, s.received_at AS received_at, " +
          s"multiIf(isNull(s.received_at), 'unknown', toDecimal128(${CollectorProgress.staleSeconds},9) + s.received_at < $at, 'stale', 'recent') AS freshness " +
          "FROM summary_counts AS c LEFT JOIN summary_reports AS s ON c.cid = s.cid)")
      val plan = withFunctions(headPlan.copy(tables = headPlan.tables ++ List(SnapshotTable("summary_job_index", JobBy.name, JobBy.prefix(of.id)),
        SnapshotTable("summary_reports_index", Collector.name, Collector.prefix(of.id))), ctes = headPlan.ctes ++ countCtes))
      val sql = s"SELECT /* Activity collector selection */ cid, archive_heads, without_target, current_counts, old_counts, global_heads, global_without, global_cur, global_old, " +
        s"matched, names, toUInt8(keeper) AS keeper, ifNull(toString(order_key), '') AS position, toUInt8(isNull(order_key)) AS null_key " +
        s"FROM (SELECT *, (matches AND $condition) AS keeper FROM (SELECT *, ${sort.key} AS order_key, ($where) AS matches, " +
        "sum(archive_heads) OVER () AS global_heads, sum(without_target) OVER () AS global_without, sumForEach(current_counts) OVER () AS global_cur, " +
        "sumForEach(old_counts) OVER () AS global_old, countIf(matches) OVER () AS matched, count() OVER () AS names FROM summary_visible)) " +
        s"ORDER BY keeper DESC, isNull(order_key), order_key ${direction(q.direction)}, cid ASC LIMIT ${q.limit + 1}"
      final case class Selected(collector: ActivityCollector, accepted: Boolean, key: Option[String], heads: Long, without: Long, current: JobCounts, historical: JobCounts, matched: Long, names: Long)
      val rows = view.select(plan.copy(parameters = plan.parameters ++ p.parameters).query(sql)) { r =>
        val cid = r.text("cid")
        val row = ActivityCollector(cid, status.get(cid), r.whole("archive_heads"), r.whole("without_target"), readCounts(r.wholes("current_counts")), readCounts(r.wholes("old_counts")))
        Selected(row, r.whole("keeper") != 0, Option.when(r.whole("null_key") == 0)(r.text("position")), r.whole("global_heads"), r.whole("global_without"),
          readCounts(r.wholes("global_cur")), readCounts(r.wholes("global_old")), r.whole("matched"), r.whole("names"))
      }
      val visible = rows.takeWhile(_.accepted)
      val page = visible.take(q.limit)
      val next = Option.when(visible.size > q.limit)(ActivityCursor.encodeCollector(q, user.id, sort.cursor, ActivityPosition(page.last.key, page.last.collector.collectorId)))
      val zero = JobCounts(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L)
      val total = rows.headOption
      ActivityResult(now.toString, user, total.fold(0L)(_.heads), total.fold(0L)(_.without), total.fold(zero)(_.current), total.fold(zero)(_.historical),
        page.map(_.collector).toList, total.fold(0L)(_.matched), total.fold(0L)(_.names), next)
    }
  }

  private def admittedQueue(view: ReadView, of: QueueSnapshot.Owner, now: Instant, collectors: Boolean): ActivityProjections.Plan = {
    ActivityDirectory.admit(view, ActivityQueueProjection.directory ++ Option.when(collectors)(ActivityDirectory.reportTable(of.id)), storage.limits.rowBytes, None)
    ActivityQueueProjection.plan(of, order, catalog.knownProfiles, now, storage.indexingPolicy)
  }
  def claimOrderSummary(user: UserInfo): ActivityClaimOrderSummaryResult = authorized(user.id, executeTarget = false) { (view, of) =>
    val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
    val queue = admittedQueue(view, of, now, collectors = false)
    val args = queue.parameters :+ ("queue_viewer" -> Parameter.Text(of.id))
    val large = "waiting IN ('AwaitingLargePermit','AwaitingLargeLane')"
    def counters(kind: String, alias: String): String = {
      val group = s"bulk_class = '$kind'"
      s"[countIf($group AND waiting != ''), countIf($group AND candidate), countIf($group AND waiting = 'Held'), " +
        s"countIf($group AND waiting IN ('AwaitingReclaim','LeaseExpiredAwaitingReclaim'))] AS ${alias}_counts, " +
        s"ifNull(toString(minOrNullIf(waiting_us, $group AND waiting != '')), '') AS ${alias}_oldest"
    }
    val sql = s"SELECT /* Activity queue counts */ ${counters("fresh", "fresh")}, ${counters("bulk", "bulk")}, ${counters("", "unclassified")}, " +
      s"countIf($large) AS awaiting, countIf(current_job AND running AND waiting = '') AS active, ifNull(minOrNullIf(rank, $large AND rank >= 0), -1) AS ahead " +
      "FROM queue_ranked WHERE queue_owner = {queue_viewer:String}"
    val result = view.select(queue.copy(parameters = args).query(sql)) { r =>
      def group(kind: String): ActivityClassQueue = {
        val n = r.wholes(kind + "_counts")
        ActivityClassQueue(n(0), n(1), n(2), n(3), r.text(kind + "_oldest").toLongOption.map(instant(_).toString))
      }
      ActivityQueue(ActivityQueueSql.claimOrder(order.mode), group("fresh"), group("bulk"), group("unclassified"), r.whole("awaiting"), Option.when(r.whole("ahead") >= 0)(r.whole("ahead")), r.whole("active"))
    }.head
    ActivityClaimOrderSummaryResult(now.toString, result)
  }
  def claimOrderJobs(owner: String, query: ActivityClaimOrderJobsQuery): ActivityClaimOrderJobsResult = {
    val ast = parsed(query.jobs)
    authorized(owner, executeTarget = false) { (view, of) =>
      val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
      val queue = admittedQueue(view, of, now, collectors = true)
      val reports = ActivityDirectory.readReports(view, owner, None)
      val (result, ranks) = page(view, of, query.jobs, ast, now, reports, Some(query.order), Some(queue))
      ActivityClaimOrderJobsResult(result, ActivityQueueSql.claimOrder(order.mode), ranks)
    }
  }
}
