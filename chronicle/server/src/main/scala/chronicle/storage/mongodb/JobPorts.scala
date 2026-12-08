package chronicle.storage.mongodb

import chronicle.{AnnotationPartial, AnnotationReservation, ArchiveLifecycle, CheckpointKey, Claim, ClaimLane, ClaimOrderReseed, ClaimOutcome, ClaimScope, IndexCheckpoints,
  IndexingStage, JobClaims, LargeJobs, PartialLoad, ProviderFailure, ProviderOutcome, PublishedContent, SessionArchive, TransientOutcome, WindowDecision, WindowWork}
import io.circe.Json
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
  * Unit C3 builds the concern in this file. The rest of the storage names four things of it: this trait,
  * [[startJobs]] with [[JobStart]], [[JobPorts.collections]] and [[JobLimits]]. */
private[mongodb] trait JobPorts extends JobClaims with IndexCheckpoints with SessionArchive with ArchiveLifecycle with StorageUnits {
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C3"))

  /** The jobs' step of a start's first phase, inside the phase's unit (`ArchiveLifecycle`, ''The first phase''): the
    * unfinished jobs of revisions older than their source's head end superseded, whatever their lease; every
    * unfinished job that lacks a time since which it waits, or a class, is given the missing one, from the unit's one
    * time; the partial answers kept for the jobs that ended superseded are removed.
    *
    * The step is decided here, of the unit's state and before the phase has written anything, and it is written by
    * the phase, once the phase has admitted everything that its unit writes ([[UnitBounds.admit]]): it answers what
    * it would write, counted, the number of jobs whose claim-order values it fills, and its writes ([[JobStart]]).
    * Unit C3 fills it: until then the store keeps no job, and the step finds none. */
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

  // IndexCheckpoints.
  def reserveAnnotation(claim: Claim, key: CheckpointKey): AnnotationReservation = later("IndexCheckpoints.reserveAnnotation")
  def rejectAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, reason: String): Int = later("IndexCheckpoints.rejectAnnotation")
  def reserveAnnotation(claim: Claim, key: CheckpointKey, prefix: Boolean): AnnotationReservation = later("IndexCheckpoints.reserveAnnotation")
  def rejectAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, reason: String, prefix: Boolean): Int = later("IndexCheckpoints.rejectAnnotation")
  def loadPartial(claim: Claim, key: CheckpointKey): PartialLoad = later("IndexCheckpoints.loadPartial")
  def discardPartial(claim: Claim, key: CheckpointKey): Unit = later("IndexCheckpoints.discardPartial")
  def continueAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, partial: AnnotationPartial): Int = later("IndexCheckpoints.continueAnnotation")
  def acceptAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, continuations: Int, value: Json): Unit = later("IndexCheckpoints.acceptAnnotation")
  def checkpoint(claim: Claim, key: CheckpointKey): Option[Json] = later("IndexCheckpoints.checkpoint")
  def checkpoint(claim: Claim, key: CheckpointKey, value: Json): Unit = later("IndexCheckpoints.checkpoint")
  def windowWork(claim: Claim, key: CheckpointKey): Option[WindowWork] = later("IndexCheckpoints.windowWork")
  def windowDecision(claim: Claim, key: CheckpointKey, published: Boolean): WindowDecision = later("IndexCheckpoints.windowDecision")
  def publishedContent(claim: Claim): Option[PublishedContent] = later("IndexCheckpoints.publishedContent")
  def discardCheckpoints(claim: Claim, stage: IndexingStage, window: Int): Int = later("IndexCheckpoints.discardCheckpoints")
}
private[mongodb] object JobPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]). */
  val collections: Vector[Collection] = Vector.empty
}

/** What the jobs' step of a start decided ([[JobPorts.startJobs]]): the documents and the index entries that its
  * writes hold ([[UnitBounds]]), the number of jobs whose claim-order values it fills, and the writes themselves,
  * which the first phase runs in its unit once it has admitted the unit whole. */
private[mongodb] final case class JobStart(documents: Long, indexEntries: Long, filled: Int, write: WriteUnit => Unit)
private[mongodb] object JobStart {
  /** The step on a store without unfinished jobs. */
  val none: JobStart = JobStart(0L, 0L, 0, _ => ())
}

/** The bounds that the units of jobs keep ([[Limits.jobs]]), given to the storage's constructor so that a suite can
  * make them small: none yet. Unit C3 declares them here, each with its reason, and production's values in
  * [[JobLimits.production]]. */
final case class JobLimits()
object JobLimits {
  val production: JobLimits = JobLimits()
}
