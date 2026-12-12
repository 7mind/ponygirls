package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID

trait ClickHouseUnbuiltHooks { self: ClickHouseStore =>
  protected def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)

  def under(declared: Config): ContractStore =
    redeploy.getOrElse(throw DomainError("test", "this fixture opens no other configuration"))(declared)
  def register(declared: Config): Unit = storage.registerProfiles(IndexProfileCatalog.current(declared).profiles)
  def continuations: Map[(UUID, UUID), (UUID, UUID)] = storage.reading { view =>
    import ChronicleKinds.{Continue, Src}
    val live = scala.collection.mutable.Map.empty[UUID, Boolean]
    OwnerOperationRows.rows(view, Continue, "").map(ContinuedRunRow.value)
      .filter(edge => live.getOrElseUpdate(edge.source, view.get(Src.name, Src.key(edge.source)).map(SrcRow.value).exists(!_.tombstone)))
      .map(edge => edge.run -> edge.donor).toMap
  }
  def spaceChanges: List[EmbeddingSpaceChange.Record] = storage.reading { view =>
    OwnerOperationRows.rows(view, SpaceChangeRow.kind, "").map(SpaceChangeRow.value(_)._2).toList
  }
  def references(job: UUID, run: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = storage.reading { view =>
    val kind = CkRefRow.kind
    OwnerOperationRows.rows(view, kind, kind.prefix(job, run)).map(CkRefRow.value)
      .map(row => (row.stage, row.window, row.part) -> (row.sourceJob, row.sourceWindow, row.sourcePart)).toMap
  }

  // Archive (slice A4b-2).
  def archiveIndex: ArchiveIndex = later("ArchiveIndex", "A4b-2")

  // StoredForm (slice A4b-3).
  def vectorWidths(session: UUID): Set[Int] = later("the widths of a session's vectors", "A4b-3")
  /** This store has no stored form of a space's vectors (StorePart.StoredForm): a read of one is refused, as a
    * fault of a last phase is ([[failing]]). */
  def form: SpaceForm = throw DomainError("test", "an embedding space on this store has no stored form")
  def textVectors: Set[(String, String)] = throw DomainError("test", "an embedding space on this store has no stored form")

  // BulkRetry (slice A5).
  def retryFailed(owner: String): Long = later("OwnerMutations", "A5")

  // Raw (slice A6).

  // Uploads (A6).
  def uploads(config: Config, policy: UploadPolicy): UploadStore = later("UploadStore", "A6")
  def uploadRecord(upload: UUID): Option[UploadRecord] = later("UploadStore", "A6")
  def stagedMessages(upload: UUID): Int = later("UploadStore", "A6")
  def liveUploads(owner: String): Int = later("UploadStore", "A6")
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = later("UploadStore", "A6")
  def passLease(upload: UUID): Unit = later("UploadStore", "A6")
}
