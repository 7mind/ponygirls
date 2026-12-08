package chronicle.storage.mongodb

import chronicle.StorePart
import chronicle.api.{ContentView, IngestReceipt, IngestRequest, MessagesResult, RawResult}
import java.util.UUID

/** What the cases of content arrange and read of this store beside its ports (`ContractStore`): the head revision as
  * it is stored, an ingest of a start that only an earlier release admitted, a revision's raw files by a read of the
  * store's own (the raw files' port is not built on MongoDB), and a page of messages under another bound. Unit C1
  * builds them in this file, through the storage's own units and building blocks. */
trait MongoContentHooks {
  protected def storage: MongoStorage
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C1"))
  def headSnapshot(reader: String, id: UUID): IngestRequest = later("ContractStore.headSnapshot")
  def ingestLegacy(owner: String, request: IngestRequest): IngestReceipt = later("ContractStore.ingestLegacy")
  def raw(reader: String, id: UUID, revision: Int): RawResult = later("ContractStore.raw")
  def messagesWithin(reader: String, id: UUID, offset: Int, limit: Int, view: ContentView, pageBytes: Long): MessagesResult = later("ContractStore.messagesWithin")
}
object MongoContentHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): none yet. Unit C1 states here
    * `StorePart.Content`, `StorePart.Find` and `StorePart.Context`, each once the storage has it. */
  val parts: Set[StorePart] = Set.empty
}
