package chronicle.storage.mongodb

import chronicle.{ArchiveIndex, EmbeddingProgress, SearchIndex}

/** Ports and members not yet implemented on MongoDB. Each member here answers [[NotBuilt]]:
  *  - the archive index: [[archiveIndex]];
  *  - how far the reader's sessions are embedded again after a change of the embedding model
  *    (`SearchIndex.embeddingProgress`).
  *
  * The retirement of embedding parts of ended runs is also not built, in the publication concern. */
private[mongodb] trait UnbuiltPorts extends SearchIndex {
  private def unbuilt(what: String): Nothing = throw new NotBuilt(what, None)
  def embeddingProgress(reader: String): EmbeddingProgress = unbuilt("SearchIndex.embeddingProgress")
  // The ports that this storage has no object of.
  def archiveIndex: ArchiveIndex = unbuilt("ArchiveIndex")
}
