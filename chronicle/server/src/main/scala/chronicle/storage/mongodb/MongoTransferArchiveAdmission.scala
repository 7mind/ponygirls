package chronicle.storage.mongodb

import chronicle.{StorageFailure, StorageFailureClass, UploadValidation, Wire}
import chronicle.api.{Message, SourceIdentity}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import ponygirls.mongodb.MongoStore

/** Per-record product builders and costs for the eventual importer. These validate but never install or stage
  * anything. The caller must supply independently verified cut evidence and exact revision/file/link coverage. */
private[mongodb] object MongoTransferArchiveAdmission {
  import MongoTransferArchiveNative.*
  final case class Cost(documents: Long, keys: Long, bsonBytes: Long, largest: Long)
  final case class Measured(rows: Vector[Written], cost: Cost)
  final case class CutEvidence(chain: Digest, latest: Option[Instant], prefix: Option[Prefix])

  private def measured(rows: Iterator[Written], meter: Meter, bounds: UnitBounds, content: ContentLimits): Measured = {
    var documents = 0L
    var keys = 0L
    var bytes = 0L
    var largest = 0L
    val result = Vector.newBuilder[Written]
    rows.foreach { row =>
      documents += 1
      keys += row.collection.entries
      bytes = Math.addExact(bytes, row.bytes)
      largest = math.max(largest, row.bytes)
      meter.require(documents <= bounds.documents && keys <= bounds.indexEntries && bytes <= content.unitBytes &&
        largest <= MongoStore.DocumentBytes, Refusal.Limit)
      result += row
    }
    Measured(result.result(), Cost(documents, keys, bytes, largest))
  }
  private def checkSemantic(expected: Value, bytes: Bytes, meter: Meter): Semantic = checked(meter, Refusal.InvalidRecord) {
    meter.require(bytes.size <= meter.limits.valueBytes, Refusal.Limit)
    val json = Wire.parse(Content.decoded(bytes.toArray))
    val restored = semantic(json, meter)
    meter.require(restored.bytes == bytes, Refusal.InvalidBytes)
    meter.require(restored.value == expected, Refusal.InvalidRecord)
    restored
  }

  private def coordinate(origin: ArchiveOrigin, epoch: ContentEpoch, meter: Meter): Unit = {
    meter.require(epoch.base > 0, Refusal.InvalidRecord)
    origin match {
      case ArchiveOrigin.Legacy(id) =>
        meter.require(id.revision > 0, Refusal.InvalidRecord)
        meter.require(id.session == epoch.source && id.revision == epoch.base, Refusal.MissingLink)
      case _: ArchiveOrigin.Epoch => () // The caller has independently resolved the epoch's UUID to this native base.
    }
  }

  /** A source's optional pointer is resolved separately against its own generation, never synthesized from head. */
  def source(record: Record.Source, identity: Option[SourceIdentity], pointer: Option[PublishedGeneration]): StoredSource = {
    val meter = new Meter(key(record), production)
    checked(meter, Refusal.InvalidRecord) {
      meter.require(record.revision > 0 && record.published == pointer.map(_.generation) && pointer.forall(p =>
        p.revision > 0 && p.revision <= record.revision), Refusal.InvalidRecord)
      if (record.tombstone) meter.require(identity.isEmpty && pointer.isEmpty, Refusal.InvalidRecord)
      else meter.require(identity.exists(id => chronicle.Uploads.sourceKey(id) == record.sourceKey), Refusal.InvalidRecord)
      val native = StoredSource(record.session, record.owner, record.sourceKey, record.revision, record.tombstone,
        identity.fold("")(_.producerSessionId), identity.flatMap(_.subagentId), pointer)
      meter.require(ContentRows.size(Sources.document(native)) <= production.valueBytes, Refusal.Limit)
      native
    }
  }

  /** `base` is a validated native allocation, not the portable epoch UUID. Equal epoch IDs must resolve to the
    * same source/base and distinct ones must not share it. A physical file cut supplied here was already hashed. */
  def revision(record: Record.Revision, canonical: Bytes, origin: Record.Origin, base: Int, files: Vector[Record.RevisionFile],
    evidence: CutEvidence, limits: Limits = production): StoredRevision = {
    val meter = new Meter(key(record), limits)
    checked(meter, Refusal.InvalidRecord) {
      meter.require(record.id.revision > 0 && base > 0 && base <= record.id.revision, Refusal.InvalidRecord)
      val supplied = checkSemantic(record.envelope, canonical, meter)
      val (request, encoded, stored) = productEnvelope(supplied.json.noSpaces, supplied, meter)
      meter.require(digest(stored, meter) == record.digest && record.prefix == evidence.prefix && record.messages >= 0, Refusal.InvalidRecord)
      meter.require(origin.id == record.origin && origin.session == record.id.session && origin.messageEnd >= record.messages &&
        files.size == record.files && files.zipWithIndex.forall { (file, index) =>
          file.revision == record.id && file.file == index && file.origin == FileId(record.origin, index)
        }, Refusal.MissingLink)
      val (extendable, identity) = record.origin match {
        case ArchiveOrigin.Legacy(revision) =>
          meter.require(revision == record.id && base == record.id.revision && evidence.prefix.isEmpty &&
            origin.recordEnd == 0 && origin.rawPath.isEmpty && origin.messageEnd == record.messages, Refusal.InvalidRecord)
          false -> None
        case ArchiveOrigin.Epoch(id) =>
          val prefix = evidence.prefix.getOrElse(meter.fail(Refusal.InvalidRecord))
          meter.require(files.size == 1 && origin.rawPath.contains(files.head.path) &&
            files.head.prefix.length == prefix.rawBytes && record.digest.contains(files.head.prefix.sha256.hex) && origin.recordEnd >= prefix.recordCount &&
            prefix.messageCount == record.messages && prefix.messageChain == evidence.chain && prefix.messageTime == evidence.latest, Refusal.InvalidRecord)
          true -> Option.when(base == record.id.revision)(id)
      }
      val native = StoredRevision(record.id.session, record.id.revision, record.binding, base, record.messages,
        files.map(file => StoredFile(file.path, file.prefix.sha256.hex, file.prefix.length)).toList, evidence.chain.bytes,
        extendable, evidence.latest.map(_.toString), Revisions.described(request), encoded, identity)
      meter.require(ContentRows.size(Revisions.document(native)) <= math.min(limits.valueBytes, MongoStore.DocumentBytes), Refusal.Limit)
      native
    }
  }

  def message(record: Record.Message, canonical: Bytes, epoch: ContentEpoch, content: ContentLimits, bounds: UnitBounds,
    limits: Limits = production): Measured = {
    val meter = new Meter(key(record), limits)
    checked(meter, Refusal.InvalidRecord) {
      coordinate(record.origin, epoch, meter)
      meter.require(record.position >= 0 && record.position < Int.MaxValue, Refusal.InvalidRecord)
      val supplied = checkSemantic(record.message, canonical, meter)
      meter.reconstruct(Cut.messageCost(supplied.json))
      val message = Wire.decode(Message.codecJson, supplied.json)
      UploadValidation.message(message)
      val product = Wire.encode(Message.codecJson, message)
      meter.require(message.id == record.id && Cut.messageCost(product) == Cut.messageCost(supplied.json) &&
        semantic(product, meter).bytes == canonical, Refusal.InvalidRecord)
      try measured(UploadCommit.storedMessage(epoch, record.position, message, content), meter, bounds, content)
      catch {
        case e: StorageFailure if e.failureClass == StorageFailureClass.UnitTooLarge => meter.fail(Refusal.Limit)
      }
    }
  }

  def fileBlock(record: Record.FileBlock, epoch: ContentEpoch, end: ValueRef, content: ContentLimits, bounds: UnitBounds): Measured = {
    val meter = new Meter(key(record), production)
    checked(meter, Refusal.InvalidBytes) {
      coordinate(record.file.origin, epoch, meter)
      meter.require(record.file.file >= 0 && record.file.file < Int.MaxValue, Refusal.InvalidRecord)
      meter.require(record.offset >= 0 && record.offset < end.length && end.length < Long.MaxValue && record.offset % BlockBytes == 0 &&
        record.bytes.size.toLong == math.min(BlockBytes.toLong, end.length - record.offset), Refusal.InvalidBytes)
      measured(MongoFilePlacement.Native.writes(epoch, record.file.file, record.offset, record.bytes.toArray, content.rawBytes), meter, bounds, content)
    }
  }

  /** Whole inverse equality, never only equal hashes or counts. `observed` is built from checked product reads. */
  def compare(expected: Record, observed: Record): Unit =
    if (key(expected) != key(observed) || encode(expected) != encode(observed)) refuse(key(expected), Refusal.ManifestMismatch)
}
