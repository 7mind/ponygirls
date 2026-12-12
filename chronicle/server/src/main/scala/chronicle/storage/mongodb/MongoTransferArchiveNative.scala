package chronicle.storage.mongodb

import chronicle.{ArchiveProjection, DomainError, EpochWriter, ResumableSha256, UploadValidation, Wire}
import chronicle.api.Message
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, BsonType}
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}

/** The archive's product reads and admission charges, independent of the order in which the records are paged. */
private[mongodb] object MongoTransferArchiveNative {
  // These are admission ceilings, not increases to the product or the runtime limits.
  final case class Limits(valueBytes: Int, lineBytes: Int, unitBytes: Long, unitRows: Int, planBytes: Long) {
    require(valueBytes > 0 && lineBytes > 0 && unitBytes > 0 && unitRows > 1 && unitRows < Int.MaxValue && planBytes > 0)
  }
  val production: Limits = Limits(8 * BlockBytes, 4 * BlockBytes, 32L * BlockBytes, 4096, 128L * BlockBytes)

  final class Meter(val focus: Key, val limits: Limits) {
    var rows = 0
    var nativeBytes = 0L
    var logicalBytes = 0L
    def fail(code: Refusal): Nothing = refuse(focus, code)
    def require(ok: Boolean, code: Refusal): Unit = if (!ok) fail(code)
    def read(bson: Long): Unit = {
      require(bson > 0 && rows < limits.unitRows && bson <= limits.unitBytes - nativeBytes, Refusal.Limit)
      rows += 1
      nativeBytes += bson
    }
    def rendered(bytes: Long): Unit = {
      require(bytes >= 0 && bytes <= limits.valueBytes && bytes <= limits.unitBytes - logicalBytes, Refusal.Limit)
      logicalBytes += bytes
    }
  }

  def refuse(key: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(key.kind), Some(rangeOf(key)))
  def archiveKey(kind: Kind, id: ArchiveOrigin, tail: Part*): Key = Key(kind, Part.Archive(id) +: tail.toVector)
  def revisionKey(kind: Kind, id: RevisionId, tail: Part*): Key = Key(kind, Vector(Part.Id(id.session), Part.Num(id.revision)) ++ tail)
  def sourceKey(id: UUID): Key = Key(Kind.Source, Vector(Part.Id(id)))
  def guard(unit: ReadUnit, at: ExportWitness.Target, bound: Digest): Unit = {
    if (at.snapshot != bound || at.head.target != at.reservation.target || at.head.target.backend != Backend.MongoDB || unit.head != at.head.generation)
      throw TransferFailure(Refusal.TargetChanged)
    if (at.header.placement != Placement.Store) throw TransferFailure(Refusal.Placement)
  }

  def checked[A](meter: Meter, code: Refusal)(work: => A): A = try work catch {
    case f: TransferFailure if f.range.isEmpty => meter.fail(f.code)
    case f: MongoFailure if f.kind == MongoFailure.Kind.StoredRow => meter.fail(code)
    case _: DomainError => meter.fail(code)
    case _: ArithmeticException => meter.fail(Refusal.Limit)
  }

  /** A point measurement keeps a large envelope/manifest out of the JVM until its containing product row fits. */
  def point(unit: ReadUnit, collection: Collection, id: String, meter: Meter): BsonDocument = {
    val in = collection.in(unit)
    val size = in.aggregate(Seq(Doc("$match" -> Doc("_id" -> Doc.text(id))),
      Doc("$project" -> Doc("_id" -> Doc.int(0), "bytes" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None)
    meter.require(size.size == 1, Refusal.MissingLink)
    val bytes = size.head.getInt32("bytes").getValue.toLong
    meter.require(bytes <= meter.limits.valueBytes, Refusal.Limit)
    meter.read(bytes)
    in.get(id).getOrElse(meter.fail(Refusal.MissingLink))
  }

  def revision(unit: ReadUnit, id: RevisionId, meter: Meter): StoredRevision = checked(meter, Refusal.InvalidRecord) {
    val row = Revisions.revision(point(unit, Revisions.collection, Revisions.key(id.session, id.revision), meter))
    meter.require(row.source == id.session && row.revision == id.revision && row.base > 0 && row.base <= row.revision &&
      row.messages >= 0 && row.chain.size == 32 && row.files.forall(file => file.bytes >= 0 && file.bytes != Long.MaxValue), Refusal.InvalidRecord)
    row
  }

  def source(unit: ReadUnit, id: UUID, meter: Meter): StoredSource = checked(meter, Refusal.InvalidRecord) {
    val row = Sources.source(point(unit, Sources.collection, id.toString, meter))
    meter.require(row.id == id && row.head > 0 && (!row.tombstone ||
      (row.published.isEmpty && row.producer.isEmpty && row.subagent.isEmpty)), Refusal.InvalidRecord)
    row
  }

  def sourceRecord(unit: ReadUnit, row: StoredSource, meter: Meter): Record.Source = checked(meter, Refusal.InvalidRecord) {
    def revisionAt(number: Int): StoredRevision = {
      meter.require(number > 0 && number <= row.head, Refusal.MissingLink)
      revision(unit, RevisionId(row.id, number), meter)
    }
    if (!row.tombstone) {
      val identity = revisionAt(row.head).request.source
      meter.require(chronicle.Uploads.sourceKey(identity) == row.key && identity.producerSessionId == row.producer &&
        identity.subagentId == row.subagent, Refusal.InvalidRecord)
    }
    val published = row.published.map { pointer =>
      val (id, number, coordinates) = pointer match {
        case PublishedGeneration.Flat(id, number) => (id, number, None)
        case PublishedGeneration.Lineage(id, number, lineage, version) => (id, number, Some(lineage -> version))
      }
      revisionAt(number)
      // Hold the generation's own revision, not the current source head or policy-visible projection. The
      // publication family independently closes this generation and its payload; no run/format is invented here.
      val found = GenerationDocs.collection.in(unit).first(Query(Filters.and(Filters.eq("_id", id.toString),
        Filters.`type`(GenerationDocs.HeldField, BsonType.DOCUMENT))).projected(ContentRows.only("source", "revision", "lineage", "version", "retired")))
        .getOrElse(meter.fail(Refusal.MissingLink))
      meter.read(ContentRows.size(found))
      val generation = Stored(GenerationDocs.collection.name, found)
      val version = Option(found.get("version")).filterNot(_.isNull).map(_ => generation.int("version"))
      meter.require(generation.text("source") == row.id.toString && generation.int("revision") == number && !generation.flag("retired") &&
        (coordinates match {
          case None => version.isEmpty
          case Some((lineage, value)) => version.contains(value) && generation.text("lineage") == lineage.toString
        }), Refusal.MissingLink)
      id
    }
    Record.Source(row.id, row.owner, row.key, row.head, published, row.tombstone)
  }

  final case class Semantic(json: Json, bytes: Bytes) {
    def value: Value = if (bytes.size <= BlockBytes) Value.SemanticJson(json)
      else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes)))
  }
  /** Canonical numbers are rendered in plain decimal. Bound that expansion before the frozen renderer can
    * materialize it, even for an envelope read from older data. The product's normal writer uses fixed integers. */
  def semantic(json: Json, lexicalBytes: Long, meter: Meter): Semantic = {
    var room = lexicalBytes
    def numbers(value: Json, depth: Int): Unit = {
      meter.require(depth <= 128, Refusal.Limit)
      value.asNumber.foreach { number =>
        val decimal = number.toBigDecimal.getOrElse(meter.fail(Refusal.InvalidRecord)).bigDecimal
        val possible = decimal.precision().toLong + math.abs(decimal.scale().toLong) + 3L
        room = Math.addExact(room, math.max(0L, possible - number.toString.length))
        meter.require(room <= meter.limits.valueBytes, Refusal.Limit)
      }
      value.asObject.foreach(_.values.foreach(numbers(_, depth + 1)))
      value.asArray.foreach(_.foreach(numbers(_, depth + 1)))
    }
    numbers(json, 0)
    meter.rendered(room)
    val bytes = canonicalJson(json)
    meter.require(bytes.size <= room, Refusal.InvalidRecord)
    Semantic(json, bytes)
  }
  def envelope(row: StoredRevision, meter: Meter): Semantic = checked(meter, Refusal.InvalidRecord) {
    row.request // Require the saved object to be usable by the product codec, not merely parseable JSON.
    semantic(Wire.parse(row.envelope), row.envelope.getBytes(UTF_8).length.toLong, meter)
  }
  def digest(of: Semantic, meter: Meter): Option[String] = of.json.asObject.flatMap(_.apply("digest")) match {
    case None => None
    case Some(value) => if (value.isNull) None else Some(value.asString.getOrElse(meter.fail(Refusal.InvalidRecord)))
  }

  def messageSizes(unit: ReadUnit, extent: RevisionExtent, first: Int, until: Int, meter: Meter): Vector[SizedMessage] =
    checked(meter, Refusal.InvalidDensity) {
      val sizes = Content.sizes(unit, extent, first, until, None)
      sizes.foreach { size =>
        meter.read(128) // fixed numeric projection and the fixed-width primary key
        meter.require(size.size >= 0 && size.size <= size.cost && size.cost > 0 && size.step > 0, Refusal.InvalidRecord)
      }
      sizes
    }
  def messages(unit: ReadUnit, extent: RevisionExtent, sizes: Vector[SizedMessage], meter: Meter): Vector[Message] =
    checked(meter, Refusal.InvalidRecord) {
      sizes.foreach(size => meter.rendered(size.cost))
      Content.archiveValues(unit, extent, sizes, meter.read)
    }
  def messageValue(message: Message, size: SizedMessage, meter: Meter): Semantic = checked(meter, Refusal.InvalidRecord) {
    val value = Wire.encode(Message.codecJson, message)
    // The product's checked message reply already charged this JSON plus its frame before materialization.
    val canonical = canonicalJson(value)
    meter.require(canonical.size <= size.cost, Refusal.InvalidRecord)
    Semantic(value, canonical)
  }
  def measures(message: Message, size: SizedMessage): (Long, Long, Option[Instant]) = {
    val bytes = Wire.encode(Message.codecJson, message).noSpaces.getBytes(UTF_8).length.toLong
    val fragments = (size.size + EpochWriter.fragmentTextBytes - 1) / EpochWriter.fragmentTextBytes
    (bytes, fragments, ArchiveProjection.parsedTime(message.timestamp))
  }

  def raw(unit: ReadUnit, epoch: ContentEpoch, file: Int, end: Long, from: Long, length: Int, meter: Meter): Array[Byte] =
    checked(meter, Refusal.InvalidBytes) {
      meter.require(from >= 0 && from <= end && length >= 0 && length <= end - from, Refusal.InvalidBytes)
      meter.require(length <= meter.limits.valueBytes && length <= meter.limits.unitBytes - meter.logicalBytes, Refusal.Limit)
      meter.logicalBytes += length
      val out = new Array[Byte](length)
      var position = 0
      val remaining = meter.limits.unitRows - meter.rows
      MongoFileBytes.archive.readLimited(unit, MongoFileBytes.raw(epoch, file), from, from + length, remaining + 1)(meter.read) { (block, start, size) =>
        System.arraycopy(block, start, out, position, size)
        position += size
      }
      meter.require(position == length, Refusal.InvalidBytes)
      out
    }

  def initRaw: Bytes = ResumableSha256().state.toVector
  /** Keep compression words and length, never the literal pending bytes of a raw window. */
  def compact(raw: ResumableSha256): Bytes = raw.state.take(initRaw.size).toVector
  def rawState(unit: ReadUnit, epoch: ContentEpoch, file: Int, end: Long, length: Long, state: Bytes, meter: Meter): ResumableSha256 = {
    val pending = (length & 63).toInt
    checked(meter, Refusal.InvalidBytes) {
      ResumableSha256.resume((state ++ raw(unit, epoch, file, end, length - pending, pending, meter)).toArray)
    }
  }

  /** Parse each nonempty record on a complete LF-delimited window, leaving CR/CRLF handling to the product rule. */
  def rawRecords(bytes: Array[Byte], take: Int, first: Int, meter: Meter)(seen: (Int, List[String]) => Unit): Int =
    rawLines(bytes, take, first, meter)((_, _, _, _, _) => ())(seen)

  def rawLines(bytes: Array[Byte], take: Int, first: Int, meter: Meter)(lineDone: (Int, Int, Int, Int, Int) => Unit)
    (seen: (Int, List[String]) => Unit): Int = checked(meter, Refusal.InvalidBytes) {
    var index = first
    var from = 0
    var at = 0
    while (at < take) {
      if (bytes(at) == '\n'.toByte || at + 1 == take) {
        val n = at + 1 - from
        meter.require(n <= meter.limits.lineBytes, Refusal.Limit)
        val line = Content.decoded(java.util.Arrays.copyOfRange(bytes, from, at + 1))
        val firstInLine = index
        var keys = 0
        UploadValidation.recordLines(line).foreach { record =>
          val json = io.circe.parser.parse(record).fold(_ => meter.fail(Refusal.InvalidBytes), identity)
          val ids = UploadValidation.parentKeys(List("id", "uuid").flatMap(field => json.hcursor.get[String](field).toOption).distinct)
          keys = Math.addExact(keys, ids.size)
          seen(index, ids)
          index = Math.incrementExact(index)
        }
        lineDone(from, at + 1, firstInLine, index, keys)
        from = at + 1
      }
      at += 1
    }
    index
  }
}
