package chronicle

import chronicle.api.JobState
import java.time.Instant
import java.util.UUID

/** A job's row of the queue as a store keeps it: what a claim's rule reads of it (ClaimRule.Job) and what its attempts
  * left in it. `until`: the end of its lease while it is Running, of its hold while it is Queued; `total` and
  * `completed`: its window counts; `error` and `consecutive`: the code of its last recorded failure and its count of
  * failures in a row without progress. */
final case class QueueRow(state: JobState,attempts: Int,fence: Long,until: Option[Instant],indexingEpoch: Long,waitingSince: Option[Instant],bulk: Option[Boolean],total: Option[Int],completed: Int,error: Option[String],consecutive: Int)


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
