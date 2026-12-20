package chronicle.storage.mongodb

import chronicle.{Check, Claim, ClaimRule, DomainError, OwnerTarget, PrefixLease}
import chronicle.api.JobState
import java.time.Instant
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** What a unit knows of a claim in its state: the documents a claim's standing is judged by, as the unit read them
  * ([[Authority]]), and `judged`, the instant by which the unit judges the claim's lease ([[JobDocs.judged]]).
  *
  * The revision's own document is not among them. A revision's document is written once and goes only with its
  * source: a source that lives with a head not older than the claim's revision has that revision, with the binding
  * the claim was handed. So the source stands for the revision, whose document holds the revision's envelope and
  * would travel with every renewal. That the claim itself is of that revision is its binding's own comparison.
  *
  * @param indexing the owner's indexing as the unit finds it ([[StorageUnits.ownerIndexing]])
  * @param executed whether this deployment executes the claim's profile */
private[mongodb] final case class Standing(claim: Claim, job: Option[StoredJob], source: Option[StoredSource], user: Option[StoredUser], target: Option[OwnerTarget],
  indexing: Indexing, executed: Boolean, judged: Instant) {
  /** The claim's owner is enabled and has the claim's target, whatever its indexing. */
  def targeted: Boolean = user.exists(_.enabled) && target.contains(OwnerTarget(claim.profile, claim.targetEpoch)) && executed
  /** The owner's indexing admits the claim: on, in the claim's indexing epoch. */
  def admitted: Boolean = indexing.allowed && indexing.epoch == claim.indexingEpoch
  /** The head revision of the claim's live source, while it is not older than the claim's revision. */
  def head: Option[Int] = source.filter(stored => stored.id == claim.sessionId && stored.owner == claim.owner && stored.head >= claim.revision && !stored.tombstone).map(_.head)
  private def run: Option[StoredJob] = job.filter(stored => stored.id == claim.jobId && stored.source == claim.sessionId && stored.revision == claim.revision &&
    stored.profile == claim.profile && stored.run == claim.runId && stored.indexingEpoch == claim.indexingEpoch)
  /** The claim's job as it stands under the claim's fence and run, whatever its state: where a record of the claim's
    * attempt left it. A prefix ticket's claim has no ordinary fence. */
  def standing: Option[StoredJob] = run.filter(stored => claim.fence != -1L && stored.fence == claim.fence)
  /** Independent of the job's lease and fence, but not of the live head, owner, run or epochs. */
  def prefix(ticket: PrefixLease, security: => Long): Option[(StoredJob, PrefixState)] = for {
    current <- run if claim.fence == -1L && targeted && admitted && claim.revisionBinding.matches(claim) && head.contains(claim.revision)
    if current.owner == claim.owner && current.targetEpoch == claim.targetEpoch && current.permitsPrefix(judged)
    offered <- current.prefix if offered.first == ticket.first && offered.ready >= ticket.ready && offered.until.exists(_.isAfter(judged))
    grant <- offered.grant if grant.token == ticket.token && grant.ready == ticket.ready && grant.security == security
  } yield current -> offered
  /** The job while it is Running under the claim's fence and run, whatever its lease. */
  def held: Option[StoredJob] = standing.filter(_.state == JobState.Running)
  /** The job while the claim's lease has not ended, at the unit's judging instant. */
  def leased: Option[StoredJob] = held.filter(stored => ClaimRule.leased(stored.state, stored.until, judged))
  /** The claim is current and its owner's indexing admits it (`SessionArchive`, ''Claims and the store's clock''):
    * its job, and the head revision of its source. */
  def current: Option[(StoredJob, Int)] = if (!(targeted && admitted && claim.revisionBinding.matches(claim))) None else for { head <- head; job <- leased } yield (job, head)
}

