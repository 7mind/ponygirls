package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{ReadView, SnapshotQuery}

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
    revision.request.copy(messages = messages, files = files(view, held, revision.files))
  }
  /** The raw files of a revision: the rows of `ch_raw` under the stages its segments name, each file's in the order
    * of their offsets, which must follow one another from 0 to the file's bytes. Whole files in one answer: a case's
    * read, where the raw port reads windows (slice A6). */
  private def files(view: ReadView, held: Content.Held, stored: List[StoredFile]): List[RawFile] = {
    val place = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Raw) + 1
    val rows = view.select(SnapshotQuery(s"SELECT toUInt32(file) AS file, toUInt64(byte_offset) AS offset, content FROM ${ChronicleTables.Raw.name} WHERE ${held.rows(place)} LIMIT 100000",
      List(held.table), held.parameters))(record => (record.whole("file").toInt, record.whole("offset"), record.text("content")))
    stored.zipWithIndex.map { (file, index) =>
      val segments = rows.filter(_._1 == index).sortBy(_._2)
      val offsets = segments.scanLeft(0L)((offset, segment) => offset + segment._3.getBytes(UTF_8).length)
      Check(segments.map(_._2) == offsets.init && offsets.last == file.bytes, "test", s"the raw rows of file $index do not follow one another to its ${file.bytes} bytes")
      RawFile(file.path, file.sha256, segments.map(_._3).mkString)
    }
  }
  def ingestLegacy(owner: String, request: IngestRequest): IngestReceipt = storage.ingest(owner, request, LegacyStart.judged(request))
  def raw(reader: String, id: UUID, revision: Int): RawResult = storage.reading { view =>
    val (source, _, _) = Reads.source(view, reader, id, storage.indexingPolicy)
    Check(revision > 0, "invalid", "content revision must be positive")
    val stored = Reads.revision(view, id, revision)
    RawResult(files(view, Content.Held(source.owner, stored), stored.files), revision)
  }
  def messagesWithin(reader: String, id: UUID, offset: Int, limit: Int, view: ContentView, pageBytes: Long): MessagesResult =
    storage.messages(reader, id, offset, limit, Some(view), ReadBudget.unrestricted, pageBytes)
}
