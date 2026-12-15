package chronicle.storage.mongodb

import _root_.baboon.runtime.shared.BaboonJsonCodec
import chronicle.{DomainError, EpochWriter, JsonUtf8Size, MessageChain, ResumableSha256, Uploads, Wire}
import chronicle.api.{IngestReceipt, UploadOpen, UploadPhase}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.{Doc, MongoStore}

/** Checked product builders; no native reservations, staging, or import registration. */
private[mongodb] object MongoTransferArchiveReceiptsAdmission {
  import MongoTransferArchiveNative.{Limits, Meter, Semantic, checked, production, refuse, semantic}
  import UploadRows.{MessageMeasures, PartEnds, Retained, TerminalPart, hexDigest}

  val MaxMarkers = 10240
  private val MaxNumberSpelling = 4096
  val PlanBytes = 64L * BlockBytes
  private val SourceSlotBytes = 256L
  private val MaxDepth = 128
  private val NanosPerMicro = 1000
  private val ShaBlockBytes = 64
  val limits: Limits = production

  final case class Values(declaration: Json, receipt: Option[Json])
  final case class Binding(owner: String, key: String, digest: String, result: IngestReceipt)
  final case class Cut(owner: String, key: String, id: RevisionId, epoch: UUID, path: String, digest: String, prefix: Prefix) {
    def measures: UploadBase = UploadBase(prefix.messageCount, prefix.rawBytes, prefix.recordCount, prefix.messageBytes, prefix.fragmentCount)
  }
  final case class Related(base: Option[Cut], committed: Option[Cut], ingest: Option[Binding])
  final case class Cost(documents: Long, indexEntries: Long, bsonBytes: Long, largestDocument: Long)

  /** The form in which a terminal upload's raw frontier is offered. A Store reservation offers the WHOLE state (the chaining words, the
    * length and the pending literal bytes). A directory archive's manifest carries it COMPACT (the chaining words and the length: the
    * pending bytes lie in the files); `revision` is then the whole state of the committed revision (or of the unchanged base) that the
    * archive proof proved against the directory bytes, and the frontier must be its compact part. A frontier that ends on a block boundary
    * is its own whole state; any other without a revision has lost its tail and is refused. */
  enum Frontier { case Whole; case Compact(revision: Option[Bytes]) }
  /** The revision whose whole state continues this upload's frontier: the committed one, or else the base where nothing was appended. */
  def continuing(record: Record.TerminalUpload, open: UploadOpen): Option[Int] =
    if (record.terminal == Terminal.Committed) Some(open.expectedRevision + 1)
    else Option.when(record.append && record.base.rawBytes == record.end.rawBytes)(open.expectedRevision)

  private def need(ok: Boolean, at: Key, code: Refusal = Refusal.InvalidRecord): Unit = if (!ok) refuse(at, code)
  private def instant(value: Instant, at: Key): Unit = {
    need(value.getNano % NanosPerMicro == 0, at)
    try Doc.micros(value) catch { case _: ArithmeticException => refuse(at, Refusal.Limit) }
  }

  /** A long numeric spelling can have a tiny canonical form. Refuse before the canonical sizer builds a BigDecimal. */
  def render(json: Json, meter: Meter): Semantic = {
    def check(value: Json, depth: Int): Unit = {
      meter.require(depth <= MaxDepth, Refusal.Limit)
      value.asNumber.foreach(n => meter.require(n.toString.length <= MaxNumberSpelling, Refusal.Limit))
      value.asArray.foreach(_.foreach(check(_, depth + 1)))
      value.asObject.foreach(_.values.foreach(check(_, depth + 1)))
    }
    check(json, 0)
    semantic(json, meter)
  }
  def decode[A](codec: BaboonJsonCodec[A], json: Json, meter: Meter): (A, Semantic) = {
    val supplied = render(json, meter)
    val decoded = codec.decode(Wire.ctx, json).fold(_ => meter.fail(Refusal.InvalidRecord), identity)
    val native = render(Wire.encode(codec, decoded), meter)
    meter.require(supplied.bytes == native.bytes, Refusal.InvalidRecord)
    decoded -> native
  }
  private def expectedBytes(expected: Value, meter: Meter): Option[Bytes] = expected match {
    case Value.SemanticJson(json) =>
      val inline = render(json, meter).bytes
      meter.require(inline.size <= BlockBytes, Refusal.Limit)
      Some(inline)
    case Value.Blocked(ValueForm.SemanticJson, ref) =>
      meter.require(ref.length > BlockBytes, Refusal.InvalidRecord)
      meter.require(ref.length <= meter.limits.valueBytes, Refusal.Limit)
      None
    case _ => meter.fail(Refusal.InvalidRecord)
  }
  private def coordinatesCharge(r: Record.TerminalUpload, meter: Meter): Unit =
    // These scalars occur outside the semantic fields; do not let an unbounded spelling reach the BSON encoder.
    meter.reconstruct(JsonUtf8Size.string(r.owner) + r.failure.fold(0L)(JsonUtf8Size.string))

  /** Call before resolving a block or allocating its concatenated bytes. */
  def charge(record: Record): Unit = {
    val meter = new Meter(key(record), limits)
    record match {
      case r: Record.TerminalUpload => coordinatesCharge(r, meter)
      case _ => ()
    }
    values(record).foreach((_, v) => expectedBytes(v, meter))
  }
  def chargeSource(at: Key, owner: String, key: String, already: Long, cap: Long): Long = {
    val size = SourceSlotBytes + 2L * (owner.length.toLong + key.length.toLong)
    need(size <= cap - already, at, Refusal.Limit)
    already + size
  }
  /** The source's kind-27 order groups the emitting sources already. Preflight charges the same
    * metadata that native discovery will keep, without building any destination locators. */
  def chargePlan(ordered: Iterator[Record.IngestReceipt], cap: Long): Long = {
    require(cap > 0L && cap <= PlanBytes)
    var previous = Option.empty[Key]
    var charged = 0L
    ordered.foreach { r =>
      val at = key(r)
      need(previous.forall(keyOrder.lt(_, at)), at)
      if (!previous.exists(_.parts.take(2) == at.parts.take(2))) charged = chargeSource(at, r.owner, r.sourceKey, charged, cap)
      previous = Some(at)
    }
    charged
  }
  private def value[A](expected: Value, resolved: Json, codec: BaboonJsonCodec[A], meter: Meter): A = {
    val inline = expectedBytes(expected, meter)
    val (product, canonical) = decode(codec, resolved, meter)
    meter.require(inline.fold(canonical.value == expected)(_ == canonical.bytes), Refusal.InvalidBytes)
    product
  }

  def binding(owner: String, key: String, found: StoredReceipt): Binding =
    Binding(owner, key, MongoUploads.bareUploadDigest(found.digest).getOrElse(found.digest), found.receipt)

  /** An ordinary failed, expired or aborted attempt never supplies evidence for the digest conversion. */
  def receipt(record: Record.IngestReceipt, resolved: Json, source: StoredSource, committed: Option[MongoUpload]): StoredReceipt = {
    val at = key(record)
    val result = value(record.result, resolved, IngestReceipt.codecJson, new Meter(at, limits))
    need(hexDigest(record.digest) && result.requestId == record.request && result.sessionId == source.id &&
      source.key == record.sourceKey && source.owner == record.owner && result.revision > 0 && result.revision <= source.head, at, Refusal.MissingLink)
    val bare = Binding(record.owner, record.sourceKey, record.digest, result)
    committed.foreach(a => need(exactCommit(a, bare), at, Refusal.MissingLink))
    StoredReceipt(if (committed.nonEmpty) MongoUploads.receiptDigest(record.digest) else record.digest, result)
  }
  def exactCommit(a: MongoUpload, b: Binding): Boolean = a.phase == UploadPhase.Committed && a.owner == b.owner && a.key == b.key &&
    a.requestId == b.result.requestId && a.source == b.result.sessionId && a.receipt.contains(b.result) &&
    a.digest == MongoUploads.receiptDigest(b.digest) && Uploads.declarationDigest(a.declaration) == b.digest

  /** The caller traverses the actual intent prefix by serial, not UUID. This proves that a single latest lookup
    * cannot confuse an old commit with a later abandoned attempt or a duplicate commit. */
  final case class Intent(owner: String, key: String, request: UUID, serial: Int, digest: String, committed: Boolean)
  def intent(record: Record.TerminalUpload): Intent = Intent(record.owner, record.sourceKey, record.request, record.attempt,
    record.declarationDigest, record.terminal == Terminal.Committed)
  def intentOrder(previous: Intent, record: Record.TerminalUpload): Unit = intentOrder(previous, intent(record), key(record))
  def intentOrder(previous: Intent, next: Intent, at: Key): Unit = {
    need(previous.owner == next.owner && previous.key == next.key && previous.request == next.request, at, Refusal.MissingLink)
    need(previous.serial < next.serial, at, Refusal.Duplicate)
    need(!previous.committed && previous.digest == next.digest, at)
  }

  private def coordinates(record: Record.TerminalUpload, open: UploadOpen, at: Key): Unit = {
    val b = record.base
    val e = record.end
    need(open.expectedRevision >= 0 && open.messageCount >= 0 && open.rawBytes >= 0 && hexDigest(open.digest) && hexDigest(open.messageChain), at)
    need(record.append == open.base.nonEmpty, at)
    open.base match {
      case None => need(b == UploadBase(0, 0L, 0, 0L, 0L), at)
      case Some(declared) => need(open.expectedRevision > 0 && b.messageCount == declared.messageCount && b.rawBytes == declared.rawBytes &&
        b.messageCount <= open.messageCount && b.rawBytes <= open.rawBytes && hexDigest(declared.digest) && hexDigest(declared.messageChain), at)
    }
    need(b.rawBytes >= 0L && b.messageCount >= 0 && b.recordCount >= 0 && b.messageBytes >= 0L && b.fragmentCount >= 0L &&
      b.rawBytes <= e.rawBytes && b.messageCount <= e.messageCount && b.recordCount <= e.recordCount &&
      b.messageBytes <= e.messageBytes && b.fragmentCount <= e.fragmentCount, at)
    need((b.rawBytes != 0L || b.recordCount == 0) && (e.rawBytes != 0L || e.recordCount == 0), at)
    need((b.messageCount != 0 || (b.messageBytes == 0L && b.fragmentCount == 0L)) &&
      (e.messageCount != 0 || (e.messageBytes == 0L && e.fragmentCount == 0L)), at)
    need(b.rawBytes != e.rawBytes || b.recordCount == e.recordCount, at)
    need(b.messageCount != e.messageCount || (b.messageBytes == e.messageBytes && b.fragmentCount == e.fragmentCount), at)
    need(record.parts != 0 || (b.rawBytes == e.rawBytes && b.messageCount == e.messageCount), at)
    need((b.messageCount == e.messageCount) == (record.maxRecordIndex == -1), at)
    need(e.messageCount != 0 || (e.messageTime.isEmpty && e.messageChain.bytes == MessageChain.initial.toVector), at)
  }
  private def cut(record: Record.TerminalUpload, open: UploadOpen, actual: Cut, number: Int, digest: String, at: Key): Unit =
    need(actual.owner == record.owner && actual.key == record.sourceKey && actual.id == RevisionId(record.session, number) &&
      actual.epoch == record.epoch && actual.path == open.rawPath && actual.digest == digest, at, Refusal.MissingLink)

  def terminal(record: Record.TerminalUpload, supplied: Values, related: Related): MongoUpload = terminal(record, supplied, related, Frontier.Whole)
  def terminal(record: Record.TerminalUpload, supplied: Values, related: Related, frontier: Frontier): MongoUpload = {
    val at = key(record)
    val meter = new Meter(at, limits)
    checked(meter, Refusal.InvalidRecord) {
      need(record.attempt > 0 && record.parts >= 0 && record.maxRecordIndex >= -1, at)
      coordinatesCharge(record, meter)
      val open = value(record.declaration, supplied.declaration, UploadOpen.codecJson, meter)
      need(open.requestId == record.request && Uploads.sourceKey(open.source) == record.sourceKey &&
        open == Uploads.stored(open) && Uploads.declarationDigest(open) == record.declarationDigest, at)
      coordinates(record, open, at)
      instant(record.expiresAt, at); instant(record.terminalAt, at)
      val b = record.base
      val emptySha = ResumableSha256().state
      val e = frontier match {
        case Frontier.Whole => record.end
        case Frontier.Compact(revision) =>
          // The stored terminal holds the whole state; the comparison with the offered frontier is the proof, never a trust.
          need(record.end.rawState.size == emptySha.length, at, Refusal.InvalidBytes)
          val whole = revision.getOrElse(record.end.rawState)
          need(whole.size == emptySha.length + (record.end.rawBytes % ShaBlockBytes).toInt && whole.startsWith(record.end.rawState), at, Refusal.InvalidBytes)
          record.end.copy(rawState = whole)
      }
      need(e.rawState.size == emptySha.length + (e.rawBytes % ShaBlockBytes).toInt, at, Refusal.InvalidBytes)
      val sha = try ResumableSha256.resume(e.rawState.toArray) catch { case _: DomainError => refuse(at, Refusal.InvalidBytes) }
      need(sha.length == e.rawBytes && (e.rawBytes != 0 || e.rawState == emptySha.toVector), at, Refusal.InvalidBytes)
      // An unchanged frontier is still bound by the declaration when the base revision has been purged.
      lazy val rawDigest = EpochWriter.hex(sha.digest)
      open.base.foreach { declared =>
        if (b.rawBytes == e.rawBytes) need(rawDigest == declared.digest, at, Refusal.InvalidBytes)
        if (b.messageCount == e.messageCount) need(e.messageChain.hex == declared.messageChain, at)
      }
      val committed = record.terminal == Terminal.Committed
      need(committed == record.receipt.nonEmpty && committed == supplied.receipt.nonEmpty, at)
      need(record.terminal != Terminal.Expired || !record.terminalAt.isBefore(record.expiresAt), at)
      val result = record.receipt.zip(supplied.receipt).map((field, json) => value(field, json, IngestReceipt.codecJson, meter))
      val phase = record.terminal match {
        case Terminal.Committed => UploadPhase.Committed
        case Terminal.Aborted => UploadPhase.Aborted
        case Terminal.Failed => UploadPhase.Failed
        case Terminal.Expired => UploadPhase.Expired
      }
      result.foreach { r =>
        need(open.expectedRevision < Int.MaxValue && r.revision == open.expectedRevision + 1 && r.requestId == record.request && r.sessionId == record.session &&
          related.ingest.contains(Binding(record.owner, record.sourceKey, record.declarationDigest, r)), at, Refusal.MissingLink)
        need(e.rawBytes == open.rawBytes && e.messageCount == open.messageCount && rawDigest == open.digest &&
          e.messageChain.hex == open.messageChain && record.maxRecordIndex < e.recordCount && record.failure.isEmpty, at)
      }
      related.base.foreach { actual =>
        val declared = open.base.getOrElse(refuse(at, Refusal.InvalidRecord))
        cut(record, open, actual, open.expectedRevision, declared.digest, at)
        need(actual.measures == b && actual.prefix.messageChain.hex == declared.messageChain, at)
        if (b.rawBytes == e.rawBytes) need(actual.prefix.rawState == e.rawState, at, Refusal.InvalidBytes)
        if (b.messageCount == e.messageCount) need(actual.prefix.messageChain == e.messageChain && actual.prefix.messageTime == e.messageTime, at)
      }
      related.committed.foreach { actual =>
        val r = result.getOrElse(refuse(at, Refusal.InvalidRecord))
        cut(record, open, actual, r.revision, open.digest, at)
        need(actual.prefix == e, at, Refusal.InvalidBytes)
      }
      val remainder = (record.expiresAt.getNano / NanosPerMicro) % UploadRows.MicrosPerMillis
      val retained = Retained(record.epoch, Option.when(remainder != 0)(remainder),
        Option.when(b.rawBytes > 0L && b.rawBytes != e.rawBytes)(b.recordCount),
        Option.when(b.messageCount > 0 && b.messageCount != e.messageCount)(MessageMeasures(b.messageBytes, b.fragmentCount)),
        Option.when(e.messageCount > 0)(MessageMeasures(e.messageBytes, e.fragmentCount)))
      val a = MongoUpload(record.upload, record.owner, record.sourceKey, record.session, record.attempt, open, MongoUploads.receiptDigest(record.declarationDigest),
        phase, record.parts, Math.subtractExact(e.messageCount, b.messageCount), Math.subtractExact(e.rawBytes, b.rawBytes), e.recordCount.toLong,
        if (e.rawBytes == 0L) Array.emptyByteArray else e.rawState.toArray, e.messageChain.bytes.toArray, record.maxRecordIndex, None, e.messageTime,
        record.expiresAt, Some(record.terminalAt), result, record.failure, cleaned = true, Instant.EPOCH, None, None, Some(retained))
      // Both writes and costing use the same checked product codec.
      val row = UploadRows.terminalDocument(a)
      need(bsonSize(row) <= limits.valueBytes, at, Refusal.Limit)
      a
    }
  }

  def marker(parent: MongoUpload, record: Record.UploadPart): TerminalPart = {
    val at = key(record)
    need(record.upload == parent.id, at, Refusal.MissingLink)
    val marker = TerminalPart(record.position, record.sha256, PartEnds(record.messageEnd, record.rawEnd, record.recordEnd))
    checked(new Meter(at, limits), Refusal.InvalidRecord)(UploadRows.terminalPartDocument(parent, marker))
    marker
  }
  /** Adjacent survivors must be monotone; neither omissions nor ordinal gaps authorize synthesis. */
  def markers(parent: MongoUpload, ordered: Iterator[Record.UploadPart]): Unit = {
    var observed = 0
    var previous = Option.empty[TerminalPart]
    ordered.foreach { record =>
      val at = key(record)
      observed += 1
      need(observed <= MaxMarkers, at, Refusal.Limit)
      val next = marker(parent, record)
      need(previous.forall(p => p.ordinal < next.ordinal && p.end.precedes(next.end)), at)
      previous = Some(next)
    }
  }

  def bsonSize(row: BsonDocument): Long = new RawBsonDocument(row, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
  def cost(record: Record, collection: Collection, row: BsonDocument, unit: UnitBounds, content: ContentLimits): Cost = {
    val at = key(record)
    val bytes = bsonSize(row)
    need(bytes <= math.min(limits.valueBytes, MongoStore.DocumentBytes), at, Refusal.Limit)
    need(1 <= unit.documents && collection.entries <= unit.indexEntries && bytes <= content.unitBytes, at, Refusal.Limit)
    Cost(1L, collection.entries, bytes, bytes)
  }
}
