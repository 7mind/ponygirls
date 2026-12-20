package chronicle

import java.util.UUID
import io.circe.Json

/** A bounded interval of accepted decisions. The envelope's negative fence is never normal job authority. */
final case class PrefixLease(claim: Claim,token: UUID,first: Int,ready: Int) {
  def requireRead(key: CheckpointKey): Unit =
    Check(key.window>=first && key.window<ready && (key.stage==IndexingStage.Embedding ||
      (key.stage==IndexingStage.Annotation && key.part==0)),"invalid","checkpoint outside the leased prefix")
  def requireWrite(key: CheckpointKey): Unit = {
    requireRead(key)
    Check(key.stage==IndexingStage.Embedding,"invalid","a prefix can only save embedding parts")
  }
}

/** A separate, non-publishing lease on an annotation run's committed prefix. A job that has no more annotation
  * work hands off to the ordinary embedding pass, invalidating any prefix lease. That pass alone publishes.
  * Offers and tickets never change the normal claim, attempt budget, or provider hold. A crash before an offer
  * replays the accepted decision; a crash during embedding leaves committed parts for the next ticket.
  *
  * The job must be its enabled, indexed owner's live head, Queued or Running under the same run, profile and
  * authority epochs. An annotation provider hold permits a ticket, a database hold does not. Each use rechecks
  * the token, store-clock expiry, issued range and immutable revision binding. Stale operations refuse with
  * `stale-claim`, except `finishPrefix` which returns false. User retry or a new run forgets the offer. */
trait PrefixClaims {
  /** Following a durable decision, extend the ready range `[first,ready)` from the publication cut. */
  def offerPrefix(claim: Claim,first: Int,ready: Int): Unit
  def claimPrefix(profiles: Set[String],leaseSeconds: Int): Option[PrefixLease]
  def authorizePrefix(ticket: PrefixLease): Unit
  /** Extend this token from the store clock, never a later grant or the main claim. Stale returns false. */
  def renewPrefix(ticket: PrefixLease,leaseSeconds: Int): Boolean
  def prefixCheckpoint(ticket: PrefixLease,key: CheckpointKey): Option[Json]
  def savePrefix(ticket: PrefixLease,key: CheckpointKey,value: Json): Unit
  /** Revoke the ticket. A success acknowledges only the offered range it took, never a later extension. */
  def finishPrefix(ticket: PrefixLease,completed: Boolean,delaySeconds: Int): Boolean
}

/** A worker lane of the waiting claim order (indexing-claim-order spec §5.3, `indexing.claimOrder` "waiting"): the first
  * `largeLanes` lanes each own a large-job permit and take sized jobs first; the next `bulkLanes` lanes prefer bulk work,
  * the others fresh work. */
final case class ClaimLane(index: Int,kind: ClaimLane.Kind) {
  def large: LargeJobs = if(kind==ClaimLane.Kind.Large) LargeJobs.Admitted else LargeJobs.Skipped
}
object ClaimLane {
  enum Kind { case Large,Bulk,Fresh }
  /** The lane table (`indexing.largeLanes`, `indexing.bulkLanes`): lanes 0 to `largeLanes`-1 are large, the next
    * `bulkLanes` bulk, the rest fresh. */
  def of(index: Int,largeLanes: Int,bulkLanes: Int): ClaimLane =
    ClaimLane(index,if(index<largeLanes) Kind.Large else if(index<largeLanes+bulkLanes) Kind.Bulk else Kind.Fresh)
}
/** A claim of the waiting order: a claimed job, no candidate, or candidates that kept changing under the claim's probes
  * (ClaimOrder.maxProbes); the lane waits after the last two alike. */
enum ClaimOutcome {
  case Claimed(claim: Claim)
  case Idle
  case Contended
}

