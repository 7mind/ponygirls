package chronicle.storage.clickhouse

import chronicle.*

/** The members of [[SessionArchive]] and [[SessionReads]] that Chronicle's storage on ClickHouse does not have yet,
  * each raising [[NotBuilt]] with the slice of the design's section 7 that builds it. A slice that builds a member
  * takes it out of here. Slice A3 took out the publications with the passages a generation holds, and slice A4a Find
  * within a session and the context of a message; the two that are left came to the port after them. */
private[clickhouse] trait UnbuiltPorts extends SessionArchive with SessionReads {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
  // What a job reads of its source's publication, and a window's decision across the profiles of an annotation
  // identity (the change of the embedding space, U7): they came to the port after slice A3 and are not built here.
  def publishedContent(claim: Claim): Option[PublishedContent] = later("IndexCheckpoints.publishedContent", "A3")
  def windowDecision(claim: Claim, key: CheckpointKey, published: Boolean): WindowDecision = later("IndexCheckpoints.windowDecision", "A3")
}
