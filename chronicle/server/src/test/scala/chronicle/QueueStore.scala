package chronicle

import chronicle.api.JobState
import java.time.Instant
import java.util.UUID

/** A job's row of the queue as a store keeps it: what a claim's rule reads of it (ClaimRule.Job) and what its attempts
  * left in it. `until`: the end of its lease while it is Running, of its hold while it is Queued; `total` and
  * `completed`: its window counts; `error` and `consecutive`: the code of its last recorded failure and its count of
  * failures in a row without progress. */
final case class QueueRow(state: JobState,attempts: Int,fence: Long,until: Option[Instant],indexingEpoch: Long,waitingSince: Option[Instant],bulk: Option[Boolean],total: Option[Int],completed: Int,error: Option[String],consecutive: Int)

/** A store's queue at `now`, an instant of the store's clock: every job with its source, and every user as an owner.
  * The facts that the rule of a claim reads (ClaimRule), and the ones the suites' own model of the orders reads
  * (ClaimOrderFixtures). */
final case class QueueSnapshot(now: Instant,rows: List[QueueSnapshot.Row],owners: Map[String,QueueSnapshot.Owner]) {
  /** The queue as the claim's rule reads it. */
  def rule: ClaimRule.Queue = ClaimRule.Queue(rows.map(row => row.job.source -> ClaimRule.Source(row.job.source,row.owner,row.head,!row.tombstone)).toMap,rows.map(_.job),now)
  /** The owners a claim asks (JobClaims), in the order of their ids: enabled, indexing on, the target profile one of
    * `profiles`, in `scope`. */
  def pairs(profiles: Set[String],scope: ClaimScope): List[ClaimRule.Pair] = owners.values.toList.filter { owner =>
    owner.enabled && owner.allowed && profiles(owner.profile) && (scope match { case ClaimScope.AllOwners => true; case ClaimScope.Owner(id) => owner.id==id })
  }.sortBy(_.id).map(owner => ClaimRule.Pair(owner.id,owner.profile,owner.targetEpoch,owner.indexingEpoch))
}
object QueueSnapshot {
  /** A job with its source's owner, head revision and tombstone. */
  final case class Row(job: ClaimRule.Job,owner: String,head: Int,tombstone: Boolean)
  /** A user as an owner: whether it is enabled, its target, whether its indexing is on, and its indexing epoch. */
  final case class Owner(id: String,enabled: Boolean,profile: String,targetEpoch: Long,allowed: Boolean,indexingEpoch: Long)
}

/** What the suites of the claim's orders arrange and read of a store's queue beside the archive's port; both backends
  * honour every member (ContractStore). */
trait QueueHooks {
  /** The job's row of the queue. */
  def queueRow(job: UUID): QueueRow
  /** Writes the job's row as `change` makes it of the row as it stands: a state that a case needs without the operations
    * that lead to it. A changed fence ends the claims handed out before. */
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit
  /** The whole queue at one instant of the store's clock. */
  def queue: QueueSnapshot
  /** Sets the owner's target epoch, its target profile kept. */
  def targetEpoch(owner: String,epoch: Long): Unit
  /** Sets the owner's indexing choice and its indexing epoch as given. */
  def indexing(owner: String,allowed: Boolean,epoch: Long): Unit
  /** The owner turns its indexing on or off, as the account's preference does: the indexing epoch advances exactly when
    * that changes whether the owner's indexing is on. */
  def chooseIndexing(owner: String,on: Boolean): Unit
  /** Enables a user that `disable` disabled. */
  def enable(user: String): Unit
  /** The owner's bulk retry of its failed jobs, its plan confirmed (RetryFailedJobs): the Failed jobs of the owner's
    * target profile for the head revisions of its live sources are queued again under a new fence and a new annotation
    * budget, their attempts and counts cleared, all waiting from one time, the apply's, as bulk work; their last failure
    * stays. Returns how many. */
  def retryFailed(owner: String): Long
}
