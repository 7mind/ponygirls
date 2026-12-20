package chronicle.storage.memory

import chronicle.*

import java.util.UUID

/** What the in-memory claim reads and changes of the archive that keeps the queue (MemoryArchive). */
trait MemoryQueue {
  /** The queue as it stands, at the instant by which this operation judges leases and holds. */
  def snapshot: QueueSnapshot
  /** A routing hint excludes only a take, never a repair or a blocking predecessor. */
  def excluded(scope: ClaimScope): Set[UUID]
  /** Ends the selected jobs superseded in the claim’s first unit (Jobs.supersede). */
  def supersede(jobs: List[UUID]): Unit
  /** Ends the job Failed `lease-exhausted` under a new fence. */
  def exhaust(job: UUID): Unit
  /** The take: the job Running under a new fence in the pair's epochs, `charge` attempts more, leased for
    * `leaseSeconds` from the store's clock, its window counts cleared; the claim with `facts`. */
  def take(job: UUID,pair: ClaimRule.Pair,scope: ClaimScope,charge: Int,leaseSeconds: Int,facts: Option[ClaimFacts]): Claim
}

/** The claims of the in-memory archive, in both orders (JobClaims): [[ClaimRule]] asked over the queue as it stands and
  * its answer applied, nothing decided here.
  *
  * What cannot occur in memory. The archive runs one operation at a time, and nothing beside a claim holds a source or
  * a job while the claim runs, so every candidate is free: no candidate is passed, the bound of ClaimRule.maxProbes is
  * never reached (today's order never leaves an owner that has a candidate; the waiting order never ends
  * `Contended`), and no candidate changes between the claim's finding it and its take. The cases of those outcomes are
  * PostgreSQL's alone (ClaimHeadConcurrencyTest, ClaimOrderConcurrencyTest, ClaimOrderAuthorityTest, the lock cases of
  * ClaimOrderLaneTest); the rule's own handling of a candidate that is not free is pinned without a store
  * (ClaimRuleTest). */
object MemoryClaims {
  /** A claim of today's order. `take` runs the claim's second unit (what it ends `lease-exhausted`, and its take), which
    * the archive may fail as a whole; the supersession before it is a unit of its own and stays. */
  def claim(queue: MemoryQueue,profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,large: LargeJobs)(take: (=> Option[Claim]) => Option[Claim]): Option[Claim] = {
    val snapshot=queue.snapshot
    applied(queue,ClaimRule.today(snapshot.rule.copy(excluded=queue.excluded(scope)),snapshot.pairs(profiles,scope),large,_ => true),scope,leaseSeconds,take)
  }
  /** A claim of the waiting order for `lane`; `take` as in `claim`. */
  def claimInLane(queue: MemoryQueue,profiles: Set[String],scope: ClaimScope,leaseSeconds: Int,lane: ClaimLane)(take: (=> Option[Claim]) => Option[Claim]): ClaimOutcome = {
    val snapshot=queue.snapshot
    val plan=ClaimRule.waiting(snapshot.rule.copy(excluded=queue.excluded(scope)),snapshot.pairs(profiles,scope),lane,_ => true)
    applied(queue,plan,scope,leaseSeconds,take).fold(if(plan.contended) ClaimOutcome.Contended else ClaimOutcome.Idle)(ClaimOutcome.Claimed(_))
  }
  private def applied(queue: MemoryQueue,plan: ClaimRule.Plan,scope: ClaimScope,leaseSeconds: Int,take: (=> Option[Claim]) => Option[Claim]): Option[Claim] = {
    if(plan.superseded.nonEmpty) queue.supersede(plan.superseded.map(_.id))
    take {
      plan.exhausted.foreach(job => queue.exhaust(job.id))
      plan.taken.map(taken => queue.take(taken.job.id,taken.pair,scope,taken.charge,leaseSeconds,taken.facts))
    }
  }
}
