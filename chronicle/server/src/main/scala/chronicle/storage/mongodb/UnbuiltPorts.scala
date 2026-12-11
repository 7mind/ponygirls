package chronicle.storage.mongodb

import chronicle.{AccountUnits, ArchiveIndex, ArchiveLifecycle, Config, EmbeddingProgress, OwnerMutations, OwnerReindex, RawStore, SearchIndex, UploadPolicy, UploadStore}

/** What Chronicle's storage on MongoDB does not have and is not to have as it is scoped: what the storage on
  * ClickHouse does not have either. Each member here answers [[NotBuilt]], and names no unit that would build it:
  *  - the account plane and the owner's mutations (sharing, an owner's indexing choice, purge, retry, the mass retry
  *    with its plan, rebuild, the profile switch): [[accounts]], [[mutations]], [[reindex]], and the two counts of
  *    imperative accounts of [[ArchiveLifecycle]]. The authority of a run (`RunAuthorization`) is judged by the
  *    account plane's rows, and this storage gives none;
  *  - part uploads and the raw files' port: [[uploads]], [[raws]];
  *  - the archive index: [[archiveIndex]];
  *  - how far the reader's sessions are embedded again after a change of the embedding model
  *    (`SearchIndex.embeddingProgress`).
  *
  * Two rules are not built either, inside members that other concerns build, which say so where the rule would
  * apply: what a store does where a second embedding space of an annotation identity is registered
  * (`IndexCheckpoints.windowDecision`; a start retargets nobody), and the removal of the embedding parts of ended runs
  * by the retirement.
  *
  * Where the account plane would attach: who may read a source is one function ([[Users.readable]]), and an owner's
  * indexing one value ([[StorageUnits.ownersIndexing]]). */
private[mongodb] trait UnbuiltPorts extends ArchiveLifecycle with SearchIndex {
  private def unbuilt(what: String): Nothing = throw new NotBuilt(what, None)
  def activeImperativeAccounts(): Int = unbuilt("ArchiveLifecycle.activeImperativeAccounts")
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int = unbuilt("ArchiveLifecycle.imperativeAccountsSealedByAnotherKey")
  def embeddingProgress(reader: String): EmbeddingProgress = unbuilt("SearchIndex.embeddingProgress")
  // The ports that this storage has no object of.
  def accounts: AccountUnits = unbuilt("AccountUnits")
  def mutations: OwnerMutations = unbuilt("OwnerMutations")
  def reindex: OwnerReindex = unbuilt("OwnerReindex")
  def uploads(config: Config, policy: UploadPolicy): UploadStore = unbuilt("UploadStore")
  def raws(windowBytes: Int): RawStore = unbuilt("RawStore")
  def archiveIndex: ArchiveIndex = unbuilt("ArchiveIndex")
}
