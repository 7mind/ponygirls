package chronicle.storage.clickhouse

import chronicle.{Check, Claim, ClaimAttempt, ClaimLane, ClaimOutcome, ClaimRule, ClaimScope, DomainError, JobClaims, Jobs, LargeJobs, OwnerTarget, RevisionBinding, Wire}
import chronicle.api.JobState
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, SnapshotQuery, SnapshotTable, WriteView}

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

/** The claims of the indexing queue in both orders (`JobClaims`): the claim's rule, `ClaimRule`, asked over what the
  * queue's index shows of the queue at one head, and its answer applied. Nothing is decided here.
  *
  * '''What a claim reads''' ([[read]]), at one head: the owners it asks, from the users' rows and their targets
  * (one statement); then one statement of its own over the queue's index (`ch.jobq`), which holds a row for each job
  * that is Queued or Running and nothing else, and which the server filters and orders: the Running jobs of the
  * asked owners' target profiles that the rule can end, replace or hold a Running head back for (one whose lease has
  * ended, one of another indexing epoch than its owner's, one beside which another job of its source and profile is
  * Running; a job that is being worked on under a valid lease is not read), and of the Queued ones the first
  * [[ClaimRule.maxProbes]] that are due, have attempts left and wait
  * for no Running job of an older revision, in the order of the claim: today's order by owner and source, the
  * waiting order for each step of the lane by the time since which a job waits and its source. Then the rows of those
  * jobs and of their sources, in one statement. The rule is asked over exactly these jobs and sources, with the
  * unit's stamp as the store's clock: it takes a job only when the job's own row and its source's row at this head
  * make it a candidate, so the statement's selection decides which jobs the rule looks at and never what a claim
  * may take. `ClaimRule.maxProbes` bounds how many Queued jobs a claim's statement offers the rule for an order;
  * the store's own units leave no Queued job that is not its source's head job, so the first of them is the rule's.
  *
  * '''A claim is a read and then units.''' The read ([[read]] in a unit that only reads) finds what the rule would
  * do; where that is nothing, the claim ends there and has written no block: an idle lane's poll costs no slot.
  * Otherwise a unit of its own ends superseded what the rule ends before it selects ([[supersede]]), where the read
  * found any; and one unit ([[take]]) ends the lease-exhausted jobs of the owners it asked and takes the job. Each
  * unit reads the queue again and decides at its own head: what the read found decides only whether a unit is made.
  * So of two claims that read one head, in one process or in two, at most one takes a job: in a process the second
  * unit runs after the first and finds the job Running under the first's fence; between processes the second is
  * refused `conflict-with-writer`, has taken and ended nothing, and its caller makes the claim again. No candidate is
  * ever held by another unit, so none is passed and no claim ends `Contended`.
  *
  * A job whose lease ends between a claim's units is found by the claim's last unit only: that unit ends it
  * superseded in its own block, with its take, as the port allows (`JobClaims`, ''What it ends on its way''; the
  * rule's plan at one head is applied whole; a claim that then fails has ended nothing of it, and a later claim
  * does). */
