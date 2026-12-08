package chronicle.storage.mongodb

import chronicle.{IndexingStage, JobRecord, LedgerRecord, PartialRecord, QueueRow, QueueSnapshot, StorePart, WorkerEvidence}
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import scala.concurrent.duration.FiniteDuration

/** What the cases of jobs arrange and read of this store beside its ports (`ContractStore`, `QueueHooks`): a job's
  * row of the queue, read and planted; the jobs of the queue's snapshot; a job's record, its annotation ledger, its
  * partial answers, its chain markers and its accepted work; and the store's time moved forward for the leases and
  * the holds. Unit C3 builds them in this file, through the storage's own units and building blocks. The owners of
  * the queue's snapshot, the owners' targets and the faults are the store's own (`MongoContractStore`). */
trait MongoJobHooks {
  protected def storage: MongoStorage
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C3"))
  /** The jobs of the queue with their sources' owners, heads and tombstones, in the unit's state, for the queue's
    * snapshot (`MongoContractStore.queue`). The store keeps no job until unit C3: none. */
  protected def queued(unit: ReadUnit): List[QueueSnapshot.Row] = Nil
  def queueRow(job: UUID): QueueRow = later("QueueHooks.queueRow")
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit = later("QueueHooks.plant")
  def job(id: UUID): JobRecord = later("ContractStore.job")
  def failureStage(job: UUID): Option[IndexingStage] = later("ContractStore.failureStage")
  def ledger(job: UUID, window: Int): List[LedgerRecord] = later("ContractStore.ledger")
  def partials(job: UUID): List[PartialRecord] = later("ContractStore.partials")
  def chainMarkers(job: UUID): List[Option[UUID]] = later("ContractStore.chainMarkers")
  def written(job: UUID): List[String] = later("ContractStore.written")
  def acceptedParts(job: UUID, stage: IndexingStage): Int = later("ContractStore.acceptedParts")
  def references(job: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = later("ContractStore.references")
  def evidence(job: UUID): WorkerEvidence = later("ContractStore.evidence")
  def advance(duration: FiniteDuration): Unit = later("ContractStore.advance")
}
object MongoJobHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): none yet. Unit C3 states here
    * `StorePart.Jobs`. */
  val parts: Set[StorePart] = Set.empty
}
