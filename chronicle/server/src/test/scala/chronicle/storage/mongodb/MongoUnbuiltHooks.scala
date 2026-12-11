package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID

/** Register-only fixture, plus hooks for the capabilities that still wait on other parts of the store. */
trait MongoUnbuiltHooks {
  protected def storage: MongoStorage
  private def unbuilt(what: String): Nothing = throw new NotBuilt(what, None)
  // The archive index.
  def archiveIndex: ArchiveIndex = storage.archiveIndex
  // A second registered embedding space of an annotation identity.
  def under(declared: Config): ContractStore = unbuilt("a process of another embedding space")
  def register(declared: Config): Unit = Registry.register(storage, IndexProfileCatalog.current(declared).profiles)
  def continuations: Map[(UUID, UUID), (UUID, UUID)] = unbuilt("the runs that a run continues")
  def spaceChanges: List[EmbeddingSpaceChange.Record] = unbuilt("the record of a retargeting")
  def vectorWidths(session: UUID): Set[Int] = unbuilt("the widths of a session's vectors")
  // The stored form of a space's vectors (`StorePart.StoredForm`): this storage keeps a vector for each piece, as the
  // storage on ClickHouse does, and the specification of the forms builds nothing here
  // (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24).
  def form: SpaceForm = unbuilt("the stored form of a space's vectors")
  def textVectors: Set[(String, String)] = unbuilt("the stored form of a space's vectors")
}
