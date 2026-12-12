package chronicle.storage.clickhouse

import chronicle.{Check, EpochWriter, OwnerTarget, Uploads, Wire}
import chronicle.api.{IngestReceipt, UploadPhase}
import chronicle.storage.files.ExtentOwner
import java.util.UUID
import ponygirls.clickhouse.WriteView

private[clickhouse] object ClickHouseUploadCommit {
  import ChronicleKinds.*
  import ClickHouseUploadRows.*

  /** A part's stage handles have already been spent by its acceptance block. Transfer the names, not the handles
    * or their contents. At the old head each stage belongs to its part; at the new head each belongs to a segment. */
  def publish(view: WriteView, limits: StorageLimits, a: StoredUpload, source: Option[StoredSource], target: OwnerTarget,
    indexing: Ingest.Indexing): IngestReceipt = {
    val f = a.frontier
    val parts = partsOf(view, a)
    val envelope = Uploads.envelope(a.declaration)
    val revision = StoredRevision(a.source, a.declaration.expectedRevision + 1, UUID.randomUUID(), a.epoch, f.segments, a.messageEnd, f.recordEnd,
      f.messageBytes, f.fragments, List(StoredFile(a.declaration.rawPath, a.declaration.digest, a.rawEnd)),
      f.chain, f.rawState, f.messageTime, RevRow.described(envelope), Wire.parse(EpochWriter.envelope(envelope)))
    if (Measure.of(RevRow.row(revision)) > limits.rowBytes)
      RawFiles.oversized("upload-revision-row", s"the upload's revision must fit a ${limits.rowBytes}-byte projected row")
    val base = a.declaration.base.map { _ =>
      val head = view.get(Rev.name, RevRow.key(a.source, a.declaration.expectedRevision)).map(RevRow.value).getOrElse(Stored.broken(Rev))
      if (head.epoch != a.epoch) Stored.broken(Upload)
      head
    }
    var segmentNumber = base.fold(0)(_.segments)
    var offset = base.fold(0L)(_.files.head.bytes)
    var messages = base.fold(0)(_.messages)
    var records = base.fold(0)(_.records)
    var indexes = 0L
    val rawPlans = parts.flatMap { part =>
      val planned = part.segment.map { segment =>
        if (segment.source != a.source || segment.epoch != a.epoch || segment.number != segmentNumber || segment.first != messages || segment.firstRecord != records ||
          segment.raw.size > 1 || segment.stages.forall(_.isEmpty) || segment.messages < 0 || segment.records < 0) Stored.broken(Part)
        segmentNumber = Math.incrementExact(segmentNumber)
        messages = Math.addExact(messages, segment.messages)
        records = Math.addExact(records, segment.records)
        val raw = segment.raw.headOption.map { range =>
          if (range.file != 0 || range.offset != offset || range.bytes <= 0L || part.lengths.exists(n => n <= 0 || n > EpochWriter.segmentBytes) ||
            part.lengths.iterator.map(_.toLong).sum != range.bytes) Stored.broken(Part)
          offset = Math.addExact(offset, range.bytes)
          val plan = RawFiles.FilePlan(RawFiles.token(a.source, a.epoch, a.id), range.bytes, part.lengths, Vector.empty)
          val file = RawFiles.AtFile(range.file, range.offset, 0L, plan)
          indexes += RawFiles.indexRows(List(file), segment.number).size.toLong
          file
        }
        if (raw.isEmpty && part.lengths.nonEmpty) Stored.broken(Part)
        (part, segment, raw)
      }
      if (part.ends.exists(_ != ClickHouseTransferUploadsChecks.Ends(messages, offset, records))) Stored.broken(Part)
      planned
    }
    Check((segmentNumber, offset, messages, records, indexes) == (f.segments, f.rawEnd, f.messageEnd, f.recordEnd, f.indexRows),
      "internal", "the upload's part names do not reproduce its frontiers")
    val singleEmpty = parts.filter(p => a.parts == 1 && p.segment.isEmpty && p.ends.nonEmpty)
    val minimumRows = 1L + 2L * rawPlans.size + indexes + singleEmpty.size
    if (minimumRows > view.unitLimits.rows) RawFiles.oversized("upload-promotion", s"the upload's parts and offsets alone need $minimumRows versions with the header")
    rawPlans.foreach { (part, segment, raw) =>
      raw.foreach(file => RawFiles.Native.name(RawFiles.Naming(view, segment, file), ExtentOwner(file.plan.token.owner, file.file), file.offset, file.plan))
      view.put(SegRow.row(segment))
      view.put(partRow(part.released(keepEnds = a.parts > 1)))
    }
    singleEmpty.foreach(p => view.put(partRow(p.released(keepEnds = false))))
    val receipt = Ingest.uploaded(view, limits, a.owner, a.key, envelope, receiptDigest(Uploads.declarationDigest(a.declaration)), source, target, indexing, revision,
      () => Content.insert(view.staging, ChronicleTables.Fragments, a.owner, a.source,
        Content.metadataFragments(envelope).iterator.zipWithIndex.map((value, ordinal) => Content.fragmentRow(ordinal.toLong, value))).fold("")(view.record))
    end(view, a, UploadPhase.Committed, None, Some(receipt))
    receipt
  }
}
