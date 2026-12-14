package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, EpochWriter, MessageChain, ResumableSha256, Uploads, Wire}
import chronicle.api.{IngestReceipt, IngestRequest, Message, UploadOpen, UploadPhase}
import chronicle.storage.transfer.{Manifest, Refusal}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, Row, SnapshotTable, StageNames, StagedRow, StagedValue}

private[clickhouse] object ClickHouseTransferArchiveProducts {
  import ClickHouseTransferArchiveValues.*
  import Stored.*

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

  /** The origin of a native cut, told after its raw encoding is decoded: a Store cut has no root (`home` None); a
    * directory cut names the root of its placement, and a cut of another root or of none is refused. */
  def origin(cut: StoredRevision, home: Option[chronicle.storage.files.RootBinding] = None): ArchiveOrigin = {
    val key = revisionKey(RevisionId(cut.source, cut.revision))
    val (root, state) = checked(key, Refusal.InvalidRecord)(RevRow.rawEncoding(cut.rawState))
    check(key, root == home, Refusal.Placement)
    if (state.isEmpty) ArchiveOrigin.Legacy(RevisionId(cut.source, cut.revision)) else ArchiveOrigin.Epoch(cut.epoch)
  }

  /** The portable revision of a native cut. `state` is the whole resumable raw state of an epoch cut (None for a legacy
    * one): the Store keeps it in the row, a directory rebuilds it from the authenticated bytes at the cut. */
  def portableRevision(address: ClickHouseTransferArchiveOrder.RevisionAddress, revision: StoredRevision, state: Option[Bytes],
      maxValueBytes: Long): Record.Revision = {
    val key = revisionKey(address.id)
    val request = envelope(key, revision.envelope)
    val ds = digest(key, request.digest)
    val prefix = state.map { bytes =>
      check(key, revision.files.size == 1 && revision.files.head.sha256 == ds.hex)
      val sha = checked(key, Refusal.InvalidBytes)(ResumableSha256.resume(bytes.toArray))
      check(key, sha.state.toVector == bytes && sha.length == revision.files.head.bytes && Digest(sha.digest.toVector) == ds, Refusal.InvalidBytes)
      Prefix(revision.messages, revision.records, sha.length, revision.messageBytes, revision.fragments, bytes,
        digest(key, revision.chain), revision.messageTime.map(t => checked(key, Refusal.InvalidRecord)(java.time.Instant.parse(t))))
    }
    new Record.Revision(address.id, revision.binding, address.origin, Some(ds.hex), semantic(key, revision.envelope, maxValueBytes),
      prefix, address.messages, address.files.size)
  }
  def portableFile(address: ClickHouseTransferArchiveOrder.RevisionAddress, revision: StoredRevision, index: Int): Record.RevisionFile = {
    val id = FileId(address.origin, index)
    val key = Key(Kind.RevisionFile, revisionKey(address.id).parts :+ Part.Num(index))
    val f = revision.files(index)
    new Record.RevisionFile(address.id, index, id, f.path, ValueRef(f.bytes, digest(key, f.sha256)))
  }

  /** Pre-reservation native readback charge, separate from the revision's semantic envelope ceiling. */
  def revisionReadBytes(key: Key, row: Row, limits: StorageLimits): Long = {
    check(key, row.kind == ChronicleKinds.Rev.name)
    val bytes = Measure.of(row) - Measure.deletion(row.kind, row.key)
    check(key, bytes <= nativeRowRoom(limits.answerBytes), Refusal.Limit)
    bytes
  }

  /** Independent receiving-side charges, with the current unit's actual control limits and every product header.
    * The seam adds its own intents, consumption and journal costs to these product-only quantities. */
  final case class ProductCharge(versions: Long, bytes: Long, largestRow: Long, inserts: Vector[ClickHouseTransferKindSeam.InsertCost]) {
    def stagedRows: Long = inserts.iterator.map(_.rows.toLong).sum
    def statementBytes: Long = inserts.iterator.map(_.encodedBytes).sum
    def seam(continuationBytes: Int, streamed: Set[ValueField], additionalConsumed: Int): ClickHouseTransferKindSeam.Cost =
      ClickHouseTransferKindSeam.Cost(versions - 1L, bytes - Measure.HeaderBytes, largestRow, stagedRows,
        inserts.iterator.map(_.characters).sum, inserts, continuationBytes, streamed, additionalConsumed)
  }
  def charge(key: Key, control: Iterable[Row], inserts: Iterable[ClickHouseTransferKindSeam.ProductInsert],
    limits: StorageLimits, maxInsertBytes: Long): ProductCharge = {
    control.iterator.filter(_.kind == ChronicleKinds.Rev.name).foreach(revisionReadBytes(key, _, limits))
    val versions = 1L + control.size
    val bytes = Measure.HeaderBytes + control.iterator.map(Measure.of).sum
    val largest = control.iterator.map(RawFiles.maxControlLine).maxOption.getOrElse(0L)
    check(key, versions <= limits.unitRows && bytes <= limits.unitBytes && largest <= limits.rawUnitRowJson &&
      control.forall(Measure.of(_) <= limits.rowBytes), Refusal.Limit)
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
      val references = control.iterator.filter { row =>
        val segment = row.kind == ChronicleKinds.Seg.name && insert.table.named.contains(StageNames.a1(row.kind)) &&
          ChronicleTables.SegmentTables.indexOf(insert.table) >= 0 &&
          row.columns.a1.lift(ChronicleTables.SegmentTables.indexOf(insert.table)).exists(_.nonEmpty)
        val metadata = row.kind == ChronicleKinds.SrcBy.name && insert.table.named.contains(StageNames.s1(row.kind)) && row.columns.s1.nonEmpty
        segment || metadata
      }.map(row => utf8(row.kind + ":" + row.key).size).toVector
      check(key, references.size == 1, Refusal.MissingLink)
      ClickHouseTransferKindSeam.InsertCost(insert.table, insert.namespace, insert.source, insert.rows.size, characters,
        encoded, largestFrame, references.head)
    }.toVector
    ProductCharge(versions, bytes, largest, costs)
  }

  def envelope(key: Key, body: Json): IngestRequest = checked(key, Refusal.InvalidRecord) {
    val snapshot = Wire.decode(IngestRequest.codecJson, body.deepMerge(Json.obj("messages" -> Json.arr(), "files" -> Json.arr())))
    same(key, body, Wire.parse(EpochWriter.envelope(snapshot)))
    snapshot
  }

  final class SegmentCoordinate private[ClickHouseTransferArchiveProducts] (val revision: RevisionId, val origin: ArchiveOrigin,
    val binding: UUID, val epoch: UUID)

  /** Use the native assignment produced by revisionRow, not a second choice of the private epoch. */
  def segmentCoordinate(parent: Record.Revision, assigned: Row): SegmentCoordinate = {
    val key = Manifest.key(parent)
    check(key, assigned.kind == ChronicleKinds.Rev.name && assigned.key == RevRow.key(parent.id.session, parent.id.revision), Refusal.MissingLink)
    val row = checked(key, Refusal.InvalidRecord)(RevRow.value(assigned))
    val c = assigned.columns
    check(key, row.binding == parent.binding && origin(row) == parent.origin &&
      checked(key, Refusal.InvalidRecord)(RevRow.extent(assigned.key, c.s1, c.s2, c.n1)) == row.extent, Refusal.MissingLink)
    new SegmentCoordinate(parent.id, parent.origin, parent.binding, row.epoch)
  }

  def segmentRow(parent: Record.Revision, value: StoredSegment, acknowledged: Vector[ClickHouseTransferKindSeam.Acknowledged],
    owner: String, coordinate: SegmentCoordinate, previous: (Int, Int, Int)): Row = {
    val key = Manifest.key(parent)
    check(key, coordinate.revision == parent.id && coordinate.origin == parent.origin && coordinate.binding == parent.binding && value.epoch == coordinate.epoch, Refusal.MissingLink)
    check(key, value.source == parent.id.session &&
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

  // A raw record advances the origin's frontier even if it supplies zero keys; it can also supply more than one.
  // The historical Payload pair carries eight raw records in one origin and eight keyed rows across its manifest.
  private val RawRecordsPerOrigin = 8
  private val KeyedRecordsPerManifest = 8L

  /** A conservative receiving envelope from the owned probes. The late-seek population is
    * not a full-cut proof: keep the per-origin limit at the separately checked 256-message shape. */
  val measuredPopulation: PopulationCaps = PopulationCaps(40960L, 96L * BlockBytes, 256, RawRecordsPerOrigin,
    BlockBytes.toLong + 1024L, 2L * BlockBytes + 1024L, BlockBytes.toLong + 1024L)
  private val companionRows = Map(Kind.Revision -> 319L, Kind.Origin -> 319L, Kind.RecordKey -> KeyedRecordsPerManifest,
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
          val rawFrontier = Key(Kind.RecordKey, Vector(Part.Archive(r.id), Part.Num(r.recordEnd.toLong), Part.Hash(MessageCut.empty.chain)))
          check(messages, r.messageEnd >= 0 && r.messageEnd <= caps.originMessages, Refusal.Limit)
          check(rawFrontier, r.recordEnd >= 0 && r.recordEnd <= caps.originRecords, Refusal.Limit)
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

  def receiptBinding(row: Record.IngestReceipt, session: UUID, body: Json, committed: Vector[CommittedUpload], maxValueBytes: Long): Option[UUID] = {
    val key = Manifest.key(row)
    digest(key, row.digest)
    canonicalSize(key, body, maxValueBytes)
    check(key, committed.size <= 1, Refusal.Duplicate)
    committed.headOption.foreach(upload => canonicalSize(key, upload.result, maxValueBytes))
    result(key, row.request, session, body)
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
    val bound = receiptBinding(row, session, body, committed, maxValueBytes)
    val native = if (bound.isEmpty) row.digest else ClickHouseUploadRows.receiptDigest(row.digest)
    ReceiptRow.row(native, result(key, row.request, session, body))
  }

  def boundAttempt(view: ReadView, key: Key, upload: UUID, maxValueBytes: Long): (StoredUpload, Json) = {
    val held = boundedRow(view, key, ChronicleKinds.Upload.name, ChronicleKinds.Upload.key(upload),
      Vector("declaration", "receipt"), maxValueBytes).getOrElse(refuse(key, Refusal.MissingLink))
    val fields = Stored.fields(ChronicleKinds.Upload, held.body)
    val declaration = fields.json(ChronicleKinds.Upload, "declaration")
    val receipt = fields.json(ChronicleKinds.Upload, "receipt")
    canonicalSize(key, declaration, maxValueBytes)
    if (!receipt.isNull) canonicalSize(key, receipt, maxValueBytes)
    val attempt = ClickHouseUploadRows.attempt(held, view.stamp)
    same(key, declaration, Wire.encode(UploadOpen.codecJson, attempt.declaration))
    attempt.receipt.foreach(answer => same(key, receipt, Wire.encode(IngestReceipt.codecJson, answer)))
    (attempt, receipt)
  }

  def boundIntent(view: ReadView, key: Key, owner: String, sourceKey: String, request: UUID): Option[ClickHouseUploadRows.Binding] = {
    val intent = ChronicleKinds.Intent
    val prefix = intent.prefix(owner, sourceKey, request)
    val KeyPart.Number(_, digits) = intent.parts.last: @unchecked
    val prefixBytes = utf8(prefix).size
    // Sort by the actual address. Filtering malformed keys before LIMIT would silently pick an older attempt.
    val query = "SELECT length(key) = {prefixBytes:UInt64} + {digits:UInt64} AS address, " +
      "if(address,substring(key,{prefixBytes:UInt64}+1,{digits:UInt64}),'') AS serial, " +
      "if(length(body)=36,body,'') AS id, if(length(s1)=64,s1,'') AS digest " +
      "FROM intents ORDER BY key DESC LIMIT 1"
    import ClickHouseTransferSourcesRead.{physicalGuard, select}
    select(view, key, physicalGuard(prefix), query, List(SnapshotTable("intents", intent.name, prefix)),
      List("prefixBytes" -> Parameter.Whole(prefixBytes.toLong), "digits" -> Parameter.Whole(digits.toLong))) { row =>
      checked(key, Refusal.InvalidRecord) {
        check(key, row.whole("address") == 1L)
        val suffix = row.text("serial")
        val serial = Stored.number(intent, suffix, digits)
        val id = Stored.id(intent, row.text("id"))
        val hash = row.text("digest")
        check(key, intent.key(owner, sourceKey, request, serial) == prefix + suffix &&
          id.toString == row.text("id") && digest(key, hash).hex == hash)
        ClickHouseUploadRows.Binding(serial, hash, id)
      }
    }.headOption
  }

  def readReceipt(view: ReadView, owner: String, sourceKey: String, request: UUID, session: UUID,
    maxValueBytes: Long): Option[Record.IngestReceipt] = readReceiptWithBody(view, owner, sourceKey, request, session, maxValueBytes).map(_._1)

  /** Reopen uses the latest intent. Compare the actual stored JSON, not the projection returned by its decoder. */
  def readReceiptWithBody(view: ReadView, owner: String, sourceKey: String, request: UUID, session: UUID,
    maxValueBytes: Long): Option[(Record.IngestReceipt, Json)] = {
    val key = receiptKey(owner, sourceKey, request)
    checked(key, Refusal.InvalidRecord) {
      val source = boundedRow(view, key, ChronicleKinds.Source.name, SourceRow.key(owner, sourceKey), Vector.empty, maxValueBytes)
      check(key, source.exists(SourceRow.source(_) == session), Refusal.MissingLink)
      boundedRow(view, key, ChronicleKinds.Receipt.name, ReceiptRow.key(session, request), Vector("receipt"), maxValueBytes).map { held =>
        val fields = Stored.fields(ChronicleKinds.Receipt, held.body)
        val native = fields.text(ChronicleKinds.Receipt, "digest")
        val body = fields.json(ChronicleKinds.Receipt, "receipt")
        val value = semantic(key, body, maxValueBytes)
        val committed = boundIntent(view, key, owner, sourceKey, request).flatMap { intent =>
          val (attempt, actual) = boundAttempt(view, key, intent.upload, maxValueBytes)
          check(key, attempt.serial == intent.serial && attempt.owner == owner && attempt.key == sourceKey && attempt.requestId == request &&
            intent.digest == Uploads.declarationDigest(attempt.declaration), Refusal.MissingLink)
          Option.when(attempt.phase == UploadPhase.Committed) {
            CommittedUpload(attempt.id, attempt.owner, attempt.key, attempt.requestId, attempt.source, intent.digest, actual)
          }
        }.toVector
        val bare = committed.headOption.fold(native) { upload =>
          check(key, native == ClickHouseUploadRows.receiptDigest(upload.digest), Refusal.MissingLink)
          upload.digest
        }
        val record = new Record.IngestReceipt(owner, sourceKey, request, bare, value)
        receiptBinding(record, session, body, committed, maxValueBytes)
        record -> body
      }
    }
  }
}
