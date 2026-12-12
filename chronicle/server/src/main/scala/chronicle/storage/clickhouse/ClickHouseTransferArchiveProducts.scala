package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, EpochWriter, MessageChain, ResumableSha256, Uploads, Wire}
import chronicle.api.{IngestReceipt, IngestRequest, Message, UploadPhase}
import chronicle.storage.transfer.{Manifest, Refusal}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ReadView, Row, StagedRow, StagedValue}

private[clickhouse] object ClickHouseTransferArchiveProducts {
  import ClickHouseTransferArchiveValues.*

  final case class MessageCut(count: Int, bytes: Long, fragments: Long, chain: Digest, latest: Option[Instant]) {
    def append(message: Message, compactBytes: Long): MessageCut = MessageCut(Math.incrementExact(count), Math.addExact(bytes, compactBytes),
      Math.addExact(fragments, Math.ceilDiv(message.text.getBytes(UTF_8).length.toLong, EpochWriter.fragmentTextBytes.toLong)),
      Digest(MessageChain.extend(chain.bytes.toArray, Iterator.single(message)).toVector),
      (latest.iterator ++ ArchiveProjection.parsedTime(message.timestamp)).maxOption)
  }
  object MessageCut {
    val empty: MessageCut = MessageCut(0, 0L, 0L, Digest(MessageChain.initial.toVector), None)
  }
  final case class RawCut(records: Int, aggregate: Digest, state: Option[Bytes])
  final case class MessageProduct(message: Message, compact: String, cost: Long, bytes: Long, row: StagedRow) {
    def fragments(first: Long): Iterator[StagedRow] = Content.messageFragments(message).zipWithIndex.map { (text, index) =>
      Content.fragmentRow(Math.addExact(first, index.toLong), text)
    }
  }

  /** `compact` measures product encoding, never the canonical frame or JSONB display size. */
  def messageRow(row: Record.Message, body: Json, room: Long, maxValueBytes: Long): MessageProduct = {
    val key = Manifest.key(row)
    restored(key, row.message, body, maxValueBytes)
    val message = checked(key, Refusal.InvalidRecord)(Wire.decode(Message.codecJson, body))
    check(key, row.position >= 0 && row.id == message.id)
    same(key, body, Wire.encode(Message.codecJson, message))
    val (compact, cost) = checked(key, Refusal.Limit)(Content.encodeMessage(message, room))
    val bytes = compact.getBytes(UTF_8).length.toLong
    MessageProduct(message, compact, cost, bytes, Content.messageRow(row.position.toLong, message, compact, cost, bytes))
  }

  def keyRow(origin: ArchiveOrigin, index: Int, digests: Vector[Digest]): Option[StagedRow] = {
    val key = Key(Kind.RecordKey, Vector(Part.Archive(origin), Part.Num(index), Part.Hash(digests.headOption.getOrElse(MessageCut.empty.chain))))
    check(key, origin.isInstanceOf[ArchiveOrigin.Epoch] && index >= 0 && digests.size <= 2 && digests.distinct.size == digests.size)
    Option.when(digests.nonEmpty)(StagedRow(index.toLong, List(StagedValue.Text(digests.map(_.hex).mkString(" ")))))
  }

  def revisionKey(id: RevisionId): Key = Key(Kind.Revision, Vector(Part.Id(id.session), Part.Num(id.revision)))

  def revisionRow(row: Record.Revision, body: Json, privateEpoch: Option[UUID], segments: Int,
    files: Vector[Record.RevisionFile], messages: MessageCut, raw: RawCut, maxValueBytes: Long): Row = {
    val key = Manifest.key(row)
    restored(key, row.envelope, body, maxValueBytes)
    val description = envelope(key, body)
    val ds = description.digest
    check(key, row.digest.contains(ds) && digest(key, ds) == raw.aggregate, Refusal.InvalidBytes)
    check(key, row.id.revision > 0 && description.expectedRevision == row.id.revision - 1 && segments >= 0 && messages.count == row.messages)
    check(key, files.size == row.files && files.zipWithIndex.forall { (f, i) =>
      f.revision == row.id && f.file == i && f.origin == FileId(row.origin, i)
    }, Refusal.MissingLink)
    val epoch = row.origin match {
      case ArchiveOrigin.Epoch(id) =>
        check(key, privateEpoch.isEmpty && files.size == 1 && row.prefix.nonEmpty)
        val expected = Prefix(messages.count, raw.records, files.head.prefix.length, messages.bytes, messages.fragments,
          raw.state.getOrElse(refuse(key, Refusal.InvalidBytes)), messages.chain, messages.latest)
        check(key, row.prefix.contains(expected), Refusal.InvalidBytes)
        val state = checked(key, Refusal.InvalidBytes)(ResumableSha256.resume(expected.rawState.toArray))
        check(key, state.length == expected.rawBytes && Digest(state.digest.toVector) == files.head.prefix.sha256 &&
          state.state.toVector == expected.rawState, Refusal.InvalidBytes)
        id
      case ArchiveOrigin.Legacy(id) =>
        check(key, id == row.id && row.prefix.isEmpty && raw.state.isEmpty)
        privateEpoch.getOrElse(refuse(key, Refusal.MissingLink))
    }
    RevRow.row(StoredRevision(row.id.session, row.id.revision, row.binding, epoch, segments, messages.count, raw.records,
      messages.bytes, messages.fragments, files.map(f => StoredFile(f.path, f.prefix.sha256.hex, f.prefix.length)).toList,
      messages.chain.hex, raw.state.map(b => java.util.HexFormat.of().formatHex(b.toArray)), messages.latest.map(_.toString), RevRow.described(description), body))
  }

  def origin(cut: StoredRevision): ArchiveOrigin = {
    val key = revisionKey(RevisionId(cut.source, cut.revision))
    val (root, state) = checked(key, Refusal.InvalidRecord)(RevRow.rawEncoding(cut.rawState))
    check(key, root.isEmpty, Refusal.Placement)
    if (state.isEmpty) ArchiveOrigin.Legacy(RevisionId(cut.source, cut.revision)) else ArchiveOrigin.Epoch(cut.epoch)
  }

  /** Independent receiving-side charges, with the current unit's actual control limits and every product header.
    * The seam adds its own intents, consumption and journal costs to these product-only quantities. */
  final case class ProductCharge(versions: Long, bytes: Long, largestRow: Long, inserts: Vector[ClickHouseTransferKindSeam.InsertCost]) {
    def stagedRows: Long = inserts.iterator.map(_.rows.toLong).sum
    def statementBytes: Long = inserts.iterator.map(_.encodedBytes).sum
    def seam(continuationBytes: Int, streamed: Set[ValueField]): ClickHouseTransferKindSeam.Cost =
      ClickHouseTransferKindSeam.Cost(versions - 1L, bytes - Measure.HeaderBytes, largestRow, stagedRows,
        inserts.iterator.map(_.characters).sum, inserts, continuationBytes, streamed)
  }
  def charge(key: Key, control: Iterable[Row], inserts: Iterable[ClickHouseTransferKindSeam.ProductInsert],
    limits: StorageLimits, maxInsertBytes: Long): ProductCharge = {
    val versions = 1L + control.size
    val bytes = Measure.HeaderBytes + control.iterator.map(Measure.of).sum
    val largest = control.iterator.map(Measure.of).maxOption.getOrElse(0L)
    check(key, versions <= limits.unitRows && bytes <= limits.unitBytes && largest <= limits.rowBytes &&
      control.forall(RawFiles.maxControlLine(_) <= limits.rawUnitRowJson), Refusal.Limit)
    val costs = inserts.iterator.map { insert =>
      val fields = List("namespace", "source", "stage", "ordinal") ++ insert.table.columns.map(_.name)
      val framing = fields.iterator.map(_.length.toLong + 3L).sum + fields.size + 2L
      val identity = Measure.json(insert.namespace) + Measure.json(insert.source) + Measure.json(RawFiles.StageWidthPlaceholder)
      var encoded = 0L
      var characters = 0L
      var largestFrame = 0L
      check(key, insert.rows.nonEmpty)
      insert.rows.foreach { row =>
        val rowBytes = framing + identity + row.ordinal.toString.length + row.values.iterator.map {
          case StagedValue.Text(value) => characters = Math.addExact(characters, value.length.toLong); Measure.json(value)
          case _ => refuse(key, Refusal.InvalidRecord)
        }.sum
        check(key, row.values.size == insert.table.columns.size)
        check(key, rowBytes <= limits.stagedRowBytes && rowBytes <= maxInsertBytes - encoded, Refusal.Limit)
        encoded += rowBytes
        largestFrame = largestFrame.max(rowBytes)
      }
      ClickHouseTransferKindSeam.InsertCost(insert.table, insert.namespace, insert.source, insert.rows.size, characters,
        encoded, largestFrame, RawFiles.StageWidthPlaceholder.length)
    }.toVector
    ProductCharge(versions, bytes, largest, costs)
  }

  def envelope(key: Key, body: Json): IngestRequest = checked(key, Refusal.InvalidRecord) {
    val snapshot = Wire.decode(IngestRequest.codecJson, body.deepMerge(Json.obj("messages" -> Json.arr(), "files" -> Json.arr())))
    same(key, body, Wire.parse(EpochWriter.envelope(snapshot)))
    snapshot
  }

  def segmentRow(parent: Record.Revision, value: StoredSegment, acknowledged: Vector[ClickHouseTransferKindSeam.Acknowledged],
    owner: String, epoch: UUID, previous: (Int, Int, Int)): Row = {
    val key = Manifest.key(parent)
    check(key, value.source == parent.id.session && value.epoch == epoch &&
      (value.number, value.first, value.firstRecord) == previous && value.messages >= 0 && value.records >= 0 && value.fragments >= 0)
    check(key, acknowledged.map(_.table).distinct == acknowledged.map(_.table) && acknowledged.forall(a =>
      a.namespace == owner && a.source == value.source.toString && a.id.length == RawFiles.StageWidthPlaceholder.length &&
        ChronicleTables.SegmentTables.contains(a.table)))
    val stages = ChronicleTables.SegmentTables.map(table => acknowledged.find(_.table == table).fold("")(_.id)).toVector
    check(key, value.stages == stages && stages.exists(_.nonEmpty) &&
      stages(0).nonEmpty == (value.messages > 0) && stages(1).nonEmpty == value.raw.nonEmpty && stages(3).nonEmpty == (value.fragments > 0))
    check(key, value.raw.map(_.file).distinct.size == value.raw.size && value.raw.forall(r =>
      r.file >= 0 && r.file < parent.files && r.offset >= 0 && r.bytes > 0 && r.offset <= Long.MaxValue - r.bytes))
    SegRow.row(value)
  }

  def placement(value: Placement): Unit = if (value != Placement.Store)
    throw chronicle.storage.transfer.TransferFailure(Refusal.Placement, Some(Kind.FileExtent))

  /** Shape-based admission, not a promise that a native seek has population-independent work. Supply
    * ceilings from the owned measurement; the importer runs both passes BEFORE it reserves a target. */
  final case class PopulationCaps(kindRows: Long, kindFrameBytes: Long, originMessages: Int, originRecords: Int,
    originMessageBytes: Long, originRawBytes: Long, valueBytes: Long) {
    require(kindRows > 0 && kindFrameBytes > 0 && originMessages > 0 && originRecords > 0 &&
      originMessageBytes > 0 && originRawBytes > 0 && valueBytes > 0)
  }
  private val archiveKinds = Set(Kind.Revision, Kind.Origin, Kind.Message, Kind.RecordKey, Kind.RevisionFile,
    Kind.File, Kind.FileBlock, Kind.IngestReceipt)

  /** A conservative initial receiving envelope from the owned probes. The late-seek population is
    * not a full-cut proof: keep the per-origin limit at the separately checked 256-message shape. */
  val measuredPopulation: PopulationCaps = PopulationCaps(40960L, 96L * BlockBytes, 256, 5,
    BlockBytes.toLong + 1024L, 2L * BlockBytes + 1024L, BlockBytes.toLong + 1024L)
  private val companionRows = Map(Kind.Revision -> 319L, Kind.Origin -> 319L, Kind.RecordKey -> 4L,
    Kind.RevisionFile -> 319L, Kind.File -> 319L, Kind.FileBlock -> 162L, Kind.IngestReceipt -> 319L)

  def admitMeasuredManifest(manifest: SealedManifest): Unit = admitManifest(manifest, measuredPopulation, companionRows)

  /** Use exact summary ranges to locate the first whole-kind row/frame charge that cannot fit. */
  def admitManifest(manifest: SealedManifest, caps: PopulationCaps, kindRows: Map[Kind, Long]): Unit = {
    placement(manifest.header.placement)
    manifest.check()
    manifest.kinds.iterator.filter(k => archiveKinds(k.kind)).foreach { summary =>
      var rows = kindRows.get(summary.kind).fold(caps.kindRows)(_.min(caps.kindRows))
      var bytes = caps.kindFrameBytes
      summary.ranges.foreach { range =>
        if (range.count > rows || range.bytes > bytes)
          throw chronicle.storage.transfer.TransferFailure(Refusal.Limit, Some(summary.kind), Some(range.range))
        rows -= range.count
        bytes -= range.bytes
      }
    }
  }

  /** Fold admitted parents in Manifest order. Keep only the current origin's charge in each ordered family.
    * Blocked parents contribute their entire semantic length, not their reference frame size. */
  final class FrozenPopulation(caps: PopulationCaps) {
    private var last = Option.empty[Key]
    private var group = Option.empty[(Kind, ArchiveOrigin)]
    private var bytes = 0L
    private var kindPayload = 0L
    private def add(key: Key, origin: ArchiveOrigin, charge: Long, limit: Long): Unit = {
      val current = key.kind -> origin
      if (!group.contains(current)) { group = Some(current); bytes = 0L }
      check(key, charge >= 0 && charge <= limit - bytes, Refusal.Limit)
      bytes += charge
    }
    def observe(record: Record): Unit = if (archiveKinds(record.kind)) {
      val key = Manifest.key(record)
      check(key, last.forall(keyOrder.lt(_, key)), Refusal.InvalidCursor)
      if (!last.exists(_.kind == key.kind)) kindPayload = 0L
      last = Some(key)
      values(record).foreach { (_, value) =>
        val charge = admitValue(key, value, caps.valueBytes)
        check(key, charge <= caps.kindFrameBytes - kindPayload, Refusal.Limit)
        kindPayload += charge
      }
      record match {
        case r: Record.Origin =>
          val messages = Key(Kind.Message, Vector(Part.Archive(r.id), Part.Num(r.messageEnd.toLong)))
          val keys = Key(Kind.RecordKey, Vector(Part.Archive(r.id), Part.Num(r.recordEnd.toLong), Part.Hash(MessageCut.empty.chain)))
          check(messages, r.messageEnd >= 0 && r.messageEnd <= caps.originMessages, Refusal.Limit)
          check(keys, r.recordEnd >= 0 && r.recordEnd <= caps.originRecords, Refusal.Limit)
        case r: Record.Revision =>
          check(key, r.digest.nonEmpty)
          r.prefix.foreach(p => check(key, p.rawBytes <= caps.originRawBytes, Refusal.Limit))
        case m: Record.Message => add(key, m.origin, admitValue(key, m.message, caps.valueBytes), caps.originMessageBytes)
        case f: Record.File => add(key, f.id.origin, f.length.length, caps.originRawBytes)
        case _ => ()
      }
    }
  }

  /** A census must pass every committed kind-28 row of the request identity, before filtering by digest,
    * result or session. Otherwise a conflicting/multiply bound request would look like an ordinary ingest. */
  final case class CommittedUpload(id: UUID, owner: String, sourceKey: String, request: UUID, session: UUID,
    digest: String, result: Json)

  def receiptKey(owner: String, sourceKey: String, request: UUID): Key =
    Key(Kind.IngestReceipt, Vector(Part.Text(owner), Part.Text(sourceKey), Part.Id(request)))

  private def result(key: Key, request: UUID, session: UUID, body: Json): IngestReceipt = checked(key, Refusal.InvalidRecord) {
    val receipt = Wire.decode(IngestReceipt.codecJson, body)
    check(key, receipt.requestId == request && receipt.sessionId == session && receipt.revision > 0)
    same(key, body, Wire.encode(IngestReceipt.codecJson, receipt))
    receipt
  }

  def receiptBinding(row: Record.IngestReceipt, session: UUID, body: Json, committed: Vector[CommittedUpload]): Option[UUID] = {
    val key = Manifest.key(row)
    digest(key, row.digest)
    result(key, row.request, session, body)
    check(key, committed.size <= 1, Refusal.Duplicate)
    committed.headOption.map { upload =>
      check(key, (upload.owner, upload.sourceKey, upload.request, upload.session, upload.digest) ==
        ((row.owner, row.sourceKey, row.request, session, row.digest)), Refusal.MissingLink)
      same(key, upload.result, body)
      upload.id
    }
  }

  def receiptRow(row: Record.IngestReceipt, session: UUID, body: Json, committed: Vector[CommittedUpload], maxValueBytes: Long): Row = {
    val key = Manifest.key(row)
    restored(key, row.result, body, maxValueBytes)
    val bound = receiptBinding(row, session, body, committed)
    val native = if (bound.isEmpty) row.digest else ClickHouseUploadRows.receiptDigest(row.digest)
    ReceiptRow.row(native, result(key, row.request, session, body))
  }

  /** Reopen uses the latest intent, so classification must use that binding too. The reverse census separately
    * checks committed uploads that have no matching receipt or are not the intent which reopen would find. */
  def readReceipt(view: ReadView, owner: String, sourceKey: String, request: UUID, session: UUID,
    maxValueBytes: Long): Option[Record.IngestReceipt] = {
    val key = receiptKey(owner, sourceKey, request)
    checked(key, Refusal.InvalidRecord) {
      val source = view.get(ChronicleKinds.Source.name, SourceRow.key(owner, sourceKey))
      check(key, source.exists(SourceRow.source(_) == session), Refusal.MissingLink)
      view.get(ChronicleKinds.Receipt.name, ReceiptRow.key(session, request)).map { held =>
        val (native, receipt) = ReceiptRow.value(held)
        val body = Stored.fields(ChronicleKinds.Receipt, held.body).apply("receipt").getOrElse(refuse(key, Refusal.InvalidRecord))
        check(key, ReceiptRow.row(native, receipt).key == held.key, Refusal.MissingLink)
        val committed = ClickHouseUploadRows.latest(view, owner, sourceKey, request).flatMap { intent =>
          val attempt = ClickHouseUploadRows.required(view, intent.upload)
          check(key, attempt.serial == intent.serial && attempt.owner == owner && attempt.key == sourceKey && attempt.requestId == request &&
            intent.digest == Uploads.declarationDigest(attempt.declaration), Refusal.MissingLink)
          Option.when(attempt.phase == UploadPhase.Committed) {
            val answer = attempt.receipt.getOrElse(refuse(key, Refusal.MissingLink))
            CommittedUpload(attempt.id, attempt.owner, attempt.key, attempt.requestId, attempt.source, intent.digest,
              Wire.encode(IngestReceipt.codecJson, answer))
          }
        }.toVector
        val bare = committed.headOption.fold(native) { upload =>
          check(key, native == ClickHouseUploadRows.receiptDigest(upload.digest), Refusal.MissingLink)
          upload.digest
        }
        val record = new Record.IngestReceipt(owner, sourceKey, request, bare, semantic(key, body, maxValueBytes))
        receiptBinding(record, session, body, committed)
        record
      }
    }
  }
}
