package chronicle

import chronicle.api.*
import java.time.Instant
import java.util.UUID

/** ActivityQueueSql for a store without SQL: Activity's claim-order view of a queue that a store read out (QueueSnapshot),
  * as `viewer` sees it in a deployment that executes the profiles `claimed` and runs the claim order `view`, every lease
  * and hold judged at `at`, the read's observation instant (ActivityQueueSql.observed), whatever the store's clock said
  * when the queue was read.
  *
  * The scheduler's predicates and orders are the claim's own, from ClaimRule, where ActivityQueueSql takes them from Jobs
  * and ClaimOrder: claimable, leased, invalidated, sized, permitOnly, what a claim's first phase ends, a candidate, the
  * lanes' preferred steps and both orders. Stated here is only what exists nowhere but in ActivityQueueSql: the reasons in
  * their precedence (`reason`), the ranks (`ranks`) and the counts (`summary`).
  *
  * Where SQL's three-valued logic decides in ActivityQueueSql, its outcome is stated: a Running job without a lease makes
  * `lease_until>at` and `lease_until<at` unknown, so it is neither leased nor claimable (RunningWithoutLease, no
  * candidate), as ClaimRule's Option.exists answers; a Queued job without a hold is not held; `min` and the class of a
  * job skip an absent `waiting_since` and name an absent `bulk` unclassified. */