/** The claim's authority in a unit's state: the reads a unit makes of a claim before it decides anything. Every
  * operation of a claim asks here and nowhere else, so each is decided on the same four documents of one state: the
  * job, its source, the owner's user and the owner's target, each read by its id.
  *
  * '''The lease''' is judged at the unit's judging instant, once for all that the unit decides. No other unit takes
  * effect between a unit's reads and its writes (in a process the units that write run one at a time; between
  * processes the later of two is refused, `conflict-with-writer`, and nothing of it exists), so the job that a
  * unit writes is the job it read: Running under the claim's fence and run. A lease, though, ends by the clock and
  * needs no writer. A unit that writes the job on the strength of the claim's lease (a renewal, a progress report,
  * a deferral, a failure's record) therefore judges the lease a second time, in the statement that writes the job
  * and by the server's clock at that statement ([[JobDocs.putLeased]]): "a lease that ends while the record is made
  * leaves the job as it was" (`SessionArchive`, ''Failure records''), and a renewal that lost its claim so answers
  * false, as on the other stores. */
private[mongodb] object Authority {
  def stale: Nothing = throw DomainError("stale-claim", "indexing claim is no longer current")
  /** The claim's standing in the unit's state: four reads by id. `indexing`: the owner's indexing; `executed`: the
    * profiles this deployment executes. */
  def read(unit: ReadUnit, claim: Claim, indexing: Indexing, executed: Set[String]): Standing =
    Standing(claim, JobDocs.get(unit, claim.jobId), Sources.get(unit, claim.sessionId), Users.get(unit, claim.owner), Targets.get(unit, claim.owner), indexing, executed(claim.profile),
      JobDocs.judged(unit))
}

/** What the operations of a claim ask of the storage beside its units: the claim's authority in a unit's state, the
  * job of a claim that may write the ledger or accepted work, and the supersession of a claim's job. The traits of the
  * concerns that judge a claim extend it. */
private[mongodb] trait ClaimUnits extends StorageUnits {
  /** The claim's standing in the unit's state ([[Authority.read]]), under every owner's indexing and the profiles
    * this deployment executes. */
  private[mongodb] def standing(unit: ReadUnit, claim: Claim): Standing = Authority.read(unit, claim, ownerIndexing(unit, claim.owner, None), executable.knownProfiles)
  /** The job of a claim that may write the ledger or accepted work: the claim is current and, with `prefix` (the
    * window has committed kept parts), its revision is its source's head; `stale-claim` otherwise. A claim whose
    * attempt this storage did not hand out is `internal`, whatever else it says ([[MongoAttempt.of]]), and so is one
    * whose attempt was handed out in another budget epoch than the job's. */
  private[mongodb] def authorized(standing: Standing, prefix: Boolean): StoredJob = {
    val attempt = MongoAttempt.of(standing.claim)
    val job = standing.current.filter((_, head) => !prefix || head == standing.claim.revision).map(_._1).getOrElse(Authority.stale)
    Check(job.retryEpoch == attempt.retryEpoch, "internal", "the claim's attempt was not handed out by this archive")
    job
  }
  /** Ends `jobs` superseded as everything that the unit writes ([[JobDocs.superseding]]): counted and admitted under
    * the bounds of a unit before the first write. */
  private[mongodb] def supersede(unit: WriteUnit, jobs: Seq[StoredJob]): Unit = {
    val writes = JobDocs.superseding(unit, jobs, limits.jobs.checkpoints)
    limits.unit.admit(writes.documents, writes.indexEntries)
    writes.write(unit)
  }
  /** Ends superseded the job that the unit read as `leased` under a claim's lease, as `ended` (the job with what
    * the unit records of it), only while the lease has not ended at the write itself ([[JobDocs.putLeased]]);
    * whether it did. What the store keeps for the job's windows is removed only then
    * ([[CheckpointPorts.superseding]]); everything is counted and admitted under the bounds of a unit before the
    * first write. */
  private[mongodb] def supersedeLeased(unit: WriteUnit, leased: StoredJob, ended: StoredJob): Boolean = {
    val removal = CheckpointPorts.superseding(unit, Seq(leased.id), limits.jobs.checkpoints)
    limits.unit.admit(1L + removal.documents, JobDocs.collection.entries + removal.indexEntries)
    JobDocs.putLeased(unit, leased, ended.superseded) && { removal.write(unit); true }
  }
}
