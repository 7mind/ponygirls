package chronicle.storage.clickhouse

import chronicle.*

/** The members of [[SessionArchive]], [[SessionReads]] and [[SearchIndex]] that Chronicle's storage on ClickHouse
  * does not have yet, each raising [[NotBuilt]] with the slice of the design's section 7 that builds it. A slice that
  * builds a member takes it out of here. Slice A3 took out the publications with the passages a generation holds,
  * slice A4a Find within a session and the context of a message, and slice A3-3 what a job reads of its source's
  * publication and a window's decision (`CheckpointPorts`: the decision for the state with one embedding space; where
  * a second space of the claim's annotation identity is registered that read itself raises [[NotBuilt]], slice A3-4).
  * The one that is left came to its port after them. */
private[clickhouse] trait UnbuiltPorts extends SessionArchive with SessionReads with SearchIndex {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
  // How far the reader's sessions are embedded again after a change of the embedding model (U7): not built here.
  def embeddingProgress(reader: String): EmbeddingProgress = later("SearchIndex.embeddingProgress", "A4b-3")
}
