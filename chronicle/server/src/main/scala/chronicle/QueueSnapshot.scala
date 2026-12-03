package chronicle

import java.time.Instant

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
