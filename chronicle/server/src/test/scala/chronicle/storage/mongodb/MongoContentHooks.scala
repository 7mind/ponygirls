package chronicle.storage.mongodb

import chronicle.{Check, LegacyStart, ReadBudget, StorePart}
import chronicle.api.{ContentView, IngestReceipt, IngestRequest, MessagesResult, RawFile, RawResult}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.mongodb.ReadUnit

/** What the cases of content arrange and read of this store beside its ports (`ContractStore`): the head revision as
  * it is stored, an ingest of a start that only an earlier release admitted, a revision's raw files by a read of the
  * store's own, and a page of messages under another bound. Each goes
  * through the storage's own units and building blocks ([[MongoContentHooks]], the object). */
trait MongoContentHooks {
  protected def storage: MongoStorage
  def headSnapshot(reader: String, id: UUID): IngestRequest = MongoContentHooks.headSnapshot(storage, reader, id)
  def ingestLegacy(owner: String, request: IngestRequest): IngestReceipt = storage.ingest(owner, request, LegacyStart.judged(request))
  def raw(reader: String, id: UUID, revision: Int): RawResult = MongoContentHooks.raw(storage, reader, id, revision)
  def messagesWithin(reader: String, id: UUID, offset: Int, limit: Int, view: ContentView, pageBytes: Long): MessagesResult =
    storage.messages(reader, id, offset, limit, Some(view), ReadBudget.unrestricted, pageBytes)
}
object MongoContentHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): content, Find within a session
    * and the context of a message. */
  val parts: Set[StorePart] = Set(StorePart.Content, StorePart.Find, StorePart.Context)
  /** The positions of one read of a revision's messages. */
  private val Page = 1000
  /** The revision `stored` as the request that it was: its envelope, its messages by the storage's own reads of
    * their positions, and its raw files from their strides, of the unit's state. */
  def snapshot(unit: ReadUnit, stored: StoredRevision): IngestRequest = {
    val messages = (0 until stored.messages by Page).toList.flatMap { from =>
      Content.values(unit, stored.extent, Content.sizes(unit, stored.extent, from, math.min(stored.messages, from + Page), None), None)
    }
    stored.request.copy(messages = messages, files = files(unit, stored))
  }
  /** The raw files of a revision, whole: of each the strides below its size, which follow one another from its first
    * byte to its last ([[Content.raw]]). A case's read, where the raw files' port reads windows. */
  def files(unit: ReadUnit, stored: StoredRevision): List[RawFile] = stored.files.zipWithIndex.map { (file, index) =>
    RawFile(file.path, file.sha256, new String(Content.raw(unit, stored.extent, index, file.bytes), UTF_8))
  }
  /** The head revision as it is stored, for a reader that may read the source, all of one unit. */
  def headSnapshot(storage: MongoStorage, reader: String, id: UUID): IngestRequest = storage.reading { unit =>
    val source = Sources.readable(unit, reader, id).getOrElse(Reads.noSession)
    snapshot(unit, Content.revision(unit, id, source.head).getOrElse(Reads.noView))
  }
  def raw(storage: MongoStorage, reader: String, id: UUID, revision: Int): RawResult = storage.reading { unit =>
    Sources.readable(unit, reader, id).getOrElse(Reads.noSession)
    Check(revision > 0, "invalid", "content revision must be positive")
    RawResult(files(unit, Content.revision(unit, id, revision).getOrElse(Reads.noView)), revision)
  }
}

private[mongodb] object MongoPlacedContentHooks {
  def files(unit: ReadUnit, stored: StoredRevision, placement: MongoFilePlacement): List[RawFile] = stored.files.zipWithIndex.map { (file, index) =>
    RawFile(file.path, file.sha256, new String(placement.window(unit, stored.extent.epoch, index, file.bytes, 0L, file.bytes), UTF_8))
  }
  def snapshot(unit: ReadUnit, stored: StoredRevision, placement: MongoFilePlacement): IngestRequest = {
    val page = 1000
    val messages = (0 until stored.messages by page).toList.flatMap { at =>
      Content.values(unit, stored.extent, Content.sizes(unit, stored.extent, at, math.min(stored.messages, at + page), None), None)
    }
    stored.request.copy(messages = messages, files = files(unit, stored, placement))
  }
}
