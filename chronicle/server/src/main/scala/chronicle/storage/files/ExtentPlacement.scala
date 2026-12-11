package chronicle.storage.files

import java.util.UUID

private[chronicle] final case class ExtentOwner(identity: OwnerIdentity, fileIndex: Int)
private[chronicle] final case class LogicalView(source: UUID, epoch: UUID, fileIndex: Int, committedEnd: Long)
private[chronicle] final case class FileExtent(offset: Long, length: Long, objectId: ObjectId, objectOffset: Long)
private[chronicle] final case class FilePreparation(token: WriterToken, bytes: chronicle.storage.files.Prepared)

/** Each archive owns the serialization, visibility and authority of its units. Empty files live in its manifest. */
private[chronicle] trait ExtentPlacement[R, W] {
  type Prepared
  type Extent
  def prepare(token: WriterToken, blocks: BoundedBlocks): Prepared
  /** Revalidate generation, authority and lease in this unit; an abandoned generation cannot name bytes. */
  def name(w: W, owner: ExtentOwner, logicalOffset: Long, prepared: Prepared): Unit
  def window(r: R, extent: Extent, from: Long, until: Long): Array[Byte]
  /** Record retirement work, not physical deletion. */
  def retire(w: W, owner: ExtentOwner): Unit
}

private[chronicle] enum EraseClaim {
  case Skip
  case Ticket(root: RootBinding, id: ObjectId, claim: UUID)
}
private[chronicle] trait EraseClaims[W] {
  /** Check all references and fence future naming before committing the replayable ticket. Unknown is not clearance. */
  def claimForErase(w: W, id: ObjectId, generation: Option[WriterGeneration]): EraseClaim
  /** Acknowledge only after durable physical erasure, outside the unit that issued the ticket. */
  def ackErased(w: W, ticket: EraseClaim.Ticket): Unit
}