private[clickhouse] object Claims {
  import ChronicleKinds.*
  /** The order of a claim: today's, with or without the large-job permit, or the waiting order for a lane. */
  enum Order {
    case Today(large: LargeJobs)
    case Waiting(lane: ClaimLane)
  }
  /** What a claim found at one head: the owners it asks, the rows of the jobs its statement selected, and the rule's
    * plan over them. */
  final case class Reading(pairs: List[ClaimRule.Pair], jobs: Map[UUID, StoredJob], plan: ClaimRule.Plan) {
    /** The rule would change nothing: no job to end and none to take. */
    def idle: Boolean = plan.superseded.isEmpty && plan.exhausted.isEmpty && plan.taken.isEmpty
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
      case ClaimScope.AllOwners =>
        val found = view.getAll(Nil, Vector(User.page()(None, Users.PageRows), Target.page()(None, Users.PageRows), OwnerAccess.preferenceRows(None)))
        val targets = Users.rest(view, Target, found.ranges(1)).map(TargetRow.value).toMap
        val users = Users.rest(view, User, found.ranges(0)).map(UserRow.value).filter(user => user.enabled && targets.get(user.id).exists(t => profiles(t.profile)))
        val preferences = OwnerAccess.byPreference(view, found.ranges(2), policy)
        users.map(user => (user, targets(user.id), preferences(user.id)))
    }
    owners.filter((user, target, indexing) => user.enabled && profiles(target.profile) && indexing.allowed).map((user, target, indexing) => ClaimRule.Pair(user.id, target.profile, target.epoch, indexing.epoch))
      .sortBy(_.owner)(using textOrder).toList
  }

  /** The most Running jobs that a claim judges ([[running]]): each of them decides what the rule may take, so a claim
    * that would not see them all takes nothing. */
  val RunningJobs = 4096
  /** The pairs one statement asks for: each is 64 characters of one parameter, and with its owner's indexing epoch
    * up to 84 of another. */
  val PairsAsked = 1200
  private val asked = "has(splitByChar(',', {pairs:String}), a1[7])"
  /** The Running jobs of the asked owners' target profiles that the rule can end, replace or hold a Running head back
    * for: one whose lease has ended, one of another indexing epoch than its owner's, and one beside which another job
    * of its source and profile is Running (a Running head waits for a Running job of an older revision whatever that
    * job's lease; the store's own units leave no such two, a queue that was planted may hold them). A Running job
    * under a valid lease, in its owner's indexing epoch, beside which no other job of its source and profile is
    * Running is none of the rule's business: it is no candidate, a claim ends it in no way, and the one job that
    * waits for it, its source's Queued head, is left out by the Queued jobs' own condition ([[queued]]). A claim does
    * not read it, so what a claim reads does not grow with the jobs that are being worked on, whether or not their
    * sources have a newer revision waiting. */
  private val running = s"SELECT key, a1[1] AS source, toUInt8(1) AS state FROM (SELECT key, a1 FROM q WHERE n1 = 1 AND $asked AND (t1 <= {now:Int64} " +
    "OR NOT has(splitByChar(',', {epochs:String}), concat(a1[7], ':', a1[6])) OR (a1[1], s2) IN (SELECT a1[1], s2 FROM q WHERE n1 = 1 GROUP BY a1[1], s2 HAVING count() > 1)) " +
    "ORDER BY key ASC LIMIT {bound:UInt64})"
  /** The Queued jobs that a claim may take as far as the queue's row tells: due, with attempts left, of an asked
    * owner's target profile, and with no Running job of their source and profile (which is of an older revision);
    * of those that `filter` admits the first in `order`. */
  private def queued(filter: String, order: String): String = "SELECT key, a1[1] AS source, toUInt8(0) AS state FROM (SELECT key, a1 FROM q " +
    s"WHERE n1 = 0 AND t1 <= {now:Int64} AND toInt64OrZero(a1[5]) < {limit:Int64} AND $asked AND (a1[1], s2) NOT IN (SELECT a1[1], s2 FROM q WHERE n1 = 1)$filter " +
    s"ORDER BY $order LIMIT {most:UInt64})"
  private val waitingOrder = "(a1[3] = '') ASC, toInt64OrZero(a1[3]) ASC, a1[1] ASC"
  /** What a step of the waiting order admits of a Queued job, as the queue's row tells it. */
  private def admitted(step: ClaimRule.Step): String =
    step.bulk.fold("")(bulk => s" AND a1[2] = '${JobRows.queueClass(Some(bulk))}'") + step.sized.fold("")(sized => if (sized) " AND a1[4] != ''" else " AND a1[4] = ''")
  /** The statement of a claim of `order`. */
  def statement(order: Order): String = (running :: (order match {
    // Without the large-job permit a claim leaves out a Queued job that has a window count (it is sized).
    case Order.Today(large) => List(queued(if (large == LargeJobs.Admitted) "" else " AND a1[4] = ''", "s1 ASC, a1[1] ASC"))
    case Order.Waiting(lane) => ClaimRule.steps(lane).map(step => queued(admitted(step), waitingOrder))
  })).mkString(" UNION ALL ")

  /** What a claim of `order` finds at the unit's head ([[Claims]]). */
  def read(view: ReadView, profiles: Set[String], scope: ClaimScope, order: Order, policy: ponygirls.auth.IndexingPolicy): Reading = {
    val asking = pairs(view, profiles, scope, policy)
    val now = Instant.ofEpochMilli(view.stamp)
    if (asking.isEmpty) Reading(Nil, Map.empty, ClaimRule.Plan(Nil, Nil, None, false)) else {
      val text = statement(order)
      val selected = asking.grouped(PairsAsked).toVector.flatMap { group =>
        val found = view.select(SnapshotQuery(text, List(SnapshotTable("q", JobQ.name, "")), List("pairs" -> Parameter.Text(group.map(of => JobRows.pair(of.owner, of.profile)).mkString(",")),
          "epochs" -> Parameter.Text(group.map(of => JobRows.pair(of.owner, of.profile) + ":" + of.indexingEpoch).mkString(",")),
          "now" -> Parameter.Whole(Math.multiplyExact(view.stamp, 1000L)), "limit" -> Parameter.Whole(Jobs.attemptLimit.toLong), "most" -> Parameter.Whole(ClaimRule.maxProbes.toLong),
          "bound" -> Parameter.Whole(RunningJobs + 1L))))(record => (Stored.id(JobQ, record.text("key")), Stored.id(JobQ, record.text("source")), record.whole("state")))
        Check(found.count(_._3 == 1L) <= RunningJobs, "internal", s"more than $RunningJobs jobs of the asked owners are Running")
        found
      }.distinctBy(_._1)
      val keys = selected.map(found => Job.name -> Job.key(found._1)) ++ selected.map(_._2).distinct.map(source => Src.name -> Src.key(source))
      val rows = keys.grouped(ReadLimits.MaxKeys).toVector.flatMap(group => group.zip(Reads.all(view, group).rows)).collect { case (key, Some(row)) => key -> row }
      // The queue's row and the job's are written together: a job the index names has its row, and is unfinished.
      val jobs = rows.collect { case ((kind, _), row) if kind == Job.name => JobRows.value(Job, row.body) }.filter(_.unfinished).map(job => job.id -> job).toMap
      Check(jobs.size == selected.size, "internal", "the queue's index names a job that is not in the queue")
      val sources = rows.collect { case ((kind, _), row) if kind == Src.name => SrcRow.value(row) }.map(source => source.id -> ClaimRule.Source(source.id, source.owner, source.head, !source.tombstone)).toMap
      val queue = ClaimRule.Queue(sources, selected.map(found => jobs(found._1).ruled).toList, now)
      Reading(asking, jobs, order match {
        case Order.Today(large) => ClaimRule.today(queue, asking, large, _ => true)
        case Order.Waiting(lane) => ClaimRule.waiting(queue, asking, lane, _ => true)
      })
    }
  }
  /** A claim's unit of its own before it selects: the Running jobs of older revisions that the rule ends superseded at
    * this unit's head. */
  def supersede(view: WriteView, reading: Reading): Unit = Partials.superseded(view, reading.plan.superseded.map(job => reading.jobs(job.id)))
  /** A claim's take, one unit: the rule's plan at this unit's head applied, the jobs it ends `lease-exhausted` and the
    * job it takes, Running under a new fence in its owner's epochs, leased from the unit's stamp, its window counts
    * cleared, the attempts the rule charges added; its last failure and its count of consecutive failures stay.
    * `revision`: the claimed revision's row, read where the caller says (a revision's row never changes, so one that
    * was read before the unit is the row of this head as long as the source lives, which the rule has judged).
    * `messages`: the reader of the claimed revision's messages. */
  def take(view: WriteView, reading: Reading, leaseSeconds: Int, revision: (UUID, Int) => StoredRevision, messages: (String, StoredRevision) => chronicle.ClaimedMessages): Option[Claim] = {
    supersede(view, reading)
    reading.plan.exhausted.map(job => reading.jobs(job.id)).foreach { job =>
      JobRows.put(view, job.copy(state = JobState.Failed, error = Some("lease-exhausted"), failureStage = None, until = None, fence = job.fence + 1))
    }
    reading.plan.taken.map { taken =>
      val job = reading.jobs(taken.job.id)
      val claimed = job.copy(state = JobState.Running, attempts = job.attempts + taken.charge, fence = job.fence + 1, indexingEpoch = taken.pair.indexingEpoch,
        targetEpoch = taken.pair.targetEpoch, until = Some(Math.addExact(view.stamp, Math.multiplyExact(leaseSeconds.toLong, 1000L))), completed = 0, total = None)
      JobRows.put(view, claimed)
      val stored = revision(claimed.source, claimed.revision)
      val snapshot = stored.request
      val reader = messages(taken.pair.owner, stored)
      Claim(claimed.id, claimed.source, claimed.revision, claimed.fence, claimed.profile, snapshot, taken.pair.owner, taken.pair.targetEpoch, claimed.run,
        RevisionBinding.captured(stored.binding, claimed.source, claimed.revision, snapshot, reader), reader, new ClickHouseAttempt(claimed.retryEpoch), taken.pair.indexingEpoch, taken.facts)
    }
  }
  /** The row of a claimed revision; a claim of a revision that is not there has nothing to index. */
  def revision(view: ReadView, source: UUID, revision: Int): StoredRevision =
    view.get(Rev.name, RevRow.key(source, revision)).map(RevRow.value).getOrElse(throw DomainError("stale-claim", "archive revision no longer exists"))
}

