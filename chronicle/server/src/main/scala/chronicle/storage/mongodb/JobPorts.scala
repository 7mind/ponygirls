package chronicle.storage.mongodb

import chronicle.{ArchiveLifecycle, Claim, ClaimLane, ClaimOrderReseed, ClaimOutcome, ClaimScope, IndexCheckpoints, IndexingStage, JobClaims, LargeJobs, ProviderFailure, ProviderOutcome,
  SessionArchive, TransientOutcome}
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import scala.concurrent.duration.Deadline

/** Jobs (`StorePart.Jobs`): [[JobClaims]] and [[IndexCheckpoints]] whole, with the annotation ledger; of
  * [[SessionArchive]] the operations of a claimed job (`defer`, `renew`, `authorizeModelDispatch`, `progress`) and
  * the records of an attempt's failure (`fail`, `holdTransient`, `holdProvider`); of [[ArchiveLifecycle]] the renewal
  * of the claim order; and what a start does with jobs ([[startJobs]]). The other members of those ports are other
  * concerns': the ingest and the description of a session ([[ContentPorts]]), publications ([[PublicationPorts]]),
  * the start itself ([[LifecyclePorts]]).
  *
  * The unit of an operation that a case's store can be asked to fail runs under the operation's name
  * ([[StorageUnits.unit]], [[Units]]).
  *
  * The concern is built in two parts, each in files of its own: the queue, its claims, the operations of a claimed
  * job and the records of a failure here (unit C3a), and the annotation ledger with the accepted work in
  * [[CheckpointPorts]] (unit C3b). Both judge a claim by its authority ([[Authority]], [[ClaimUnits]]). The rest of
  * the storage names four things of the concern: this trait, [[startJobs]] with [[JobStart]],
  * [[JobPorts.collections]] and [[JobLimits]]. */
private[mongodb] trait JobPorts extends JobClaims with SessionArchive with ArchiveLifecycle with StorageUnits with ClaimUnits with CheckpointPorts {
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C3a"))

  /** The jobs' step of a start's first phase, inside the phase's unit (`ArchiveLifecycle`, ''The first phase''): the
    * unfinished jobs of revisions older than their source's head end superseded, whatever their lease; every
    * unfinished job that lacks a time since which it waits, or a class, is given the missing one, from the unit's one
    * time; the partial answers kept for the jobs that ended superseded are removed.
    *
    * The step is decided here, of the unit's state and before the phase has written anything, and it is written by
    * the phase, once the phase has admitted everything that its unit writes ([[UnitBounds.admit]]): it answers what
    * it would write, counted, the number of jobs whose claim-order values it fills, and its writes ([[JobStart]]).
    * Unit C3a fills it: until then the store keeps no job, and the step finds none. */
  private[mongodb] def startJobs(unit: ReadUnit): JobStart = JobStart.none

  // ArchiveLifecycle.
  def reseedClaimOrder(): ClaimOrderReseed = later("ArchiveLifecycle.reseedClaimOrder")

  // JobClaims.
  def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, large: LargeJobs): Option[Claim] = later("JobClaims.claim")
  def claimInLane(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, lane: ClaimLane): ClaimOutcome = later("JobClaims.claimInLane")

  // SessionArchive: the operations of a claimed job and the records of an attempt's failure.
  def defer(claim: Claim, totalWindows: Int): Boolean = later("SessionArchive.defer")
  def renew(claim: Claim, leaseSeconds: Int): Boolean = later("SessionArchive.renew")
  def authorizeModelDispatch(claim: Claim): Unit = later("SessionArchive.authorizeModelDispatch")
  def progress(claim: Claim, completedWindows: Int, totalWindows: Int): Boolean = later("SessionArchive.progress")
  def fail(claim: Claim, code: String): Unit = later("SessionArchive.fail")
  def fail(claim: Claim, code: String, stage: IndexingStage): Unit = later("SessionArchive.fail")
  def holdTransient(claim: Claim, stage: Option[IndexingStage], deadline: Deadline): TransientOutcome = later("SessionArchive.holdTransient")
  def holdProvider(claim: Claim, failure: ProviderFailure, deadline: Deadline): ProviderOutcome = later("SessionArchive.holdProvider")
}
private[mongodb] object JobPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]): the jobs
    * ([[JobDocs.collection]]), and those of the ledger and of accepted work ([[CheckpointPorts.collections]]). */
  val collections: Vector[Collection] = JobDocs.collection +: CheckpointPorts.collections
}

/** What the jobs' step of a start decided ([[JobPorts.startJobs]]): the documents and the index entries that its
  * writes hold ([[UnitBounds]]), the number of jobs whose claim-order values it fills, and the writes themselves,
  * which the first phase runs in its unit once it has admitted the unit whole. */
private[mongodb] final case class JobStart(documents: Long, indexEntries: Long, filled: Int, write: WriteUnit => Unit)
private[mongodb] object JobStart {
  /** The step on a store without unfinished jobs. */
  val none: JobStart = JobStart(0L, 0L, 0, _ => ())
}

/** What a unit is about to write of jobs, decided of the unit's state before the unit's first write: the documents
  * and the index entries that the writes hold ([[UnitBounds]]), and the writes themselves. Whoever makes the unit
  * admits everything that the unit writes ([[UnitBounds.admit]]) and then runs them. */
private[mongodb] final case class JobWrites(documents: Long, indexEntries: Long, write: WriteUnit => Unit) {
  /** These writes and then `more`, counted together. */
  def and(more: JobWrites): JobWrites = JobWrites(documents + more.documents, indexEntries + more.indexEntries, unit => { write(unit); more.write(unit) })
}
private[mongodb] object JobWrites {
  /** Nothing to write. */
  val none: JobWrites = JobWrites(0L, 0L, _ => ())
}

/** The bounds that the units of jobs keep ([[Limits.jobs]]), given to the storage's constructor so that a suite can
  * make them small.
  *
  * @param checkpoints the bounds of the ledger and of accepted work ([[CheckpointLimits]])
  * @param running the most Running jobs of the owners it asks that one claim judges ([[Claims]]). Each of them
  *                decides what the claim's rule may take, so a claim that would not read them all takes nothing:
  *                it is refused, `internal`. They are the jobs in work, whose number the lanes of all processes
  *                bound, and a claim reads each whole
  * @param asked the most owners that one statement of a claim names; a claim that asks more reads them in groups
  *              of so many. It bounds a statement, not what a claim can ask */
final case class JobLimits(checkpoints: CheckpointLimits, running: Int, asked: Int) {
  require(running >= 1 && asked >= 1, "a claim judges a Running job and asks an owner")
}
object JobLimits {
  /** 4096 Running jobs, as the storage on ClickHouse bounds them: at about half a KiB a job a claim reads 2 MiB of
    * them at the most, and a unit of a claim that ended every one of them and took a job would write 4097 documents
    * and 20 485 index entries, inside the bounds of a unit ([[UnitBounds.production]]). */
  val Running = 4096
  /** 1000 owners a statement: an owner's id has at most 128 characters, so the names of a statement stay below a
    * MiB of the 16 MiB that a statement may hold. */
  val Asked = 1000
  val production: JobLimits = JobLimits(CheckpointLimits.production, Running, Asked)
}
