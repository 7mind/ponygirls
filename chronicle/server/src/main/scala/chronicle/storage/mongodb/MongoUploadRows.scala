package chronicle.storage.mongodb

import chronicle.{DomainError, UploadAttempt, Uploads, Wire}
import chronicle.api.{IngestReceipt, UploadOpen, UploadPhase}
import com.mongodb.client.model.{Aggregates, Filters}
import java.time.{Duration, Instant}
import java.util.UUID
import org.bson.{BsonDateTime, BsonDocument}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored, WriteUnit}
import scala.jdk.CollectionConverters.*

private[mongodb] final case class MongoUpload(id: UUID, owner: String, key: String, source: UUID, attempt: Int, declaration: UploadOpen, digest: String,
  phase: UploadPhase, parts: Int, messages: Int, rawBytes: Long, recordEnd: Long, rawState: Array[Byte], chain: Array[Byte], maxRecordIndex: Int,
  lastPart: Option[String], last: Option[Instant], expires: Instant, ended: Option[Instant], receipt: Option[IngestReceipt], failure: Option[String], cleaned: Boolean,
  observed: Instant, writer: Option[UUID], partWriter: Option[UUID]) extends UploadAttempt {
  def requestId: UUID = declaration.requestId
  def messageEnd: Int = declaration.base.fold(0)(_.messageCount) + messages
  def rawEnd: Long = declaration.base.fold(0L)(_.rawBytes) + rawBytes
  def live(now: Instant): Boolean = phase == UploadPhase.Open && expires.isAfter(now)
  def expiresIn: Int = math.min(Int.MaxValue.toLong, math.max(0L, (Duration.between(observed, expires).toMillis + 999L) / 1000L)).toInt
  def end(now: Instant, phase: UploadPhase, failure: Option[String]): MongoUpload = copy(phase = phase, ended = Some(now), failure = failure, rawState = Array.emptyByteArray)
}

