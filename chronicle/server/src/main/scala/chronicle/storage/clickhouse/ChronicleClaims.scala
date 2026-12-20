package chronicle.storage.clickhouse

import chronicle.{Check, Claim, ClaimAttempt, ClaimLane, ClaimOutcome, ClaimRule, ClaimScope, DomainError, IndexLane, JobClaims, Jobs, LargeJobs, OwnerTarget,
  PrefixClaims, PrefixLease, RevisionBinding, StorageFailure, StorageFailureClass}
import chronicle.api.JobState
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, RequestLimits, SnapshotQuery, SnapshotTable, WriteView}

/** What this storage keeps with a claim between the calls of its attempt (`ClaimAttempt`): the budget epoch of the
  * job's annotation ledger at the take, by which the ledger's rows of the claim are keyed (it changes only with the
  * job's fence, so a claim that is current has its job's), and whether the attempt committed progress. This store has
  * no last phase of a publication, so its resume hint names nothing (`SessionArchive`, ''Publications''). */
final class ClickHouseAttempt private[clickhouse] (private[clickhouse] val retryEpoch: Long) extends ClaimAttempt {
  private val advanced = new java.util.concurrent.atomic.AtomicBoolean(false)
  private[clickhouse] def advance(): Unit = advanced.set(true)
  private[clickhouse] def progressed: Boolean = advanced.get
  override def toString: String = "ClickHouseAttempt"
}
private[clickhouse] object ClickHouseAttempt {
  /** The attempt this storage handed out with `claim`; a claim that carries another store's, or none, was not made
    * here. */
  def of(claim: Claim): ClickHouseAttempt = claim.attempt match {
    case own: ClickHouseAttempt => own
    case _ => throw DomainError("internal", "the claim's attempt was not handed out by this archive")
  }
  /** The budget epoch by which a unit names the ledger's rows of `claim` before it has read the job: the attempt's;
    * of a claim that was not made here 0, under which the unit finds nothing that is the claim's. */
  def epoch(claim: Claim): Long = claim.attempt match { case own: ClickHouseAttempt => own.retryEpoch; case _ => 0L }
}

/** Claim selection and repair at one engine snapshot. A selection returns the first eligible job of each group
  * and whether there is anything to repair, not the population of expired or obsolete attempts. Only writers page
  * repair keys. They reselect at their own head and stamp, and all pages of a writer commit in one block. */