private[chronicle] final class MemoryActivityQueue(snapshot: QueueSnapshot,val viewer: QueueSnapshot.Owner,claimed: Set[String],view: ActivityClaimOrderView,at: Instant) {
  private val queue=snapshot.rule.copy(now=at)
  /** `eligible`: the owners a claim visits (enabled, indexing on, their target profile among the claimed ones) with their
    * epochs, in the order in which the store's claim of today's order asks them: the order that the store which read the
    * queue out stated with it (QueueSnapshot.ownerOrder), where ActivityQueueSql's `ORDER BY owner` is the database's
    * collation. The ranks of today's order are counted owner by owner in it, so they are the claim's only in the store's
    * own order. */
  private val pairs=snapshot.pairs(claimed,ClaimScope.AllOwners)
  /** The queue as a claim selects from it: once its first phase (ClaimRule.superseded; `supersedeEndedLeases`) ended the
    * Running jobs of older revisions that cannot write again, which therefore hold up no head. */
  private val relieved=queue.without(ClaimRule.superseded(queue,pairs))
  /** `claim_queue`: the candidates of every eligible owner, the set a claim chooses from (ActivityQueueSql.candidate is
    * ClaimRule.candidate after that first phase). */
  private val candidates: Set[UUID]=pairs.flatMap(pair => relieved.jobs.filter(job => ClaimRule.candidate(relieved,job,pair))).map(_.id).toSet
  /** `ranked` (ActivityQueueSql.rank): how many candidates of all eligible owners the order in force takes before a
    * candidate, where that order gives it one rank.
    *  - Waiting: a candidate's rank among those that the preferred step of one lane kind admits (`step_group`: a large lane's
    *    the sized ones, a bulk lane's the unsized bulk ones, a fresh lane's the unsized fresh ones), in the waiting order
    *    (ClaimRule.laneCandidates); an unclassified unsized candidate, which only a large lane's second step takes, has none.
    *  - SourceId: the rank in today's order over all candidates, owner by owner and within an owner by source id
    *    (ClaimRule.headCandidates with the permit); with more than one lane only of a candidate that needs a permit
    *    (ClaimRule.permitOnly): a lane without one takes the others in another order, and they are given none either
    *    where every lane holds a permit (ActivityQueueSql.rank: the rule is by the number of lanes). */
  private val ranks: Map[UUID,Long]=(view.mode match {
    case ClaimOrderMode.Waiting(_,_) =>
      List(ClaimLane.Kind.Large,ClaimLane.Kind.Bulk,ClaimLane.Kind.Fresh).flatMap(kind => ClaimRule.laneCandidates(relieved,pairs,ClaimRule.steps(ClaimLane(0,kind)).head).map(_._1).zipWithIndex)
    case ClaimOrderMode.SourceId =>
      pairs.flatMap(pair => ClaimRule.headCandidates(relieved,pair,LargeJobs.Admitted)).zipWithIndex.filter((job,_) => view.lanes<=1 || ClaimRule.permitOnly(job))
  }).map((job,rank) => job.id -> rank.toLong).toMap
  /** `blocker`: the Running jobs of older revisions of `job`'s source and profile that a claim's first phase does not end
    * (ClaimRule.endedOlder ends one whose lease is not valid or whose indexing epoch is behind the owner's). */
  private def blockers(job: ClaimRule.Job): List[ClaimRule.Job] =
    queue.jobs.filter(older => older.state==JobState.Running && older.source==job.source && older.profile==job.profile && older.revision<job.revision && !ClaimRule.endedOlder(older,job.revision,viewer.indexingEpoch,at))
  private val large=view.mode match { case ClaimOrderMode.SourceId => "AwaitingLargePermit"; case ClaimOrderMode.Waiting(_,_) => "AwaitingLargeLane" }
  /** ActivityQueueSql.reason: why the job is not running, the first of the CASE's branches that holds, by its name there
    * (ActivityQueueSql.waiting makes the reply's value of it). None: a job that is not current (an older revision, another
    * profile than its owner's target), a finished one, one running under a valid lease, and a Queued one that no claim
    * takes because its attempts are spent. */
  private def reason(job: ClaimRule.Job,current: Boolean,older: Option[Int]): Option[String] =
    if(!current || !Set(JobState.Queued,JobState.Running)(job.state)) None
    else if(!viewer.allowed) Some("IndexingOff")
    else if(!claimed(job.profile)) Some("ProfileNotRun")
    else if(ClaimRule.invalidated(job,viewer.indexingEpoch)) Some("AwaitingReclaim")
    else if(ClaimRule.leased(job,at)) None
    else if(job.state==JobState.Running) Some(if(job.until.isEmpty) "RunningWithoutLease" else if(job.attempts>=Jobs.attemptLimit) "LeaseExhaustedPending" else "LeaseExpiredAwaitingReclaim")
    else if(job.until.exists(_.isAfter(at))) Some("Held")
    else if(older.nonEmpty) Some("BlockedByOlderRevision")
    else if(ClaimRule.sized(job)) Some(large)
    else if(ClaimRule.claimable(job,viewer.indexingEpoch,at)) Some("Queued")
    else None
  /** A row of `queue`: one of the viewer's jobs as the queue keeps it, whether it is current (the job of the owner's
    * target profile for its source's head revision), its reason, the newest older revision that holds it up, and whether
    * a claim may take it now (it is in `claim_queue`: the viewer is enabled, so its current jobs are candidates exactly
    * when its indexing is on, its profile is executed and the claim's predicates hold). */
  final case class Entry(job: ClaimRule.Job,current: Boolean,waiting: Option[String],older: Option[Int],candidate: Boolean)
  /** `queue`: every job of the viewer's live sources, of whatever revision and profile. */
  private val entries: Map[UUID,Entry]=snapshot.rows.filter(row => row.owner==viewer.id && !row.tombstone).map { row =>
    val job=row.job; val current=job.revision==row.head && job.profile==viewer.profile; val older=blockers(job).map(_.revision).maxOption
    job.id -> Entry(job,current,reason(job,current,older),older,candidates(job.id))
  }.toMap
  def entry(job: UUID): Entry = entries(job)
  /** A job's claim-order entry (the columns PostgresActivity.jobPage reads of `queue` and `ranked`): `ahead` only of a job
    * a claim may take now, the hold's end only of a Queued job. */
  def claimOrder(id: UUID): ActivityJobClaimOrder = {
    val row=entries(id); val job=row.job
    ActivityJobClaimOrder(id,job.waitingSince.map(_.toString),job.bulk,ActivityQueueSql.waiting(row.waiting,job.until.filter(_ => job.state==JobState.Queued),row.older),ranks.get(id).filter(_ => row.candidate))
  }
  /** ActivityQueueSql.classes and largeLane as PostgresActivity.queue reads them: per class of the viewer's jobs (bulk,
    * fresh, or unclassified without a class) those with a reason, the candidates, the held ones, the ones awaiting reclaim
    * and the oldest wait of those with a reason; the jobs awaiting a large-job lane or permit and the least rank of the
    * candidates among them; and the current Running jobs without a reason. */
  def summary: ActivityQueue = {
    val all=entries.values.toList
    def of(bulk: Option[Boolean]): ActivityClassQueue = {
      val rows=all.filter(_.job.bulk==bulk); val waiting=rows.filter(_.waiting.nonEmpty)
      ActivityClassQueue(waiting.size.toLong,rows.count(_.candidate).toLong,waiting.count(_.waiting.contains("Held")).toLong,
        waiting.count(_.waiting.exists(Set("AwaitingReclaim","LeaseExpiredAwaitingReclaim"))).toLong,waiting.flatMap(_.job.waitingSince).minOption.map(_.toString))
    }
    val awaiting=all.filter(_.waiting.exists(ActivityQueueSql.large.contains))
    ActivityQueue(ActivityQueueSql.claimOrder(view.mode),of(Some(false)),of(Some(true)),of(None),awaiting.size.toLong,awaiting.filter(_.candidate).flatMap(row => ranks.get(row.job.id)).minOption,
      all.count(row => row.current && row.job.state==JobState.Running && row.waiting.isEmpty).toLong)
  }
}
