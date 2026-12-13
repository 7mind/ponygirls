package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.clickhouse.ReadView

trait ClickHouseContentHooks { self: ClickHouseStore =>
  // Content (slice A1).
  def archive: SessionArchive & SessionReads = storage
  /** A storage over an engine of its own on the same database, as a process started beside the first has one. */
  def opened(): SessionArchive = another()
  /** The head revision as it is stored, for a reader that may read the source: its envelope, its messages by the
    * storage's own pages and its raw files from the staged rows that its segments name, all in one unit. */
  def headSnapshot(reader: String, id: UUID): IngestRequest = storage.reading { view =>
    val (source, _, _) = Reads.source(view, reader, id, storage.indexingPolicy)
    stored(view, source, Reads.revision(view, id, source.head))
  }
  private def stored(view: ReadView, source: StoredSource, revision: StoredRevision): IngestRequest = {
    val held = Content.Held(source.owner, revision)
    val messages = (0 until revision.messages by 1000).toList.flatMap(from => Content.values(view, held, Content.sizes(view, held, from, math.min(revision.messages, from + 1000))).map(Content.message))
    val entries = revision.files.zipWithIndex.map((file, index) => RawFileInfo(index, file.path, file.sha256, file.bytes))
    val raw = RawFiles.Manifest(source.id, revision.revision, revision.binding, revision.epoch, revision.segments, entries)
    revision.request.copy(messages = messages, files = entries.map(file => RawFiles.file(view, raw.extent(source.owner, file), file)))
  }
  def ingestLegacy(owner: String, request: IngestRequest): IngestReceipt = storage.ingest(owner, request, LegacyStart.judged(request))
  def raws(windowBytes: Int): RawStore = storage.rawStore(windowBytes)
  def raw(reader: String, id: UUID, revision: Int): RawResult = raws(EpochWriter.segmentBytes).raw(reader, id, Some(revision))
  def messagesWithin(reader: String, id: UUID, offset: Int, limit: Int, view: ContentView, pageBytes: Long): MessagesResult =
    storage.messages(reader, id, offset, limit, Some(view), ReadBudget.unrestricted, pageBytes)
}