private[clickhouse] object Claims {
  import ChronicleKinds.*
  /** The order of a claim: today's, with or without the large-job permit, or the waiting order for a lane. */
  enum Order {
    case Today(large: LargeJobs)
    case Waiting(lane: ClaimLane)
  }
  final case class Reading(batches: List[Batch], winner: Option[(ClaimRule.Take, StoredJob)], superseded: Boolean, exhausted: Boolean) {
    def idle: Boolean = winner.isEmpty && !superseded && !exhausted
  }
  /** The store's order of text: by the UTF-8 bytes, as the server orders a `String`. */
  val textOrder: Ordering[String] = (one: String, other: String) => java.util.Arrays.compareUnsigned(one.getBytes(UTF_8), other.getBytes(UTF_8))
  /** The owners a claim asks (`JobClaims`, ''Whom a claim asks''), in the store's order of their ids: enabled,
    * indexing on, the target profile one of `profiles`. One statement: three keys for one owner, the users, targets and preferences
    * for all (a page of each more beyond [[Users.PageRows]] rows). */
  def pairs(view: ReadView, profiles: Set[String], scope: ClaimScope, policy: ponygirls.auth.IndexingPolicy): List[ClaimRule.Pair] = {
    val owners: Vector[(StoredUser, OwnerTarget, Ingest.Indexing)] = scope match {
      case ClaimScope.Owner(owner) => if (!Keys.fits(owner)) Vector.empty else {
        val found = view.getAll(Vector(User.name -> User.key(owner), Target.name -> Target.key(owner), OwnerAccess.preference(owner)), Nil).rows
        found(0).map(UserRow.value).zip(found(1).map(TargetRow.value(_)._2)).toVector.map((user, target) => (user, target, OwnerAccess.indexing(found(2), policy)))
      }
      case ClaimScope.AllOwners | ClaimScope.ForStage(_) =>
        val found = view.getAll(Nil, Vector(User.page()(None, Users.PageRows), Target.page()(None, Users.PageRows), OwnerAccess.preferenceRows(None)))
        val targets = Users.rest(view, Target, found.ranges(1)).map(TargetRow.value).toMap
        val users = Users.rest(view, User, found.ranges(0)).map(UserRow.value).filter(user => user.enabled && targets.get(user.id).exists(t => profiles(t.profile)))
        val preferences = OwnerAccess.byPreference(view, found.ranges(2), policy)
        users.map(user => (user, targets(user.id), preferences(user.id)))
    }
    owners.filter((user, target, indexing) => user.enabled && profiles(target.profile) && indexing.allowed).map((user, target, indexing) => ClaimRule.Pair(user.id, target.profile, target.epoch, indexing.epoch))
      .sortBy(_.owner)(using textOrder).toList
  }

  private val PairsAsked = 1200
  private val VersionsPerRepair = 4L
  private[clickhouse] val RepairPage = (ReadLimits.MaxKeys / 2).min(SnapshotTable.MaxPrefixes)
  // Two canonical UUIDs, the supersession flag, three field names and JSONEachRow punctuation.
  private val RepairAnswerRowBytes = 160L
  // A Partial key (two UUIDs, epoch, window) and its JSONEachRow field and punctuation.
  private val WindowKeyAnswerBytes = 160L
  private val CheckEpochLeases = "check-epoch-leases"

  private val QueueTable = SnapshotTable("q", JobQ.name, "")

  /** Exact owner/profile pairs travel as hex so that arbitrary key text cannot change the separators. */
  final case class Group(pairs: List[ClaimRule.Pair], encoded: String, epochLeases: Boolean) {
    def tables: List[SnapshotTable] = QueueTable :: Option.when(epochLeases)(SnapshotTable("bodies", Job.name, "")).toList
  }
  final case class Batch(group: Group, queue: LiveSources.Queue)
  private def encoded(pair: ClaimRule.Pair): String = {
    def hex(value: String): String = java.util.HexFormat.of().formatHex(value.getBytes(UTF_8))
    s"${hex(pair.owner)}:${hex(pair.profile)}:${pair.indexingEpoch}"
  }
  private def groups(pairs: List[ClaimRule.Pair], includeTarget: Boolean = false): List[Group] = {
    val out = List.newBuilder[Group]
    var current = List.empty[ClaimRule.Pair]
    val words = new StringBuilder
    var bytes = 0
    def emit(): Unit = {
      out += Group(current.reverse, words.toString, epochLeases = false)
      current = Nil; words.clear(); bytes = 0
    }
    pairs.foreach { pair =>
      val word = if (includeTarget) s"${encoded(pair)}:${pair.targetEpoch}" else encoded(pair)
      // Two (with a target epoch three) colons and a separating comma travel as three percent-encoded bytes apiece.
      val cost = word.length + (if (includeTarget) 9 else 7)
      if (current.nonEmpty && (current.size >= PairsAsked || bytes + cost > RequestLimits.server.valueBytes)) emit()
      if (current.nonEmpty) words.append(',')
      words.append(word); current = pair :: current; bytes += cost
    }
    if (current.nonEmpty) emit()
    out.result()
  }

  private def accepts(scope: ClaimScope, column: String): String = scope match {
    case ClaimScope.ForStage(stage) => s"$column IN ('', '$stage')"
    case _ => "1"
  }

  private def requested(view: ReadView, asking: List[ClaimRule.Pair], scope: ClaimScope): List[Batch] = {
    val batches = groups(asking)
    if (batches.isEmpty) Nil else {
      val parameters = batches.zipWithIndex.map((group, i) => s"queue_asked_$i" -> Parameter.Text(group.encoded))
      val asked = parameters.map { (name, _) =>
        s"SELECT unhex(parts[1]), unhex(parts[2]) FROM (SELECT splitByChar(':', arrayJoin(splitByChar(',', {$name:String}))) AS parts)"
      }.mkString(" UNION ALL ")
      // Admit all groups before running any of their selections. Last group overflow cannot leave a prefix plan.
      // Other stages' queued work must not fill the live-source census. All Running jobs still count:
      // they can block a head, end superseded, or have exhausted their attempts, whatever their route.
      val predicate = s"(s1, s2) IN ($asked) AND (n1 = 1 OR ${accepts(scope, "a1[8]")})"
      val queue = LiveSources.capture(view, QueueTable, predicate, parameters)
      batches.map(Batch(_, queue))
    }
  }

  /** The live revision and indexing epoch of each unfinished job of an asked pair, from the exact JobQ guard. */
  private def relation(epochLeases: Boolean): String = {
    // JobQ encodes both None and Some(0) as zero. Only a Running head in its owner's epoch needs the distinction:
    // at zero, either form means no valid lease for an older revision, and invalidated heads are taken either way.
    val present = if (!epochLeases) "until != 0" else """(until != 0 OR job_key IN (
      SELECT key FROM bodies WHERE key IN (SELECT key FROM q WHERE n1 = 1 AND t1 = 0)
        AND JSONExtract(body, 'until', 'Nullable(Int64)') = 0
    ))"""
    s"""asked AS (
    SELECT unhex(parts[1]) AS owner, unhex(parts[2]) AS profile, toInt64(parts[3]) AS owner_epoch
    FROM (SELECT splitByChar(':', arrayJoin(splitByChar(',', {pairs:String}))) AS parts)
  ), admitted AS (
    SELECT q.key AS job_key, q.a1[1] AS source, q.s1 AS owner, q.n2 AS revision, q.live_head AS live_head,
      q.n1 = 1 AS running, q.t1 AS until, a.owner_epoch AS owner_epoch, toInt64(q.a1[6]) AS job_epoch,
      toInt64(q.a1[5]) AS attempts, q.a1[2] AS job_class, ${JobWait.queueSql("q.a1[3]")} AS waiting_since, q.a1[4] AS total, q.a1[8] AS job_route
    FROM q ALL INNER JOIN asked AS a ON q.s1 = a.owner AND q.s2 = a.profile
  ), checked AS (
    SELECT *, $present AS has_lease, running AND revision < live_head AND (until = 0 OR until <= {now:Int64} OR job_epoch < owner_epoch) AS superseded,
      running AND revision = live_head AND job_epoch = owner_epoch AND has_lease AND until < {now:Int64} AND attempts >= {limit:Int64} AS exhausted
    FROM admitted
  )"""
  }
  private def parameters(view: ReadView, group: Group): List[(String, Parameter)] = List(
    "pairs" -> Parameter.Text(group.encoded), "now" -> Parameter.Whole(Math.multiplyExact(view.stamp, 1000L)), "limit" -> Parameter.Whole(Jobs.attemptLimit.toLong))

  /** Every expired older revision is already superseded, so exhaustion after supersession only ends heads.
    * A still-Running predecessor prevents either a Queued or Running head from winning. Rank by the first step
    * that admits the candidate; minima by that composite order compose across all groups. */
  private def selection(order: Order, scope: ClaimScope, epochLeases: Boolean): String = {
    val (steps, sorted) = order match {
      case Order.Today(large) =>
        val permitted = if (large == LargeJobs.Admitted) "1" else s"NOT sized AND toInt64OrZero(total) <= ${LargeJobs.windows}"
        (List(permitted), "owner, source")
      case Order.Waiting(lane) =>
        val steps = ClaimRule.steps(lane).map { step =>
          val conditions = step.bulk.map(bulk => s"job_class = '${JobRows.queueClass(Some(bulk))}'").toList ++ step.sized.map(sized => if (sized) "sized" else "NOT sized")
          if (conditions.isEmpty) "1" else conditions.mkString(" AND ")
        }
        (steps, "isNull(waiting_since), ifNull(waiting_since, 0), source")
    }
    val stepNo = steps.zipWithIndex.foldRight(steps.size.toString) { case ((condition, index), later) => s"if($condition, $index, $later)" }
    // If the quick scan cannot decide lease presence, discard its minimum and repair flags. The exceptional
    // scan still returns only one minimum, even for arbitrarily many ambiguous JobQ rows.
    val job = if (epochLeases) "claim_choice.1" else s"if(check_epoch_leases, '$CheckEpochLeases', claim_choice.1)"
    val check = if (epochLeases) "" else ", max(running AND revision = live_head AND job_epoch = owner_epoch AND until = 0) AS check_epoch_leases"
    s"""SELECT $job AS job, claim_choice.2 AS source, has_superseded, has_exhausted, first_exhausted_owner FROM (
      WITH ${relation(epochLeases)}
      SELECT argMinIf((job_key, source), (step_no, $sorted), revision = live_head AND NOT blocked AND step_no < ${steps.size} AND
        ${accepts(scope, "job_route")} AND
        ((running AND job_epoch != owner_epoch) OR (attempts < {limit:Int64} AND
        if(running, has_lease AND until < {now:Int64}, until = 0 OR until <= {now:Int64})))) AS claim_choice,
        max(superseded) AS has_superseded, max(exhausted) AS has_exhausted, minIf(owner, exhausted) AS first_exhausted_owner$check
      FROM (
        SELECT *, NOT running AND total != '' AS sized, $stepNo AS step_no,
          max(running AND revision < live_head AND NOT superseded) OVER (PARTITION BY source) AS blocked
        FROM checked
      )
    ) WHERE job != '' OR has_superseded OR has_exhausted"""
  }
  private final case class JobRef(id: UUID, source: UUID)
  private final case class Offered(winner: Option[JobRef], superseded: Boolean, firstExhaustedOwner: Option[String])
  private enum Selection {
    case EpochLeases
    case Found(offered: Offered)
  }
  private def canonical(view: ReadView, refs: Vector[JobRef]): (Map[UUID, StoredJob], Map[UUID, ClaimRule.Source]) = {
    val keys = refs.map(ref => Job.name -> Job.key(ref.id)) ++ refs.map(_.source).distinct.map(source => Src.name -> Src.key(source))
    val rows = keys.grouped(ReadLimits.MaxKeys).flatMap(group => group.zip(Reads.all(view, group).rows)).collect { case (key, Some(row)) => key -> row }.toList
    val jobs = rows.collect { case ((kind, _), row) if kind == Job.name => JobRows.value(Job, row.body) }.map(job => job.id -> job).toMap
    val sources = rows.collect { case ((kind, _), row) if kind == Src.name => SrcRow.value(row) }.map(s => s.id -> ClaimRule.Source(s.id, s.owner, s.head, !s.tombstone)).toMap
    Check(refs.forall(ref => jobs.get(ref.id).exists(job => job.unfinished && job.source == ref.source && sources.get(job.source).exists(source => source.live && source.owner == job.owner))),
      "internal", "the queue's index does not match the live job")
    jobs -> sources
  }
  def read(view: ReadView, profiles: Set[String], scope: ClaimScope, order: Order, policy: ponygirls.auth.IndexingPolicy): Reading = {
    val asking = pairs(view, profiles, scope, policy)
    val quick = selection(order, scope, epochLeases = false)
    lazy val exact = selection(order, scope, epochLeases = true)
    def select(batch: Batch): Option[Selection] = {
      val group = batch.group
      val text = if (group.epochLeases) exact else quick
      batch.queue.select(SnapshotQuery(text, group.tables, parameters(view, group))) { record =>
        val id = record.text("job")
        if (id == CheckEpochLeases && !group.epochLeases) Selection.EpochLeases
        else Selection.Found(Offered(Option.when(id.nonEmpty)(JobRef(Stored.id(JobQ, id), Stored.id(JobQ, record.text("source")))),
          record.whole("has_superseded") != 0L, Option.when(record.whole("has_exhausted") != 0L)(record.text("first_exhausted_owner"))))
      }.headOption
    }
    val batches = requested(view, asking, scope).map { batch =>
      select(batch) match {
        case Some(Selection.EpochLeases) =>
          val checked = batch.copy(group = batch.group.copy(epochLeases = true))
          checked -> select(checked)
        case found => batch -> found
      }
    }
    val offered = batches.flatMap(_._2).collect { case Selection.Found(found) => found }
    val refs = offered.flatMap(_.winner).toVector
    val (jobs, sources) = canonical(view, refs)
    scope match {
      case ClaimScope.ForStage(stage) =>
        Check(refs.forall(ref => jobs(ref.id).route.forall(_ == stage)), "internal", "the queue's index offered a job routed to another stage")
      case _ => ()
    }
    val queue = ClaimRule.Queue(sources, refs.map(ref => jobs(ref.id).ruled).toList, Instant.ofEpochMilli(view.stamp))
    val plan = order match {
      case Order.Today(large) => ClaimRule.today(queue, asking, large, _ => true)
      case Order.Waiting(lane) => ClaimRule.waiting(queue, asking, lane, _ => true)
    }
    Check(refs.isEmpty || plan.taken.nonEmpty, "internal", "the queue's index did not offer a claimable job")
    val through = cutoff(order, plan.taken)
    val exhausted = offered.exists(_.firstExhaustedOwner.exists(owner => through.forall(textOrder.lteq(owner, _))))
    Reading(batches.map(_._1), plan.taken.map(take => take -> jobs(take.job.id)), offered.exists(_.superseded), exhausted)
  }

  /** Only outstanding offers participate in the live-source census. The same predicate applies at the take:
    * a live source may have multiple jobs. A security change revokes a grant immediately, never a cooldown. */
  def prefix(view: ReadView, profiles: Set[String], policy: ponygirls.auth.IndexingPolicy, security: Long): Option[StoredJob] = {
    val asking = pairs(view, profiles, ClaimScope.AllOwners, policy)
    val predicate = s"""(s1, s2, a1[6], a2[1]) IN (
        SELECT unhex(parts[1]), unhex(parts[2]), parts[3], parts[4]
        FROM (SELECT splitByChar(':', arrayJoin(splitByChar(',', {pairs:String}))) AS parts))
      AND n1 IN (0, 1) AND a1[8] = '${IndexLane.Annotation}' AND length(a2) = 4
      AND (a2[4] = '0' OR (a2[4] = '1' AND t1 <= {stamp:Int64} * 1000))
      AND (toInt64OrNull(a2[2]) <= {stamp:Int64} OR (a2[3] != '' AND toInt64OrNull(a2[3]) != {security:Int64}))"""
    val text = s"SELECT key, a1[1] AS source FROM q WHERE $predicate AND n2 = live_head ORDER BY key LIMIT 1"
    val candidate = groups(asking, includeTarget = true).iterator.flatMap { group =>
      val params = List("pairs" -> Parameter.Text(group.encoded), "stamp" -> Parameter.Whole(view.stamp), "security" -> Parameter.Whole(security))
      val queue = LiveSources.capture(view, QueueTable, predicate, params)
      queue.select(SnapshotQuery(text, List(QueueTable), params)) { row =>
        JobRef(Stored.id(JobQ, row.text("key")), Stored.id(JobQ, row.text("source")))
      }
    }.minByOption(_.id.toString)
    candidate.map { ref =>
      val (jobs, sources) = canonical(view, Vector(ref))
      val job = jobs(ref.id)
      if (job.revision != sources(job.source).head || !job.prefixAllowed(view.stamp) || !job.prefix.exists(_.available(view.stamp, security)) ||
          !asking.contains(ClaimRule.Pair(job.owner, job.profile, job.targetEpoch, job.indexingEpoch))) Stored.broken(JobQ)
      job
    }
  }

  private def cutoff(order: Order, taken: Option[ClaimRule.Take]): Option[String] = order match {
    case Order.Today(_) => taken.map(_.pair.owner)
    case Order.Waiting(_) => None
  }
  private final case class Repair(ref: JobRef, superseded: Boolean)
  private def tooLarge(): Nothing =
    throw StorageFailure(StorageFailureClass.UnitTooLarge, None, new IllegalStateException("claim repairs do not fit one block"))

  /** A supersession needs only the window keys, not their kept bodies. Read them in bounded pages even when many
    * windows belong to one job, then delete them in the same writer as the superseded job. */
  private def endSuperseded(view: WriteView, jobs: Vector[StoredJob]): Unit = {
    val prefixes = jobs.collect { case job if job.kept => Partial.prefix(job.id) }.toList
    if (prefixes.nonEmpty) {
      val text = "SELECT key AS claim_window FROM w WHERE key > {after:String} ORDER BY key LIMIT {page:UInt64}"
      val table = SnapshotTable.under("w", Partial.name, prefixes)
      val pageSize = (view.maxAnswerBytes / WindowKeyAnswerBytes).min(ReadLimits.MaxKeys.toLong).max(1L).toInt
      val pending = Vector.newBuilder[String]
      var versions = 1L // A header and distinct deletes are a lower bound for this writer's block.
      var after = ""
      var more = true
      while (more) {
        val page = view.select(SnapshotQuery(text, List(table), List("after" -> Parameter.Text(after), "page" -> Parameter.Whole(pageSize.toLong))))(_.text("claim_window"))
        versions += page.size.toLong
        if (versions > view.unitLimits.rows || versions * Measure.HeaderBytes > view.unitLimits.bytes) tooLarge()
        pending ++= page
        more = page.size == pageSize
        if (more) after = page.last
      }
      pending.result().foreach(key => view.delete(Partial.name, key))
    }
    jobs.foreach(job => JobRows.put(view, job.copy(kept = false).superseded))
  }
  private def repair(view: WriteView, batches: List[Batch], older: Boolean, spent: Boolean, cutoff: Option[String]): Unit = {
    val wanted = (if (older) List("superseded") else Nil) ++ (if (spent) List("exhausted AND (NOT {cut:UInt8} OR owner <= {owner_limit:String})") else Nil)
    if (wanted.nonEmpty) {
      val cutoffParameters = if (spent) List("cut" -> Parameter.Whole(if (cutoff.isDefined) 1L else 0L), "owner_limit" -> Parameter.Text(cutoff.getOrElse(""))) else Nil
      val pending = Vector.newBuilder[Repair]
      var versions = 1L // The engine adds one header; each distinct repaired job rewrites three bodies and deletes JobQ.
      val max = view.unitLimits
      val pageSize = (view.maxAnswerBytes / RepairAnswerRowBytes).min(RepairPage.toLong).max(1L).toInt
      // Page from the same unmodified snapshot, before putting anything into the writer's overlay. Buffer only
      // references here: the engine will still decide the real block limit, including any partials and the take.
      batches.foreach { case Batch(group, queue) =>
        if (older || cutoff.forall(owner => textOrder.lteq(group.pairs.head.owner, owner))) {
          val checking = group.copy(epochLeases = group.epochLeases && spent)
          val text = s"""SELECT * FROM (
            WITH ${relation(checking.epochLeases)}
            SELECT job_key AS claim_repair, source, superseded FROM checked
            WHERE job_key > {after:String} AND (${wanted.mkString(" OR ")})
            ORDER BY job_key LIMIT {page:UInt64}
          )"""
          var after = ""
          var more = true
          while (more) {
            val page = queue.select(SnapshotQuery(text, checking.tables, parameters(view, group) ++ cutoffParameters ++
              List("after" -> Parameter.Text(after), "page" -> Parameter.Whole(pageSize.toLong)))) { row =>
              Repair(JobRef(Stored.id(JobQ, row.text("claim_repair")), Stored.id(JobQ, row.text("source"))), row.whole("superseded") != 0L)
            }
            versions += page.size.toLong * VersionsPerRepair
            if (versions > max.rows || versions * Measure.HeaderBytes > max.bytes) tooLarge()
            pending ++= page
            more = page.size == pageSize
            if (more) after = JobQ.key(page.last.ref.id)
          }
        }
      }
      val owners = batches.flatMap(_.group.pairs).map(pair => pair.owner -> pair).toMap
      val now = Instant.ofEpochMilli(view.stamp)
      pending.result().grouped(RepairPage).foreach { page =>
        val (jobs, sources) = canonical(view, page.map(_.ref))
        val (superseded, exhausted) = page.partition(_.superseded)
        def validated(row: Repair): StoredJob = {
          val job = jobs(row.ref.id)
          val source = sources(job.source)
          val pair = owners.get(source.owner)
          Check(pair.exists(p => job.owner == p.owner && job.profile == p.profile && (if (row.superseded)
            ClaimRule.endedOlder(job.ruled, source.head, p.indexingEpoch, now)
          else job.revision == source.head && cutoff.forall(textOrder.lteq(p.owner, _)) && ClaimRule.leaseExhausted(job.ruled, p.indexingEpoch, now))),
            "internal", "the queue's index does not match the claim repair")
          job
        }
        endSuperseded(view, superseded.map(validated))
        exhausted.map(validated).foreach { job =>
          JobRows.put(view, job.copy(state = JobState.Failed, error = Some("lease-exhausted"), failureStage = None, until = None, fence = job.fence + 1))
        }
      }
    }
  }

  /** The first writer, opened only after the preliminary read finds supersession, need not select a winner. */
  def supersede(view: WriteView, profiles: Set[String], scope: ClaimScope, policy: ponygirls.auth.IndexingPolicy): Unit =
    repair(view, requested(view, pairs(view, profiles, scope, policy), scope), older = true, spent = false, cutoff = None)

  /** Repairs that appeared since the preliminary read are included in the writer's one block with the take. */
  def take(view: WriteView, reading: Reading, order: Order, scope: ClaimScope, leaseSeconds: Int, revision: (UUID, Int) => StoredRevision, messages: (String, StoredRevision) => chronicle.ClaimedMessages): Option[Claim] = {
    repair(view, reading.batches, reading.superseded, reading.exhausted, cutoff(order, reading.winner.map(_._1)))
    reading.winner.map { (taken, job) =>
      val claimed = job.copy(state = JobState.Running, attempts = job.attempts + taken.charge, fence = job.fence + 1, indexingEpoch = taken.pair.indexingEpoch,
        targetEpoch = taken.pair.targetEpoch, until = Some(ClickHouseJobTimes.fromMillis(Math.addExact(view.stamp, Math.multiplyExact(leaseSeconds.toLong, 1000L)))), completed = 0, total = None,
        prefix = job.prefix.filter(_ => scope == ClaimScope.ForStage(IndexLane.Annotation) && job.targetEpoch == taken.pair.targetEpoch && job.indexingEpoch == taken.pair.indexingEpoch))
      JobRows.put(view, claimed)
      val stored = revision(claimed.source, claimed.revision)
      issued(claimed, stored, messages(taken.pair.owner, stored), claimed.fence, taken.facts)
    }
  }
  def issued(job: StoredJob, stored: StoredRevision, reader: chronicle.ClaimedMessages, fence: Long, facts: Option[chronicle.ClaimFacts]): Claim = {
    val snapshot = stored.request
    Claim(job.id, job.source, job.revision, fence, job.profile, snapshot, job.owner, job.targetEpoch, job.run,
      RevisionBinding.captured(stored.binding, job.source, job.revision, snapshot, reader), reader, new ClickHouseAttempt(job.retryEpoch), job.indexingEpoch, facts)
  }
  /** The row of a claimed revision; a claim of a revision that is not there has nothing to index. */
  def revision(view: ReadView, source: UUID, revision: Int): StoredRevision =
    view.get(Rev.name, RevRow.key(source, revision)).map(RevRow.value).getOrElse(throw DomainError("stale-claim", "archive revision no longer exists"))
}