/** The claims of the indexing queue: how a worker takes one attempt of a job, in one of two orders
  * (`indexing.claimOrder`). The rule of both is [[ClaimRule]]'s, the same for every store; what a claim then is and how
  * it ends is [[SessionArchive]]'s.
  *
  * '''Whom a claim asks.''' The owners in `scope` that are enabled, whose indexing is on and whose target profile is one
  * of `profiles`, each as the claim finds it: with its target profile, its target epoch and its indexing epoch. The
  * claim and a change of such an owner (it is disabled, its target moves, its indexing choice changes) take effect one
  * after the other, and a claim may wait for such a change, or be refused for it by a store that cannot make the later
  * of two units of work wait (''Failures of the store''): no job is taken under a target or an indexing epoch that is
  * not its owner's at the take.
  *
  * '''What it may take.''' A ''candidate'' is the job of such an owner's target profile for the head revision of one of
  * the owner's live sources, when it is ''claimable'' and no job of an older revision of that source and profile is
  * Running. `ForStage` asks all owners but excludes jobs handed to the other stage from candidate selection before
  * ordering and probe limits. Both stages may take an unrouted job. A retry or new run clears the routing hint.
  * Ordinary unfiltered claims ignore hints. Neither a repair nor a predecessor check is filtered by stage. Claimable (ClaimRule.claimable): Queued and not held (it has no hold, or the store's clock has reached the
  * hold's end), or Running with a lease whose end the store's clock has passed, either with fewer than
  * Jobs.attemptLimit attempts charged; or, whatever its lease and its attempts, Running in another indexing epoch than
  * its owner's current one. A Complete or a Failed job is never claimable.
  *
  * '''What it ends on its way.''' Before it selects, a claim ends superseded the Running jobs of older revisions of the
  * asked owners' sources, of their target profiles, whose lease is no longer valid or whose indexing epoch is older
  * than their owner's (ClaimRule.endedOlder): they cannot write again, and they no longer hold up their head jobs. A
  * job that is such when the claim begins is ended before the claim's take and stays ended whatever becomes of the
  * take. One that becomes such only while the claim is under way (its lease ends, or its source's head moves on, after
  * the claim began) is ended by this claim or left to a later one: a store may end it in the unit of the claim's take,
  * where a claim that fails has not ended it. With each owner it asks for a job (the waiting order: all of them;
  * today's order: up to the owner whose job it takes) it also ends Failed `lease-exhausted` a head job whose Running
  * attempt of the owner's indexing epoch has an ended lease and was the job's last (ClaimRule.leaseExhausted), in the
  * unit of its take: a claim that fails has ended none, one that takes nothing has. Both only for sources that are
  * free; a later claim ends what this one could not. A claim that finds nothing to end and no candidate to take writes
  * nothing: a store may run such a claim as a unit of work that only reads.
  *
  * '''Free, and never held up by a claim.''' No claim is held up for as long as another attempt's work lasts, and a
  * job that is free is taken by the first claim that asks for it. How a claim meets the units of work beside it is
  * the store's way of keeping two units apart, of which the port allows two:
  *  - ''A store on which a unit of work holds the sources and jobs it works on'' (PostgreSQL). To select and to
  *    take, a claim waits for no unit of work that holds a source or a job (another claim, a write of a claim, a
  *    revision switch, a retry): what is held when the claim asks is not free, and the claim goes on to its next
  *    candidate. A claim never waits for another claim. A candidate whose source is held is not seen at all. A
  *    candidate the claim found and could not take, because another claim took it first or its job is held, is
  *    ''passed''; ClaimRule.maxProbes bounds how many a claim passes (per owner in today's order, in all in the
  *    waiting order).
  *  - ''A store that holds nothing and orders its units of work that write'' (an in-memory archive; a store without
  *    row locks). In one process a claim waits for the units in front of it and for nothing else, and each of them is
  *    short: a unit lasts no longer than the store lets one unit last ([[StorageFailureClass.DeadlineExceeded]]).
  *    Between processes it never waits: a claim that the commit of another process's unit overtook is refused
  *    ([[StorageFailureClass.ConflictWithWriter]]), has taken and ended nothing, and its caller makes it again. Such
  *    a store never finds a candidate held: it passes none, reaches no bound and never ends `Contended`.
  *
  * '''Exclusive.''' The take is one atomic unit: the job is Running under a new fence, in its owner's indexing epoch,
  * leased until `leaseSeconds` after the store's clock at the take, its window counts cleared; one attempt is charged,
  * or none when the take replaces a Running attempt of another indexing epoch; the job's last failure and its count of
  * consecutive failures stay as they were. Of the claims that ask for one job at the same time at most one takes it,
  * and with the take every earlier claim of the job stops being current: a job has at most one current claim, the one
  * with its fence. The job is, at the take, the job of its source's head revision: no revision switch of that source
  * takes effect between the claim's reading of the head and the take. The claim carries the claimed revision's envelope,
  * its binding and a reader of its messages.
  *
  * '''The store's clock.''' The ends of holds and leases are judged by the store's clock at the moment the claim reads
  * the job, and the new lease is counted from the store's clock at the take. The time since which a job waits (the
  * waiting order) is the store's time of the unit of work that queued it, or is inherited: a source's first job waits
  * from its ingest as fresh work; the job a revision switch queues inherits the time and the class of the unfinished
  * job it replaces (Jobs.successorOrder), else waits from the switch as fresh work; the owner's retry of one job queues
  * it from the retry as fresh work; a bulk retry, a mass retry and an owner rebuild queue their jobs from one time,
  * the apply's, as bulk work; a claim, a deferral, a hold, a failure record and a reclaim keep both.
  *
  * '''Failures of the store.''' A claim that the store itself fails ([[StorageFailure]]) gave its caller no job. After a
  * failure of the class [[StorageFailureClass.ConflictWithWriter]] (another writer committed first), of
  * [[StorageFailureClass.DeadlineExceeded]] (the unit ran longer than the store lets one unit last, `unit-too-long`) or
  * of [[StorageFailureClass.UnitTooLarge]] (it would change more than the store lets one unit change, as a claim that
  * ends very many jobs on its way can) nothing of the claim's take exists: no job was taken and none charged; after
  * any other failure a job may have been taken, and its claim then runs out with its lease. What the claim ended as
  * a unit of its own before it failed stays. */
