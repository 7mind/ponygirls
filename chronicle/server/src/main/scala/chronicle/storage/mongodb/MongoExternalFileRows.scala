package chronicle.storage.mongodb

import chronicle.{Check, Uploads, Wire}
import chronicle.api.Message
import chronicle.storage.files.{ExtentOwner, OwnerIdentity, OwnerScope}
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.mongodb.ReadUnit

private[mongodb] object MongoExternalFileRows {
  val structured = new MongoFileBytes(Collection("ch_upload_structured", Vector.empty))
  val purges = Collection("ch_extent_purges", Vector.empty)
  val collections: Vector[Collection] = MongoExtentRows.collections ++ Vector(MongoFilePlacement.bindingRows, structured.collection, purges)
  private val Header = 8 * Integer.BYTES + java.lang.Long.BYTES
  def shaHeader(state: Array[Byte]): Array[Byte] = java.util.Arrays.copyOf(state, Header)
  def shaLength(state: Array[Byte]): Long = {
    Check(state.length == Header, "internal", "malformed Mongo upload SHA state")
    ByteBuffer.wrap(state).getLong(Header - java.lang.Long.BYTES)
  }
  def extentOwner(a: MongoUpload): ExtentOwner = ExtentOwner(OwnerIdentity(a.source, OwnerScope.Attempt, a.id), 0)

  final case class PartData(messages: List[Message], keys: List[String])
  def encode(received: Uploads.Received): Array[Byte] = Json.obj(
    "messages" -> Json.fromValues(received.messages.map(m => Wire.encode(Message.codecJson, m))),
    "keys" -> Json.fromValues(received.keys.map(Json.fromString))).noSpaces.getBytes(UTF_8)
  def read(r: ReadUnit, id: UUID, ordinal: Int): PartData = {
    val marker = UploadRows.part(r, id, ordinal)
    val data = structured.window(r, UploadRows.blob(id, ordinal, marker.writer), 0L, marker.bytes.toLong)
    val value = Wire.parse(new String(data, UTF_8)).hcursor
    def field(name: String): Vector[Json] = value.downField(name).focus.flatMap(_.asArray)
      .getOrElse(MongoExtentRows.invalid("malformed structured upload part"))
    PartData(field("messages").toList.map(Wire.decode(Message.codecJson, _)), field("keys").toList.map(_.asString
      .getOrElse(MongoExtentRows.invalid("malformed upload record key"))))
  }
  def staged(id: UUID): Vector[(Collection, org.bson.conversions.Bson)] =
    Vector(UploadRows.parts, UploadRows.messageIds, structured.collection).map(_ -> Keys.under(Keys.id(id)))
}
