package chronicle.storage.clickhouse

import chronicle.*

/** The members of [[SessionArchive]], [[SessionReads]] and [[SearchIndex]] that Chronicle's storage on ClickHouse
  * does not have yet, each raising [[NotBuilt]] with the slice of the design's section 7 that builds it. A slice that
  * builds a member takes it out of here. Slice A3 took out the publications with the passages a generation holds,
  * and slice A4a Find within a session and the context of a message; the three that are left came to the ports
  * after them. */
private[clickhouse] trait UnbuiltPorts extends SessionArchive with SessionReads with SearchIndex {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
  // What a job reads of its source's publication, and a window's decision across the profiles of an annotation
  // identity (the change of the embedding space, U7): they came to the port after slice A3 and are not built here.
  def publishedContent(claim: Claim): Option[PublishedContent] = later("IndexCheckpoints.publishedContent", "A3-3")
  def windowDecision(claim: Claim, key: CheckpointKey, published: Boolean): WindowDecision = later("IndexCheckpoints.windowDecision", "A3-3")
  // How far the reader's sessions are embedded again after a change of the embedding model (U7): not built here.
  def embeddingProgress(reader: String): EmbeddingProgress = later("SearchIndex.embeddingProgress", "A4b-3")
}
