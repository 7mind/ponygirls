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
  def vectorWidths(session: UUID): Set[Int] = storage.reading { view =>
    import ChronicleKinds.{Gen, Profile, Space, Src}
    import ponygirls.retrieval.Vectors
    val lanes = GenerationRows.Kind.Piece
    val pageSize = 128
    view.get(Src.name, Src.key(session)).map(SrcRow.value).filterNot(_.tombstone).fold(Set.empty[Int]) { source =>
      def page(after: Option[String]) = view.range(Gen.page(session)(after, pageSize))
      val generations = Iterator.iterate(page(None))(last =>
        if (last.size < pageSize) Vector.empty else page(Some(last.last.key))).takeWhile(_.nonEmpty).flatten
      generations.map(GenRow.value).filter(g => g.published && g.pieces > 0).flatMap { gen =>
        val registered = view.get(Profile.name, Profile.key(gen.profile)).map(ProfileRow.checked).getOrElse(Stored.broken(Profile))
        val table = view.get(Space.name, Space.key(registered.space)).map(SpaceRow.dimensions).map(ChronicleTables.vectors).getOrElse(Stored.broken(Space))
        // The descriptor selects a physical table; it is not evidence that any vector is still reachable.
        val held = Generations.Held.version(source.owner, gen, lanes)
        val query = held.query("DISTINCT length(r.embedding) AS width", (0, 0L), (0, gen.pieces.toLong), Vectors.maxDimensions.toLong + 2L,
          "width", vectors = Some(table))
        view.select(query) { row =>
          val width = row.whole("width")
          Check(width > 0 && width <= Vectors.maxDimensions, "projection", "invalid stored vector width")
          width.toInt
        }
      }.toSet
    }
  }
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
