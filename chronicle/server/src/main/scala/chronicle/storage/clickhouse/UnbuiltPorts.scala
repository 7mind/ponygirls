package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.Deadline

/** The members of [[SessionArchive]] and [[SessionReads]] that Chronicle's storage on ClickHouse does not have yet,
  * each raising [[NotBuilt]] with the slice of the design's section 7 that builds it. A slice that builds a member
  * takes it out of here. */
private[clickhouse] trait UnbuiltPorts extends SessionArchive with SessionReads {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
  // Jobs: claims, renewals, progress, checkpoints, the annotation ledger, failure records and holds (A2).
  def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, large: LargeJobs): Option[Claim] = later("JobClaims.claim", "A2")
  def claimInLane(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, lane: ClaimLane): ClaimOutcome = later("JobClaims.claimInLane", "A2")
  def defer(claim: Claim, totalWindows: Int): Boolean = later("SessionArchive.defer", "A2")
  def renew(claim: Claim, leaseSeconds: Int): Boolean = later("SessionArchive.renew", "A2")
  def authorizeModelDispatch(claim: Claim): Unit = later("SessionArchive.authorizeModelDispatch", "A2")
  def progress(claim: Claim, completedWindows: Int, totalWindows: Int): Boolean = later("SessionArchive.progress", "A2")
  def fail(claim: Claim, code: String): Unit = later("SessionArchive.fail", "A2")
  def fail(claim: Claim, code: String, stage: IndexingStage): Unit = later("SessionArchive.fail", "A2")
  def holdTransient(claim: Claim, stage: Option[IndexingStage], deadline: Deadline): TransientOutcome = later("SessionArchive.holdTransient", "A2")
  def holdProvider(claim: Claim, failure: ProviderFailure, deadline: Deadline): ProviderOutcome = later("SessionArchive.holdProvider", "A2")
  def reserveAnnotation(claim: Claim, key: CheckpointKey): AnnotationReservation = later("IndexCheckpoints.reserveAnnotation", "A2")
  def rejectAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, reason: String): Int = later("IndexCheckpoints.rejectAnnotation", "A2")
  def reserveAnnotation(claim: Claim, key: CheckpointKey, prefix: Boolean): AnnotationReservation = later("IndexCheckpoints.reserveAnnotation", "A2")
  def rejectAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, reason: String, prefix: Boolean): Int = later("IndexCheckpoints.rejectAnnotation", "A2")
  def loadPartial(claim: Claim, key: CheckpointKey): PartialLoad = later("IndexCheckpoints.loadPartial", "A2")
  def discardPartial(claim: Claim, key: CheckpointKey): Unit = later("IndexCheckpoints.discardPartial", "A2")
  def continueAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, partial: AnnotationPartial): Int = later("IndexCheckpoints.continueAnnotation", "A2")
  def acceptAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, continuations: Int, value: Json): Unit = later("IndexCheckpoints.acceptAnnotation", "A2")
  def checkpoint(claim: Claim, key: CheckpointKey): Option[Json] = later("IndexCheckpoints.checkpoint", "A2")
  def checkpoint(claim: Claim, key: CheckpointKey, value: Json): Unit = later("IndexCheckpoints.checkpoint", "A2")
  def windowWork(claim: Claim, key: CheckpointKey): Option[WindowWork] = later("IndexCheckpoints.windowWork", "A2")
  def discardCheckpoints(claim: Claim, stage: IndexingStage, window: Int): Int = later("IndexCheckpoints.discardCheckpoints", "A2")
  // Publications, with the passages a generation holds (A3).
  def publishProblems(claim: Claim, rows: ProblemRows): Boolean = later("SessionArchive.publishProblems", "A3")
  def publicationParent(claim: Claim): Option[PublicationParent] = later("SessionArchive.publicationParent", "A3")
  def retire(claim: Claim): Unit = later("SessionArchive.retire", "A3")
  def passages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassagesResult = later("PassageReader.passages", "A3")
  def passageSpans(reader: String, id: UUID, passageId: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassageSpansResult = later("PassageReader.passageSpans", "A3")
  // Find and the context of a message (A4a).
  def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int, budget: ReadBudget): SessionMessageSearchResult =
    later("MessageSearchReader.searchSessionMessages", "A4a")
  def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, beforeBytes: Int, afterBytes: Int, budget: ReadBudget): MessageContextResult =
    later("ContextReader.readMessageContext", "A4a")
}
