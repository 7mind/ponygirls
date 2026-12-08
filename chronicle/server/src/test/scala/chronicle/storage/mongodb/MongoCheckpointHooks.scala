package chronicle.storage.mongodb

import chronicle.{IndexingStage, LedgerRecord, PartialRecord, WorkerEvidence}
import java.util.UUID

/** What the cases of the annotation ledger and of accepted work read of this store beside its ports
  * (`ContractStore`): a job's annotation ledger, its partial answers, its chain markers, its accepted work and the
  * references of its run, the lines of everything the store keeps of it, and what a worker's suite reads of its
  * claims and its ledger. Unit C3b builds them in this file, through the storage's own units and building blocks;
  * the hooks of the queue are [[MongoJobHooks]]', which extends this trait. */
trait MongoCheckpointHooks {
  protected def storage: MongoStorage
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C3b"))
  def ledger(job: UUID, window: Int): List[LedgerRecord] = later("ContractStore.ledger")
  def partials(job: UUID): List[PartialRecord] = later("ContractStore.partials")
  def chainMarkers(job: UUID): List[Option[UUID]] = later("ContractStore.chainMarkers")
  def written(job: UUID): List[String] = later("ContractStore.written")
  def acceptedParts(job: UUID, stage: IndexingStage): Int = later("ContractStore.acceptedParts")
  def references(job: UUID): Map[(IndexingStage, Int, Int), (UUID, Int, Int)] = later("ContractStore.references")
  def evidence(job: UUID): WorkerEvidence = later("ContractStore.evidence")
}
