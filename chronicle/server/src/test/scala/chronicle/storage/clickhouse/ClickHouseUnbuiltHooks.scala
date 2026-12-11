package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID

trait ClickHouseUnbuiltHooks { self: ClickHouseStore =>
  protected def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)

  // A change of the embedding space (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R27): it
  // is not built on this store, so its start retargets nobody, and the contracts of a change have no leg here.
  def under(declared: Config): ContractStore = {
    if (IndexProfileCatalog.current(declared).preferred.embedding.id != catalog.preferred.embedding.id)
      later("a process of another embedding space", "A3-4")
    else redeploy.getOrElse(throw DomainError("test", "this fixture opens no other configuration"))(declared)
  }
  def register(declared: Config): Unit = later("a second registered embedding space", "A3-4")
  def continuations: Map[(UUID, UUID), (UUID, UUID)] = later("the runs that a run continues", "A3-4")
  def spaceChanges: List[EmbeddingSpaceChange.Record] = later("the record of a retargeting", "A3-4")
  def references(job: UUID, run: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = later("the runs that a run continues", "A3-4")

  // Archive (slice A4b-2).
  def archiveIndex: ArchiveIndex = later("ArchiveIndex", "A4b-2")

  // StoredForm (slice A4b-3).
  def vectorWidths(session: UUID): Set[Int] = later("the widths of a session's vectors", "A4b-3")
  /** This store has no stored form of a space's vectors (StorePart.StoredForm): a read of one is refused, as a
    * fault of a last phase is ([[failing]]). */
  def form: SpaceForm = throw DomainError("test", "an embedding space on this store has no stored form")
  def textVectors: Set[(String, String)] = throw DomainError("test", "an embedding space on this store has no stored form")

  // OwnerRebuild (slice A5).
  def reindex: OwnerReindex = later("OwnerReindex", "A5")

  // BulkRetry (slice A5).
  def retryFailed(owner: String): Long = later("OwnerMutations", "A5")

  // Raw (slice A6).
  def raws(windowBytes: Int): RawStore = later("RawStore", "A6")

  // Uploads (A6).
  def uploads(config: Config, policy: UploadPolicy): UploadStore = later("UploadStore", "A6")
  def uploadRecord(upload: UUID): Option[UploadRecord] = later("UploadStore", "A6")
  def stagedMessages(upload: UUID): Int = later("UploadStore", "A6")
  def liveUploads(owner: String): Int = later("UploadStore", "A6")
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = later("UploadStore", "A6")
  def passLease(upload: UUID): Unit = later("UploadStore", "A6")
}
