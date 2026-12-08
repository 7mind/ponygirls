package chronicle.storage.mongodb

import chronicle.{Claim, ClaimAttempt, DomainError}
import java.util.concurrent.atomic.AtomicBoolean

/** What this storage keeps with a claim between the calls of its attempt (`ClaimAttempt`): the budget epoch of the
  * job's annotation ledger at the take, by which the ledger's documents of the claim are keyed (it changes only with
  * the job's fence, so a claim that is current has its job's), and whether the attempt committed progress
  * ([[advance]]: an accepted or kept answer, an accepted part, a recorded part of a publication). A publication has
  * no last phase on this store, so the attempt's resume hint names nothing (`SessionArchive`, ''Publications''). */
final class MongoAttempt private[mongodb] (private[mongodb] val retryEpoch: Long) extends ClaimAttempt {
  private val advanced = new AtomicBoolean(false)
  /** The attempt committed progress: its next failure restarts the job's count of consecutive failures, and its
    * next renewal returns that count to 0 (`SessionArchive`, ''Holds''). */
  private[mongodb] def advance(): Unit = advanced.set(true)
  private[mongodb] def progressed: Boolean = advanced.get
  override def toString: String = "MongoAttempt"
}
private[mongodb] object MongoAttempt {
  /** The attempt this storage handed out with `claim`; a claim that carries another store's, or none, was not made
    * here: `internal`. Every operation that reads a claim's attempt reads it here, so none takes a claim of another
    * kind (`ClaimAttempt`), whatever else the claim says. */
  def of(claim: Claim): MongoAttempt = claim.attempt match {
    case own: MongoAttempt => own
    case _ => throw DomainError("internal", "the claim's attempt was not handed out by this archive")
  }
  /** The budget epoch by which a unit names the ledger's documents of `claim` before it has read the job: the
    * attempt's ([[of]]: `internal` for a claim that was not made here). */
  def epoch(claim: Claim): Long = of(claim).retryEpoch
}
