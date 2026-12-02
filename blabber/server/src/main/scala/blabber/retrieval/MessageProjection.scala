package blabber.retrieval

import blabber.domain.{Message, MessageKind, ParticipantKind, Room}
import blabber.storage.SearchSource
import io.circe.Json
import java.time.Duration
import ponygirls.retrieval.*

/** What a message becomes in the search index (design 8.1). `maxChunkBytes`: the largest chunk of a body, in UTF-8
  * bytes, cut on code point boundaries. The policy's id is the version of every source and, with the embedding space,
  * the identity of the index's profile: another chunk size projects every message again. */
final case class ProjectionPolicy(maxChunkBytes: Int) {
  if (maxChunkBytes < ProjectionPolicy.MinChunkBytes || maxChunkBytes > ProjectionPolicy.MaxChunkBytes)
    throw new IllegalArgumentException("chunk size out of range")
  val id: String = RetrievalChecks.hash(Json.arr(Json.fromString(ProjectionPolicy.Name), Json.fromInt(maxChunkBytes)).noSpaces)
}
object ProjectionPolicy {
  private val Name = "blabber-projection-v1"
  /** One code point of the widest UTF-8 encoding fits a chunk. */
  val MinChunkBytes = 4
  val MaxChunkBytes: Int = 256 * 1024
}

/** The labels of the index's audiences and of a query's principals (design 8.3, owner decision Q206). A room message of
  * room R is for `r:R`; a direct message of R for `d:R:<account>` of each party (the account of its sender and of each
  * recipient) and for `x:R`, which only an administrator who asks for others' direct messages holds. Room and account
  * ids hold no colon. */
object Labels {
  def room(room: String): String = "r:" + room
  def party(room: String, account: String): String = "d:" + room + ":" + account
  def othersDirect(room: String): String = "x:" + room
}

object MessageProjection {
  /** The exact-match attributes of a source. */
  val RoomAttribute: AttributeKey = AttributeKey.parse("room")
  val DirectAttribute: AttributeKey = AttributeKey.parse("direct")
  val SenderAttribute: AttributeKey = AttributeKey.parse("senderOwner")
  val SenderKindAttribute: AttributeKey = AttributeKey.parse("senderKind")
  private val BodyField = "body"

  /** The shared library's bound on the chunks of one source (`RetrievalUnit.MaxSourceChunks`: an index refuses a `put` of more). */
  val MaxSourceChunks = 100000
  /** The most chunks a body of at most `bodyBytes` UTF-8 bytes can be cut into: every chunk but the last is closed only
    * when the next code point does not fit, so two consecutive chunks hold at least `maxChunkBytes + 1` bytes. */
  def maxChunks(bodyBytes: Int, maxChunkBytes: Int): Long = 2L * (bodyBytes / (maxChunkBytes + 1)) + 1

  def flag(value: Boolean): AttributeValue = AttributeValue(value.toString)
  private def kind(value: ParticipantKind): String = value match {
    case ParticipantKind.Agent => "agent"
    case ParticipantKind.Human => "human"
  }

  /** The UTF-16 bounds of the body's chunks: at most `maxChunkBytes` UTF-8 bytes each, cut on code point boundaries. */
  private def bounds(body: String, maxChunkBytes: Int): Vector[(Int, Int)] = {
    val out = Vector.newBuilder[(Int, Int)]
    var start = 0; var at = 0; var bytes = 0
    while (at < body.length) {
      val point = body.codePointAt(at)
      val width = if (point < 0x80) 1 else if (point < 0x800) 2 else if (point < 0x10000) 3 else 4
      if (bytes + width > maxChunkBytes && at > start) { out += start -> at; start = at; bytes = 0 }
      at += Character.charCount(point); bytes += width
    }
    if (at > start) out += start -> at
    out.result()
  }
  /** The body's chunks, each naming its UTF-16 offsets in the body. */
  def chunks(body: String, maxChunkBytes: Int): List[InputChunk] =
    bounds(body, maxChunkBytes).toList.map((start, end) => InputChunk(start.toString, body.substring(start, end), ChunkProvenance(BodyField, None, Some(start), Some(end))))
  /** The body's UTF-8 bytes, counted without a copy of the body. */
  def bodyBytes(body: String): Int = {
    var at = 0; var bytes = 0
    while (at < body.length) {
      val point = body.codePointAt(at)
      bytes += (if (point < 0x80) 1 else if (point < 0x800) 2 else if (point < 0x10000) 3 else 4)
      at += Character.charCount(point)
    }
    bytes
  }
  /** How many chunks the body is cut into. */
  def chunkCount(body: String, maxChunkBytes: Int): Int = bounds(body, maxChunkBytes).size

  /** The projection of a Chat message of `room`: its body and nothing else as text (no handle, room, self-description or
    * replied-to text), visible to its audience until the room's retention removes it. */
  def of(policy: ProjectionPolicy, room: Room, message: Message): SourceProjection = {
    if (message.kind != MessageKind.Chat || message.room != room.id) throw new IllegalArgumentException("only a Chat message of the room is projected")
    val sender = message.sender.getOrElse(throw new IllegalArgumentException("a Chat message has a sender"))
    val audience =
      if (!message.direct) Set(Labels.room(room.id))
      else (message.to.map(_.owner).toSet + message.actor).map(Labels.party(room.id, _)) + Labels.othersDirect(room.id)
    val attributes = Vector(RoomAttribute -> AttributeValue(room.id), DirectAttribute -> flag(message.direct), SenderAttribute -> AttributeValue(message.actor),
      SenderKindAttribute -> AttributeValue(kind(sender.kind))).map(ProjectionAttribute(_, _))
    val expires = message.createdAt.plus(Duration.ofDays(room.retentionDays.toLong))
    // The archive state of a room is applied by the scope of a query: an archive writes nothing to the index.
    SourceProjection(SearchSource.id(room.id, message.seq), policy.id, chunks(message.body, policy.maxChunkBytes), attributes, audience,
      eligible = true, archived = false, expiresAt = Some(EpochSeconds.fromInstant(expires)), owners = Set(message.actor))
  }
}
