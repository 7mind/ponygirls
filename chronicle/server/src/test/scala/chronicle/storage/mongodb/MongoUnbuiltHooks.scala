package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID

/** The members of `ContractStore` that only cases of the parts this storage does not have call: the account plane
  * and the owner's mutations, uploads, the raw files' port, the archive index, a second registered embedding space,
  * the widths of a session's vectors and the stored form of a space's vectors ([[UnbuiltPorts]]). Each raises [[NotBuilt]] and names no unit; a member
  * that is a port is the storage's own answer. */
trait MongoUnbuiltHooks {
  protected def storage: MongoStorage
  private def unbuilt(what: String): Nothing = throw new NotBuilt(what, None)
  // The account plane and the owner's mutations.
  def accounts: AccountUnits = storage.accounts
  def mutations: OwnerMutations = storage.mutations
  def reindex: OwnerReindex = storage.reindex
  def auth(declared: Config): Auth = unbuilt("the account plane")
  def auth(declared: Config, jobs: JobBudget): Auth = unbuilt("the account plane")
  def share(owner: String, reader: String): Unit = unbuilt("groups and their members")
  def revokeSharing(owner: String, reader: String): Unit = unbuilt("groups and their members")
  def indexing(owner: String, allowed: Boolean, epoch: Long): Unit = unbuilt("the owners' indexing preferences")
  def chooseIndexing(owner: String, on: Boolean): Unit = unbuilt("the owners' indexing preferences")
  def retry(job: UUID): Unit = unbuilt("the owner's retry of a job")
  def retryFailed(owner: String): Long = unbuilt("the owner's retry of its failed jobs")
  def purge(id: UUID): Unit = unbuilt("the owner's purge of a source")
  def leftBehind(source: UUID): Int = unbuilt("the owner's purge of a source")
  def receipts(owner: String): Int = unbuilt("the receipts of the owner's requests")
  def endInvitation(invitation: UUID): Unit = unbuilt("groups and their invitations")
  // Uploads and the raw files' port.
  def uploads(config: Config, policy: UploadPolicy): UploadStore = storage.uploads(config, policy)
  def raws(windowBytes: Int): RawStore = storage.raws(windowBytes)
  def uploadRecord(upload: UUID): Option[UploadRecord] = unbuilt("part uploads")
  def stagedMessages(upload: UUID): Int = unbuilt("part uploads")
  def liveUploads(owner: String): Int = unbuilt("part uploads")
  def held[A](point: UploadPoint)(unit: => A)(meanwhile: => Unit): A = unbuilt("part uploads")
  def arriving[A](unit: => A): Arrival[A] = unbuilt("part uploads")
  def passLease(upload: UUID): Unit = unbuilt("part uploads")
  // The archive index.
  def archiveIndex: ArchiveIndex = storage.archiveIndex
  // A second registered embedding space of an annotation identity.
  def under(declared: Config): ContractStore = unbuilt("a process of another embedding space")
  def register(declared: Config): Unit = unbuilt("a second registered embedding space")
  def run(job: UUID): UUID = unbuilt("the runs that a run continues")
  def continuations: Map[(UUID, UUID), (UUID, UUID)] = unbuilt("the runs that a run continues")
  def spaceChanges: List[EmbeddingSpaceChange.Record] = unbuilt("the record of a retargeting")
  def references(job: UUID, run: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = unbuilt("the runs that a run continues")
  def vectorWidths(session: UUID): Set[Int] = unbuilt("the widths of a session's vectors")
  // The stored form of a space's vectors (`StorePart.StoredForm`): this storage keeps a vector for each piece, as the
  // storage on ClickHouse does, and the specification of the forms builds nothing here
  // (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24).
  def form: SpaceForm = unbuilt("the stored form of a space's vectors")
  def textVectors: Set[(String, String)] = unbuilt("the stored form of a space's vectors")
}
