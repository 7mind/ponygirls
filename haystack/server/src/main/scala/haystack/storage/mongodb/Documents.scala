package haystack.storage.mongodb

import haystack.domain.*
import haystack.storage.{CommitSuccess, RecordedWrite}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Stored, WriteUnit}

private[storage] object Documents {
  val Items = "haystack_items"
  val Revisions = "haystack_revisions"
  val Writes = "haystack_writes"
  val Identities = "haystack_identities"
  val Metadata = "haystack_metadata"
  val Collections = Vector(Items, Revisions, Writes, Identities, Metadata)

  def text(value: String): org.bson.BsonValue = {
    require(UTF_8.newEncoder().canEncode(value), "invalid UTF-8 text")
    Doc.text(value)
  }
  def broken(what: String): Nothing = throw Fault("unavailable", "invalid stored " + what)
  def instant(held: Stored, field: String): Instant =
    try Instant.parse(held.text(field)) catch { case _: java.time.format.DateTimeParseException => broken(field) }
  def write(unit: WriteUnit, collection: String, document: BsonDocument): Unit = {
    unit.admit(1, 1) // These collections have only the _id index.
    unit.in(collection).put(document)
  }
  private def hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)).map(b => f"${b & 255}%02x").mkString
  def writeKey(user: String, token: String, request: String): String =
    hash(Json.arr(Json.fromString(user), Json.fromString(token), Json.fromString(request)).noSpaces)
  def identityKey(name: String): String = hash(name)
  def folded(name: String): String = name.map(c => if (c >= 'A' && c <= 'Z') (c + ('a' - 'A')).toChar else c)
  def revisionKey(item: String, number: Long): String = item + "/" + "%010d".formatLocal(java.util.Locale.ROOT, number)

  private def metadata(value: ItemMetadata): BsonDocument = Doc(
    "createdAt" -> text(value.createdAt.toString), "createdBy" -> text(value.createdBy),
    "modifiedAt" -> text(value.modifiedAt.toString), "modifiedBy" -> text(value.modifiedBy))
  def metadata(held: Stored): ItemMetadata = {
    val m = held.nested("metadata")
    ItemMetadata(instant(m, "createdAt"), m.text("createdBy"), instant(m, "modifiedAt"), m.text("modifiedBy"))
  }
  def item(value: StoredItem, id: String): BsonDocument = Doc("_id" -> text(id), "revision" -> Doc.long(value.revision),
    "document" -> text(value.documentCanonical), "metadata" -> metadata(value.metadata))
  def storedItem(key: ItemKey, held: Stored): StoredItem = {
    val canonical = held.text("document")
    val document = try DocumentCodec.decodeStored(canonical) catch { case f: Fault if f.code == "invalid-document" => broken("item document") }
    StoredItem(key, held.long("revision"), document, canonical, metadata(held))
  }
  def ledger(key: String, value: RecordedWrite): BsonDocument = {
    val outcome = value.outcome.fold(
      f => Doc("success" -> Doc.flag(false), "code" -> text(f.code), "message" -> text(f.message), "currentRevision" -> Doc.optional(f.currentRevision)(Doc.long)),
      s => Doc("success" -> Doc.flag(true), "revision" -> Doc.long(s.revision), "metadata" -> metadata(s.metadata)))
    Doc("_id" -> text(key), "user" -> text(value.userId), "token" -> text(value.tokenId), "request" -> text(value.requestId),
      "format" -> text(value.digest.format), "digest" -> text(value.digest.hex), "outcome" -> outcome, "at" -> text(value.at.toString))
  }
  def recorded(document: BsonDocument): RecordedWrite = {
    val held = Stored(Writes, document)
    val outcome = held.nested("outcome")
    RecordedWrite(held.text("user"), held.text("token"), held.text("request"), OperationDigest(held.text("format"), held.text("digest")),
      if (outcome.flag("success")) Right(CommitSuccess(outcome.long("revision"), metadata(outcome), replayed = false))
      else Left(Fault(outcome.text("code"), outcome.text("message"), outcome.longOption("currentRevision"))), instant(held, "at"))
  }
}
