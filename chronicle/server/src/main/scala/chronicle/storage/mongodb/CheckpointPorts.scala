package chronicle.storage.mongodb

import chronicle.{AnnotationPartial, AnnotationReservation, CheckpointKey, Claim, IndexCheckpoints, IndexingStage, PartialLoad, PublishedContent, WindowDecision, WindowWork}
import io.circe.Json
import java.util.UUID
import ponygirls.mongodb.ReadUnit

/** The annotation ledger and the accepted work of a claimed job: [[IndexCheckpoints]] whole, a part of jobs
  * (`StorePart.Jobs`, [[JobPorts]]) in a file of its own. A unit of these operations judges its claim as every
  * operation of a claim does, and the unit of an operation that a case's store can be asked to fail runs under the
  * operation's name ([[StorageUnits.unit]], [[Units]]).
  *
  * Unit C3b builds the concern in this file. The rest of jobs names four things of it: this trait,
  * [[CheckpointPorts.collections]], [[CheckpointPorts.superseding]] and [[CheckpointLimits]]. */
private[mongodb] trait CheckpointPorts extends IndexCheckpoints with StorageUnits {
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C3b"))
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
private[mongodb] object CheckpointPorts {
  /** The collections of the ledger, of the windows' partial answers and of accepted work with its values, which a
    * start makes with their indexes ([[Catalogue]], through [[JobPorts.collections]]): none yet. */
  val collections: Vector[Collection] = Vector.empty
  /** What a unit that ends `jobs` superseded removes with them: the partial answers and the chain markers kept for
    * their windows, with the values of the kept parts, which no claim reads again (`Jobs.supersede`;
    * `ArchiveLifecycle`, ''The first phase''). Their ledgers and their accepted work stay.
    *
    * It is decided here, of the unit's state and before the unit writes: the documents and the index entries that
    * the removal deletes, counted, and the removal itself, which the unit runs once it has admitted everything that
    * it writes ([[JobWrites]]). Every unit that ends a job superseded asks here, through [[JobDocs.superseding]].
    * Unit C3b fills it: until then the store keeps nothing of a window, and the removal finds nothing. */
  def superseding(unit: ReadUnit, jobs: Seq[UUID]): JobWrites = JobWrites.none
}

/** The bounds that the units of the ledger and of accepted work keep ([[JobLimits.checkpoints]]), given to the
  * storage's constructor so that a suite can make them small: none yet. Unit C3b declares them here, each with its
  * reason, and production's values in [[CheckpointLimits.production]]. */
final case class CheckpointLimits()
object CheckpointLimits {
  val production: CheckpointLimits = CheckpointLimits()
}
