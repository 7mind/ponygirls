package chronicle.storage.mongodb

import chronicle.{ArchiveIndex, Config, EmbeddingProgress, OwnerMutations, OwnerReindex, RawStore, SearchIndex, UploadPolicy, UploadStore}

/** Ports and members not yet implemented on MongoDB. Each member here answers [[NotBuilt]]:
  *  - the owner's mutations and rebuild: [[mutations]], [[reindex]];
  *  - part uploads and the raw files' port: [[uploads]], [[raws]];
  *  - the archive index: [[archiveIndex]];
  *  - how far the reader's sessions are embedded again after a change of the embedding model
  *    (`SearchIndex.embeddingProgress`).
  *
  * Two rules are not built either, inside members that other concerns build, which say so where the rule would
  * apply: what a store does where a second embedding space of an annotation identity is registered
  * (`IndexCheckpoints.windowDecision`; a start retargets nobody), and the removal of the embedding parts of ended runs
  * by the retirement. */
private[mongodb] trait UnbuiltPorts extends SearchIndex {
  private def unbuilt(what: String): Nothing = throw new NotBuilt(what, None)
  def embeddingProgress(reader: String): EmbeddingProgress = unbuilt("SearchIndex.embeddingProgress")
  // The ports that this storage has no object of.
  def mutations: OwnerMutations = unbuilt("OwnerMutations")
  def reindex: OwnerReindex = unbuilt("OwnerReindex")
  def uploads(config: Config, policy: UploadPolicy): UploadStore = unbuilt("UploadStore")
  def raws(windowBytes: Int): RawStore = unbuilt("RawStore")
  def archiveIndex: ArchiveIndex = unbuilt("ArchiveIndex")
}