trait JobClaims {
  /** A claim of today's order (`indexing.claimOrder` "source-id"): the owners in `scope`, in the order of their ids, are each
    * asked for a job the claim may take (claimable, of a profile in `profiles`, a large one as `large` says) until one is
    * taken: Running under a new fence, leased for `leaseSeconds`. None when none is taken. A job the claim asked for and
    * could not take, because another claim took it first or another transaction holds it, is passed: the claim asks the
    * same owner for its next job. It leaves an owner for the next one only when the owner has no job left that it can
    * take, or after passing ClaimOrder.maxProbes of that owner's jobs. So while an owner has a job the claim may take that
    * stays free for the whole claim (no other claim takes it, no other transaction holds it or its source), the claim
    * returns neither a later owner's job nor None, unless it passed ClaimOrder.maxProbes other jobs of that owner first.
    * An in-memory archive claims one at a time and passes none.
    *
    * Within an owner the candidates are asked in the order of their sources' ids (ClaimRule.sourceOrder); the order of
    * the owners' ids is the store's order of text. A claim without the large-job permit (`large` Skipped) leaves out a
    * candidate that is sized (Queued with a window count: a deferral recorded it) or whose recorded window count is
    * above LargeJobs.windows (ClaimRule.permitOnly). */
  def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, large: LargeJobs): Option[Claim]
  final def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int): Option[Claim] = claim(profiles,scope,leaseSeconds,LargeJobs.Admitted)
  /** A claim of the waiting order (`indexing.claimOrder` "waiting") for `lane`. The candidates of all asked owners make
    * one queue, in the order of the time since which each waits, a job without one last, and within one time in the
    * order of the sources' ids (ClaimRule.waitingOrder): no owner comes before another. The lane asks its steps in turn
    * (ClaimRule.steps): a large lane the sized candidates (Queued with a window count: deferred to the large lanes),
    * then any candidate; a bulk lane the unsized candidates of the bulk class, then the unsized fresh ones; a fresh lane
    * the unsized fresh ones, then the unsized bulk ones. A class lane takes no sized candidate. Of a step the claim takes the first
    * candidate that is free when it asks; one it passes is left out for the rest of the claim and the step is asked
    * again; the next step is asked only when the step has no candidate left.
    *  - `Claimed`: the job, Running under a new fence and leased for `leaseSeconds`, with the `facts` of what the claim
    *    saw of it (ClaimFacts: the lane, the step that took it, the state and the lease it replaced, since when it
    *    waited, its class).
    *  - `Idle`: no step has a free candidate.
    *  - `Contended`: ClaimRule.maxProbes probes of the claim took nothing: candidates it passed, and candidates that
    *    changed between its finding them and its hold on their jobs, after which it asks the same step again.
    * So while a candidate of a step stays free and unchanged for the whole claim, the claim takes neither a candidate
    * after it in the order, nor a candidate of a later step, nor ends `Idle`, unless it ends `Contended` first. */
  def claimInLane(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, lane: ClaimLane): ClaimOutcome
}