private[mongodb] object UploadRows {
  private val Open = UploadPhase.Open.toString
  private val ByIntent = Index("intent", Doc("owner" -> Doc.int(1), "key" -> Doc.int(1), "request" -> Doc.int(1), "attempt" -> Doc.int(-1)), unique = true)
  private val ByOwner = Index("owner_lease", Doc("owner" -> Doc.int(1), "phase" -> Doc.int(1), "expires" -> Doc.int(1)), unique = false)
  private val BySource = Index("source_phase", Doc("owner" -> Doc.int(1), "key" -> Doc.int(1), "phase" -> Doc.int(1)), unique = false)
  /** What the purge asks of a source's key: an attempt that is not cleaned. One entry examined whatever the cleaned
    * history of the key holds. */
  private val ByCleaned = Index("uncleaned", Doc("owner" -> Doc.int(1), "key" -> Doc.int(1), "cleaned" -> Doc.int(1)), unique = false)
  val attempts = Collection("ch_uploads", Vector(ByIntent, ByOwner, BySource, ByCleaned))
  /** What a write of an attempt costs in index entries where it changes the key of some of its indexes: the entries of a
    * document, and one more for each such index, as the storage counts a changed key (`JobDocs.changeEntries`: the old
    * and the new value). Marking an attempt cleaned changes the key of `uncleaned`; ending it changes that of `source_phase`
    * and of `owner_lease`, which both hold its phase. */
  val CleanedWrite: Long = attempts.entries + 1L
  val EndedWrite: Long = attempts.entries + 2L
  val parts = Collection("ch_upload_parts", Vector.empty)
  val bytes = new MongoFileBytes(Collection("ch_upload_bytes", Vector.empty))
  private val NamedMessage = Index("message", Doc("upload" -> Doc.int(1), "message" -> Doc.int(1), "ordinal" -> Doc.int(1)), unique = false)
  val messageIds = Collection("ch_upload_message_ids", Vector(NamedMessage))
  val collections: Vector[Collection] = Vector(attempts, parts, bytes.collection, messageIds)
  val LookupIds = 512
  // UploadValidation bounds the ID of a message, unlike its parent reference or a raw record's ID.
  val MessageIdChars = 256
  /** The most bytes of a document of `ch_upload_parts` and of `ch_upload_message_ids`: a message's id is of at most 256
    * UTF-16 units, so at most 768 bytes, and the document holds it twice, with two UUIDs and a part's key. */
  val NameBytes = 4096L
  val Page = 128
  val OwnerNotFound = DomainError("not-found", "upload not found")
  def owner(unit: ReadUnit, id: String): Unit =
    chronicle.Check(Users.get(unit, id).exists(_.enabled), "unauthorized", "owner disabled")
  def encode(a: MongoUpload): BsonDocument = Doc("_id" -> Doc.text(a.id.toString), "owner" -> Doc.text(a.owner), "key" -> Doc.text(a.key),
    "source" -> Doc.text(a.source.toString), "request" -> Doc.text(a.requestId.toString), "attempt" -> Doc.int(a.attempt),
    "declaration" -> Doc.text(Wire.encode(UploadOpen.codecJson, a.declaration).noSpaces), "digest" -> Doc.text(a.digest), "phase" -> Doc.text(a.phase.toString),
    "parts" -> Doc.int(a.parts), "messages" -> Doc.int(a.messages), "raw" -> Doc.long(a.rawBytes), "records" -> Doc.long(a.recordEnd),
    "sha" -> Doc.bytes(a.rawState), "chain" -> Doc.bytes(a.chain), "maxIndex" -> Doc.int(a.maxRecordIndex), "lastPart" -> Doc.optional(a.lastPart)(Doc.text),
    "last" -> Doc.optional(a.last)(at => Doc.text(at.toString)), "expires" -> new BsonDateTime(a.expires.toEpochMilli), "ended" -> Doc.optional(a.ended)(Doc.instant),
    "receipt" -> Doc.optional(a.receipt)(receipt => Doc.text(Wire.encode(IngestReceipt.codecJson, receipt).noSpaces)),
    "failure" -> Doc.optional(a.failure)(Doc.text), "cleaned" -> Doc.flag(a.cleaned), "writer" -> Doc.optional(a.writer)(id => Doc.text(id.toString)), "partWriter" -> Doc.optional(a.partWriter)(id => Doc.text(id.toString)))
  private def decode(row: BsonDocument, now: Instant): MongoUpload = {
    val a = Stored(attempts.name, row)
    def uuid(field: String, value: String): UUID = ContentRows.uuid(attempts, field, value)
    MongoUpload(uuid("_id", a.id), a.text("owner"), a.text("key"), uuid("source", a.text("source")), a.int("attempt"),
      Wire.decode(UploadOpen.codecJson, Wire.parse(a.text("declaration"))), a.text("digest"), UploadPhase.parse(a.text("phase")).getOrElse(ContentRows.broken(attempts, "phase")),
      a.int("parts"), a.int("messages"), a.long("raw"), a.long("records"), a.bytes("sha"), a.bytes("chain"), a.int("maxIndex"), a.textOption("lastPart"),
      a.textOption("last").map(Instant.parse), Instant.ofEpochMilli(row.getDateTime("expires").getValue), a.longOption("ended").map(Doc.ofMicros),
      a.textOption("receipt").map(receipt => Wire.decode(IngestReceipt.codecJson, Wire.parse(receipt))), a.textOption("failure"), a.flag("cleaned"), now, a.textOption("writer").map(uuid("writer", _)), a.textOption("partWriter").map(uuid("partWriter", _)))
  }
  def get(unit: ReadUnit, id: UUID): Option[MongoUpload] = attempts.in(unit).get(id.toString).map(decode(_, unit.now))
  def put(unit: WriteUnit, a: MongoUpload): Unit = attempts.in(unit).put(encode(a))
  def expire(unit: WriteUnit, a: MongoUpload): MongoUpload =
    if (a.phase != UploadPhase.Open || a.live(unit.now)) a
    else { val ended = a.end(unit.now, UploadPhase.Expired, None); put(unit, ended); ended }
  def open(unit: ReadUnit, owner: String, key: String): Option[MongoUpload] =
    attempts.in(unit).first(Query(Filters.and(Filters.eq("owner", owner), Filters.eq("key", key), Filters.eq("phase", Open))).hinted(BySource.keys))
      .map(decode(_, unit.now))
  /** An attempt of the source's key whose staging may remain: one that is not cleaned. */
  def uncleaned(unit: ReadUnit, owner: String, key: String): Option[MongoUpload] =
    attempts.in(unit).first(Query(Filters.and(Filters.eq("owner", owner), Filters.eq("key", key), Filters.eq("cleaned", false))).hinted(ByCleaned.keys))
      .map(decode(_, unit.now))
  def latest(unit: ReadUnit, owner: String, key: String, request: UUID): Option[MongoUpload] =
    attempts.in(unit).first(Query(Filters.and(Filters.eq("owner", owner), Filters.eq("key", key), Filters.eq("request", request.toString)))
      .hinted(ByIntent.keys).sorted(Doc("attempt" -> Doc.int(-1)))).map(decode(_, unit.now))
  def live(unit: ReadUnit, owner: String): Int = Math.toIntExact(attempts.in(unit).count(Filters.and(Filters.eq("owner", owner), Filters.eq("phase", Open),
    Filters.gt("expires", new BsonDateTime(unit.now.toEpochMilli))), None))
  def sweepPage(unit: ReadUnit, after: Option[String]): Vector[UUID] = {
    val due = Filters.or(Filters.and(Filters.eq("phase", Open), Filters.lte("expires", new BsonDateTime(unit.now.toEpochMilli))),
      Filters.and(Filters.ne("phase", Open), Filters.eq("cleaned", false)),
      Filters.and(Filters.ne("phase", UploadPhase.Committed.toString), Filters.lt("ended", Doc.instant(unit.now.minusMillis(Uploads.retention.toMillis)))))
    val scoped = after.fold(due)(last => Filters.and(due, Filters.gt("_id", last)))
    attempts.in(unit).all(Query(scoped).sorted(ContentRows.ascending).projected(ContentRows.keyAlone).limited(Page))
      .map(row => ContentRows.uuid(attempts, "_id", Stored(attempts.name, row).id))
  }
  def freshTime(unit: ReadUnit, id: UUID): Instant = {
    val row = attempts.in(unit).aggregate(Seq(Aggregates.`match`(Filters.eq("_id", id.toString)), Doc("$project" -> Doc("now" -> Doc.text("$$NOW")))), None)
      .headOption.getOrElse(throw OwnerNotFound)
    Instant.ofEpochMilli(row.getDateTime("now").getValue)
  }
  def partKey(id: UUID, ordinal: Int): String = Keys.of(Keys.id(id), Keys.number(ordinal))
  def blob(id: UUID, ordinal: Int, writer: UUID): String = Keys.of(Keys.id(id), Keys.number(ordinal), Keys.id(writer))
  def candidate(id: UUID, ordinal: Int, writer: UUID): Vector[(Collection, Bson)] =
    Vector(bytes.collection, messageIds).map(_ -> Keys.under(Keys.id(id), Keys.number(ordinal), Keys.id(writer)))
  def names(id: UUID, ordinal: Int, writer: UUID, messages: Iterator[String]): Iterator[Written] = messages.map { message =>
    val row = Doc("_id" -> Doc.text(Keys.of(Keys.id(id), Keys.number(ordinal), Keys.id(writer), Keys.text(message))), "upload" -> Doc.text(id.toString),
      "message" -> Doc.text(message), "ordinal" -> Doc.int(ordinal), "part" -> Doc.text(partKey(id, ordinal)), "writer" -> Doc.text(writer.toString))
    Written(messageIds, row, ContentRows.size(row))
  }
  private def acceptedMessages(filter: Bson): Vector[Bson] = Vector(Aggregates.`match`(filter), Aggregates.lookup(parts.name, "part", "_id", "accepted"),
    Aggregates.`match`(Filters.expr(Doc("$in" -> Doc.array(List(Doc.text("$writer"), Doc.text("$accepted.writer")))))))
  def duplicates(unit: ReadUnit, a: MongoUpload, base: Option[RevisionExtent], messages: Iterable[String]): Boolean = messages.grouped(LookupIds).exists { ids =>
    val named = Filters.in("message", ids.toList.asJava)
    val filter = Filters.and(Filters.eq("upload", a.id.toString), Filters.lt("ordinal", a.parts), named)
    val staged = a.parts > 0 && messageIds.in(unit).aggregate(acceptedMessages(filter) :+ Aggregates.limit(1), None).nonEmpty
    staged || base.exists(extent => baseMessages(unit, extent, ids.toList).nonEmpty)
  }
  def baseMessages(unit: ReadUnit, extent: RevisionExtent, ids: List[String]): Vector[String] = {
    require(ids.size <= LookupIds && ids.forall(_.length <= MessageIdChars), "bounded message ID lookup")
    if (ids.isEmpty || extent.messages == 0) Vector.empty else {
      Heads.collection.in(unit).all(Query(Filters.and(Filters.eq("epoch", Heads.epochField(extent.epoch)),
        Heads.between(extent.epoch, 0, extent.messages), Filters.in("id", ids.asJava))).hinted(Heads.Named.keys).projected(ContentRows.only("id")))
        .map(row => Stored(Heads.collection.name, row).text("id"))
    }
  }
  case class Part(writer: UUID, bytes: Int, digest: String)
  private def marker(unit: ReadUnit, id: UUID, ordinal: Int): Option[Part] = parts.in(unit).get(partKey(id, ordinal)).map { doc =>
    val row = Stored(parts.name, doc)
    Part(ContentRows.uuid(parts, "writer", row.text("writer")), row.int("size"), row.text("digest"))
  }
  def part(unit: ReadUnit, id: UUID, ordinal: Int): Part = marker(unit, id, ordinal).getOrElse(ContentRows.broken(parts, "_id"))
  def acceptedBy(unit: ReadUnit, id: UUID, ordinal: Int, writer: UUID): Boolean = marker(unit, id, ordinal).exists(_.writer == writer)
  def partDocument(id: UUID, ordinal: Int, part: Part): BsonDocument = Doc("_id" -> Doc.text(partKey(id, ordinal)),
    "size" -> Doc.int(part.bytes), "digest" -> Doc.text(part.digest), "writer" -> Doc.text(part.writer.toString))
  def record(unit: WriteUnit, id: UUID, ordinal: Int, part: Part): Unit = parts.in(unit).insert(partDocument(id, ordinal, part))
  def stagedMessageCount(unit: ReadUnit, id: UUID, accepted: Int): Int = {
    val filter = ContentRows.between(partKey(id, 0), partKey(id, accepted))
    messageIds.in(unit).aggregate(acceptedMessages(filter) :+ Aggregates.count("count"), None).headOption.fold(0)(_.getInt32("count").getValue)
  }
  def staged(id: UUID): Vector[(Collection, Bson)] = Vector(parts, bytes.collection, messageIds).map(_ -> Keys.under(Keys.id(id)))
}
