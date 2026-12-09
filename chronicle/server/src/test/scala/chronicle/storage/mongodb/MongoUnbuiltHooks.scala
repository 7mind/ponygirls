package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID

/** The members of `ContractStore` that only cases of the parts this storage does not have call: the account plane
  * and the owner's mutations, the archive index, a second registered embedding space,
  * the widths of a session's vectors and the stored form of a space's vectors ([[UnbuiltPorts]]). Each raises [[NotBuilt]] and names no unit; a member
  * that is a port is the storage's own answer. */
trait MongoUnbuiltHooks {
  protected def storage: MongoStorage
  private def unbuilt(what: String): Nothing = throw new NotBuilt(what, None)
  // The archive index.
  def archiveIndex: ArchiveIndex = storage.archiveIndex
  // A second registered embedding space of an annotation identity.
  def under(declared: Config): ContractStore = unbuilt("a process of another embedding space")
  def register(declared: Config): Unit = unbuilt("a second registered embedding space")
  def continuations: Map[(UUID, UUID), (UUID, UUID)] = unbuilt("the runs that a run continues")
  def spaceChanges: List[EmbeddingSpaceChange.Record] = unbuilt("the record of a retargeting")
  def vectorWidths(session: UUID): Set[Int] = unbuilt("the widths of a session's vectors")
  // The stored form of a space's vectors (`StorePart.StoredForm`): this storage keeps a vector for each piece, as the
  // storage on ClickHouse does, and the specification of the forms builds nothing here
  // (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24).
  def form: SpaceForm = unbuilt("the stored form of a space's vectors")
  def textVectors: Set[(String, String)] = unbuilt("the stored form of a space's vectors")
}
