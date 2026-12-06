package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID

/** The members of [[SessionArchive]] and [[SessionReads]] that Chronicle's storage on ClickHouse does not have yet,
  * each raising [[NotBuilt]] with the slice of the design's section 7 that builds it. A slice that builds a member
  * takes it out of here. */
private[clickhouse] trait UnbuiltPorts extends SessionArchive with SessionReads {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
  // Publications, with the passages a generation holds (A3).
  def publishProblems(claim: Claim, rows: ProblemRows): Boolean = later("SessionArchive.publishProblems", "A3")
  def publicationParent(claim: Claim): Option[PublicationParent] = later("SessionArchive.publicationParent", "A3")
  def retire(claim: Claim): Unit = later("SessionArchive.retire", "A3")
  // What a job reads of its source's publication, and a window's decision across the profiles of an annotation
  // identity: this store has no publications, so no job here has an earlier one (A3).
  def publishedContent(claim: Claim): Option[PublishedContent] = later("IndexCheckpoints.publishedContent", "A3")
  def windowDecision(claim: Claim, key: CheckpointKey, published: Boolean): WindowDecision = later("IndexCheckpoints.windowDecision", "A3")
  def passages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassagesResult = later("PassageReader.passages", "A3")
  def passageSpans(reader: String, id: UUID, passageId: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassageSpansResult = later("PassageReader.passageSpans", "A3")
}
