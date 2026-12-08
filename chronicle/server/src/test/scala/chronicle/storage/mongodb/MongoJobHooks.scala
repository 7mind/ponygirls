package chronicle.storage.mongodb

import chronicle.{IndexingStage, JobRecord, QueueRow, QueueSnapshot, StorePart}
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import scala.concurrent.duration.FiniteDuration

/** What the cases of jobs arrange and read of this store beside its ports (`ContractStore`, `QueueHooks`): a job's
  * row of the queue, read and planted; the jobs of the queue's snapshot; a job's record and the stage of its last
  * failure; and the store's time moved forward for the leases and the holds. Unit C3a builds them in this file,
  * through the storage's own units and building blocks. What a case reads of a job's annotation ledger and of its
  * accepted work is [[MongoCheckpointHooks]]', which unit C3b builds. The owners of the queue's snapshot, the owners'
  * targets and the faults are the store's own (`MongoContractStore`). */
trait MongoJobHooks extends MongoCheckpointHooks {
  protected def storage: MongoStorage
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C3a"))
  /** The jobs of the queue with their sources' owners, heads and tombstones, in the unit's state, for the queue's
    * snapshot (`MongoContractStore.queue`). The store keeps no job until unit C3a: none. */
  protected def queued(unit: ReadUnit): List[QueueSnapshot.Row] = Nil
  def queueRow(job: UUID): QueueRow = later("QueueHooks.queueRow")
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit = later("QueueHooks.plant")
  def job(id: UUID): JobRecord = later("ContractStore.job")
  def failureStage(job: UUID): Option[IndexingStage] = later("ContractStore.failureStage")
  def advance(duration: FiniteDuration): Unit = later("ContractStore.advance")
}
object MongoJobHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): none yet. `StorePart.Jobs` is
    * stated here once the storage has both parts of the concern, units C3a and C3b. */
  val parts: Set[StorePart] = Set.empty
}