/** `JobClaims` of the storage: a claim of either order as a read and then units ([[Claims]]). */
private[clickhouse] trait ClaimPorts extends JobClaims with PrefixClaims with StorageUnits {
  def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, large: LargeJobs): Option[Claim] = claimed(profiles, scope, leaseSeconds, Claims.Order.Today(large))
  /** No claim of this storage ends `Contended`: no unit holds a job against another, so no candidate is passed. */
  def claimInLane(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, lane: ClaimLane): ClaimOutcome =
    claimed(profiles, scope, leaseSeconds, Claims.Order.Waiting(lane)).fold(ClaimOutcome.Idle)(ClaimOutcome.Claimed(_))
  /** Like a main take, fetch the immutable revision outside the writer and reselect at the writer's head.
    * Unlike a main take, grant only the offered prefix: no repairs, new main fence, charge or progress change. */
  def claimPrefix(profiles: Set[String], leaseSeconds: Int): Option[PrefixLease] = {
    validate(profiles, leaseSeconds)
    val read = reading { view =>
      Claims.prefix(view, profiles, indexingPolicy, Epochs.security(view)).map(job => Claims.revision(view, job.source, job.revision))
    }
    read.flatMap { prior => unit(Units.ClaimPrefix) { view =>
      val security = Epochs.security(view)
      Claims.prefix(view, profiles, indexingPolicy, security).map { job =>
        val stored = if (prior.source == job.source && prior.revision == job.revision) prior else Claims.revision(view, job.source, job.revision)
        val claim = Claims.issued(job, stored, claimedMessages(job.owner, stored), -1L, None)
        val prefix = job.prefix.getOrElse(Stored.broken(ChronicleKinds.Job))
        val grant = StoredPrefix.Grant(UUID.randomUUID(), prefix.ready, security)
        val until = Math.addExact(view.stamp, Math.multiplyExact(leaseSeconds.toLong, 1000L))
        JobRows.put(view, job.copy(prefix = Some(prefix.copy(until = Some(until), grant = Some(grant)))))
        PrefixLease(claim, grant.token, prefix.first, grant.ready)
      }
    }}
  }
  private def validate(profiles: Set[String], leaseSeconds: Int): Unit = {
    Check(profiles.nonEmpty && leaseSeconds >= 0, "invalid", "invalid claim profiles or lease")
    Check(profiles.subsetOf(knownProfiles), "unavailable", "index policy is not executable; explicit rebuild required")
  }
  /** A claim: a unit that only reads, and units that write only where that read found work ([[Claims]]). The read also
    * fetches the row of the revision it would claim, outside the writers' queue: a revision's row never changes, and
    * the unit that takes the job has judged at its own head that the revision's source lives. A claim that finds
    * nothing to end and nothing to take has sent no block. */
  private def claimed(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, order: Claims.Order): Option[Claim] = {
    validate(profiles, leaseSeconds)
    val (idle, superseding, read) = reading { view =>
      val found = Claims.read(view, profiles, scope, order, indexingPolicy)
      (found.idle, found.superseded, found.winner.map((_, job) => Claims.revision(view, job.source, job.revision)))
    }
    if (idle) None else {
      if (superseding) unit(Units.Supersede)(view => Claims.supersede(view, profiles, scope, indexingPolicy))
      unit(Units.Claim) { view =>
        Claims.take(view, Claims.read(view, profiles, scope, order, indexingPolicy), order, scope, leaseSeconds,
          (source, revision) => read.filter(stored => stored.source == source && stored.revision == revision).getOrElse(Claims.revision(view, source, revision)), claimedMessages)
      }
    }
  }
}
