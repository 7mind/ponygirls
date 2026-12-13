package chronicle.storage.clickhouse

import chronicle.{EpochWriter, MessageChain, ResumableSha256, Uploads, Wire}
import chronicle.api.{IngestRequest, RawFile}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID

/** The one empty archive in the focused accepted-work fixtures, expressed as frozen input facts. */
private[clickhouse] object ClickHouseTransferWorkAcceptedParents {
  def emptyArchive(owner: String, sample: IngestRequest, session: UUID): Vector[Record] = {
    val empty = Digest.hash(Vector.empty)
    val path = "empty.jsonl"
    val request = sample.copy(messages = Nil, digest = empty.hex, files = List(RawFile(path, empty.hex, "")))
    val prefix = Prefix(0, 0, 0L, 0L, 0L, ResumableSha256().state.toVector, Digest(MessageChain.initial.toVector), None)
    val id = RevisionId(session, 1)
    val origin = ArchiveOrigin.Epoch(UUID.randomUUID())
    val file = FileId(origin, 0)
    val length = ValueRef(0L, empty)
    Vector(Record.Source(session, owner, Uploads.sourceKey(request.source), 1, None, false),
      Record.Revision(id, UUID.randomUUID(), origin, Some(empty.hex),
        Value.SemanticJson(Wire.parse(EpochWriter.envelope(request))), Some(prefix), 0, 1),
      Record.Origin(origin, session, Some(path), 0, 0), Record.RevisionFile(id, 0, file, path, length), Record.File(file, length))
  }
}
