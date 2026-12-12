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
  def publish(view: WriteView, limits: StorageLimits, a: StoredUpload, source: Option[StoredSource], base: Option[StoredRevision], target: OwnerTarget,
    indexing: Ingest.Indexing)(nameHead: ClickHouseHeadWrite.Naming): IngestReceipt = {
    val f = a.frontier
    val parts = partsOf(view, a)
    val envelope = Uploads.envelope(a.declaration)
    val revision = StoredRevision(a.source, a.declaration.expectedRevision + 1, UUID.randomUUID(), a.epoch, f.segments, a.messageEnd, f.recordEnd,
      f.messageBytes, f.fragments, List(StoredFile(a.declaration.rawPath, a.declaration.digest, a.rawEnd)),
      f.chain, a.root.fold(f.rawState)(RevRow.packedRaw(_, f.rawState)), f.messageTime, RevRow.described(envelope), Wire.parse(EpochWriter.envelope(envelope)))
    if (Measure.of(RevRow.row(revision)) > limits.rowBytes)
      RawFiles.oversized("upload-revision-row", s"the upload's revision must fit a ${limits.rowBytes}-byte projected row")
    if (base.exists(_.epoch != a.epoch)) Stored.broken(Upload)
    var segmentNumber = base.fold(0)(_.segments)
    var offset = base.fold(0L)(_.files.head.bytes)
    var messages = base.fold(0)(_.messages)
    var records = base.fold(0)(_.records)
    var indexes = 0L
    var fileVersions = 0L
    val rawSlot = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Raw)
    val rawPlans = parts.flatMap { part =>
      val planned = part.segment.map { segment =>
        if (segment.source != a.source || segment.epoch != a.epoch || segment.number != segmentNumber || segment.first != messages || segment.firstRecord != records ||
          segment.raw.size > 1 || (segment.stages.forall(_.isEmpty) && part.file.isEmpty) || segment.messages < 0 || segment.records < 0 ||
          (a.root.nonEmpty && (segment.stages(rawSlot).nonEmpty || part.lengths.nonEmpty))) Stored.broken(Part)
        segmentNumber = Math.incrementExact(segmentNumber)
        messages = Math.addExact(messages, segment.messages)
        records = Math.addExact(records, segment.records)
        val raw = segment.raw.headOption.map { range =>
          if (range.file != 0 || range.offset != offset || range.bytes <= 0L) Stored.broken(Part)
          offset = Math.addExact(offset, range.bytes)
          a.root match {
            case None =>
              if (part.file.nonEmpty || part.lengths.exists(n => n <= 0 || n > EpochWriter.segmentBytes) ||
                part.lengths.iterator.map(_.toLong).sum != range.bytes) Stored.broken(Part)
              val plan = RawFiles.FilePlan(RawFiles.token(a.source, a.epoch, a.id), range.bytes, part.lengths, Vector.empty)
              val file = RawFiles.AtFile(range.file, range.offset, 0L, plan)
              val rows = RawFiles.indexRows(List(file), segment.number).size.toLong
              indexes += rows
              fileVersions += rows
              Left(file)
            case Some(_) =>
              val fs = ClickHouseUploadFiles.promotion(view, a, part)
              indexes += fs.proofs.size.toLong
              fileVersions += fs.rows
              Right(fs)
          }
        }
        if (raw.isEmpty && (part.lengths.nonEmpty || part.file.nonEmpty)) Stored.broken(Part)
        (part, segment, raw)
      }
      if ((a.root.nonEmpty && part.ends.isEmpty) || part.ends.exists(_ != ClickHouseTransferUploadsChecks.Ends(messages, offset, records))) Stored.broken(Part)
      planned
    }
    Check((segmentNumber, offset, messages, records, indexes) == (f.segments, f.rawEnd, f.messageEnd, f.recordEnd, f.indexRows),
      "internal", "the upload's part names do not reproduce its frontiers")
    val singleEmpty = parts.filter(p => a.parts == 1 && p.segment.isEmpty && p.ends.nonEmpty)
    val minimumRows = 1L + 2L * rawPlans.size + fileVersions + singleEmpty.size
    if (minimumRows > view.unitLimits.rows) RawFiles.oversized("upload-promotion", s"the upload's parts and offsets alone need $minimumRows versions with the header")
    rawPlans.foreach { (part, segment, raw) =>
      raw.foreach {
        case Left(file) => RawFiles.Native.name(RawFiles.Naming(view, segment, file), ExtentOwner(file.plan.token.owner, file.file), file.offset, file.plan)
        case Right(fs) => fs.name(view, a.root.getOrElse(ClickHouseFileRows.bindingFailure()))
      }
      view.put(SegRow.row(segment))
      view.put(partRow(part.released(keepEnds = a.parts > 1)))
    }
    singleEmpty.foreach(p => view.put(partRow(p.released(keepEnds = false))))
    val receipt = Ingest.uploaded(view, limits, a.owner, a.key, envelope, receiptDigest(Uploads.declarationDigest(a.declaration)), source, target, indexing, revision,
      () => Content.insert(view.staging, ChronicleTables.Fragments, a.owner, a.source,
        Content.metadataFragments(envelope).iterator.zipWithIndex.map((value, ordinal) => Content.fragmentRow(ordinal.toLong, value))).fold("")(view.record))(nameHead)
    end(view, a, UploadPhase.Committed, None, Some(receipt))
    receipt
  }
}