/** `JobClaims` of the storage: a claim of either order as a read and then units ([[Claims]]). */
private[clickhouse] trait ClaimPorts extends JobClaims with StorageUnits {
  def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, large: LargeJobs): Option[Claim] = claimed(profiles, scope, leaseSeconds, Claims.Order.Today(large))
  /** No claim of this storage ends `Contended`: no unit holds a job against another, so no candidate is passed. */
  def claimInLane(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, lane: ClaimLane): ClaimOutcome =
    claimed(profiles, scope, leaseSeconds, Claims.Order.Waiting(lane)).fold(ClaimOutcome.Idle)(ClaimOutcome.Claimed(_))
  /** A claim: a unit that only reads, and units that write only where that read found work ([[Claims]]). The read also
    * fetches the row of the revision it would claim, outside the writers' queue: a revision's row never changes, and
    * the unit that takes the job has judged at its own head that the revision's source lives. A claim that finds
    * nothing to end and nothing to take has sent no block. */
  private def claimed(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, order: Claims.Order): Option[Claim] = {
    Check(profiles.nonEmpty && leaseSeconds >= 0, "invalid", "invalid claim profiles or lease")
    Check(profiles.subsetOf(knownProfiles), "unavailable", "index policy is not executable; explicit rebuild required")
    val (idle, superseding, read) = reading { view =>
      val found = Claims.read(view, profiles, scope, order, indexingPolicy)
      (found.idle, found.plan.superseded.nonEmpty, found.plan.taken.map(taken => Claims.revision(view, taken.job.source, taken.job.revision)))
    }
    if (idle) None else {
      if (superseding) unit(Units.Supersede)(view => Claims.supersede(view, Claims.read(view, profiles, scope, order, indexingPolicy)))
      unit(Units.Claim) { view =>
        Claims.take(view, Claims.read(view, profiles, scope, order, indexingPolicy), leaseSeconds,
          (source, revision) => read.filter(stored => stored.source == source && stored.revision == revision).getOrElse(Claims.revision(view, source, revision)), claimedMessages)
      }
    }
  }
}
