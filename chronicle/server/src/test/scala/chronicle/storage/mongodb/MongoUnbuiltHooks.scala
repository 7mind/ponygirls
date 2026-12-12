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
  protected def startOtherSpace(declared: Config): ContractStore
  def under(declared: Config): ContractStore = startOtherSpace(declared)
  def register(declared: Config): Unit = Registry.register(storage, IndexProfileCatalog.current(declared).profiles)
  def continuations: Map[(UUID, UUID), (UUID, UUID)] = storage.reading(ContinuedRuns.live)
  def spaceChanges: List[EmbeddingSpaceChange.Record] = storage.reading(SpaceChanges.all)
  def vectorWidths(session: UUID): Set[Int] = storage.reading { unit =>
    val source = com.mongodb.client.model.Filters.eq("source", session.toString)
    val query = ponygirls.mongodb.Query(source).projected(SearchDocs.vectorFields)
    SearchDocs.vectors.in(unit).all(query).map(row => SearchDocs.vector(ponygirls.mongodb.Stored(SearchDocs.vectors.name, row)).size).toSet
  }
  // The stored form of a space's vectors (`StorePart.StoredForm`): this storage keeps a vector for each piece, as the
  // storage on ClickHouse does, and the specification of the forms builds nothing here
  // (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24).
  def form: SpaceForm = unbuilt("the stored form of a space's vectors")
  def textVectors: Set[(String, String)] = unbuilt("the stored form of a space's vectors")
}
