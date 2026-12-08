package chronicle.storage.mongodb

import chronicle.{Claim, IndexedChunk, StorePart}
import java.util.UUID

/** What the cases of publications arrange and read of this store beside its ports (`ContractStore`): a publication
  * stored without its validation, what the switches left for retirement, a generation marked retired or labelled as
  * a leftover, the staged generation of a job's run, and a job's resume hint. Unit C4 builds them in this file,
  * through the storage's own units and building blocks. */
trait MongoPublicationHooks {
  protected def storage: MongoStorage
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C4"))
  def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit = later("ContractStore.storePublication")
  def retirements: Int = later("ContractStore.retirements")
  def retire(generation: UUID): Unit = later("ContractStore.retire")
  def leftover(generation: UUID)(body: => Unit): Unit = later("ContractStore.leftover")
  def staged(job: UUID): Option[UUID] = later("ContractStore.staged")
  def resumeHint(job: UUID): Option[String] = later("ContractStore.resumeHint")
}
object MongoPublicationHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): none yet. Unit C4 states here
    * `StorePart.Publications`. */
  val parts: Set[StorePart] = Set.empty
}
