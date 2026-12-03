package blabber.storage.clickhouse

import blabber.domain.{ConfigFault, Limits}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import ponygirls.clickhouse.{Columns, ReadView, Row, WriteView}

/** The kinds of Blabber's rows in the engine's `control` table (the Blabber ClickHouse design, 2.2), beside the account
  * adapter's (`account.`) and the index's (`retrieval.`). Each is one logical table; a row's key, body and typed
  * columns are [[BlabberRows]]'s.
  *
  *  - `blabber.layout`, key `version`: the number of this layout and the size of a bucket of messages.
  *  - `blabber.room`, key the room: topic, retention, creator, creation time, the archive. `blabber.head`, the same
  *    key: the head, alone in a row because every post rewrites it.
  *  - `blabber.counter`, key `participant`: the next participant id.
  *  - `blabber.participant`, key room, owner and session key (or `human` for the person of an account): the
  *    description of a participant. `blabber.seen`, the same key: what acknowledgements write of it, alone in a row
  *    without a body because every pull rewrites it. `blabber.participant-id`, key the id: that key.
  *    `blabber.member`, key owner and room: how many participants of the owner the room has.
  *  - `blabber.message`, key room, bucket and sequence: a message with its recipients, request id and outlooks.
  *    `blabber.request`, key sender id and request id: where that post is. `blabber.due`, key room, creation time and
  *    sequence: what retention deletes first.
  *  - `blabber.identity`, key the digest of an account id: chat data has named the account.
  *  - `blabber.declared-id`, key the id: the record of declared ids.
  *  - `blabber.import`: a migration's own row; this binary writes none. */
private[clickhouse] object BlabberKinds {
  val Layout = "blabber.layout"
  val Room = "blabber.room"
  val Head = "blabber.head"
  val Counter = "blabber.counter"
  val Participant = "blabber.participant"
  val Seen = "blabber.seen"
  val ParticipantId = "blabber.participant-id"
  val Member = "blabber.member"
  val Message = "blabber.message"
  val Request = "blabber.request"
  val Due = "blabber.due"
  val Identity = "blabber.identity"
  val DeclaredId = "blabber.declared-id"
  val Import = "blabber.import"
  val All: Vector[String] = Vector(Layout, Room, Head, Counter, Participant, Seen, ParticipantId, Member, Message, Request, Due, Identity, DeclaredId, Import)

  val LayoutKey = "version"
  val CounterKey = "participant"
  /** The layout this binary reads and writes. */
  val LayoutVersion = 1
}

/** The values of the store that are neither the engine's nor the service's configuration.
  *
  * @param bucket how many sequences of a room share a part of their messages' keys, in a store that this storage lays
  *   out: a statement over the typed columns of messages names the buckets it needs. It is a value of the store's
  *   layout, written with it by `migrate` and read from it by every process; a store that is laid out keeps its own
  *   ([[StoreLayout]]). 1 024 in production.
  * @param participantPage how many participants of a room one statement reads: a room's participants are read to the
  *   end, a page a statement. At most 256.
  * @param messagePage how many messages one statement reads: at most 256, and few enough that a page of the heaviest
  *   rows the service admits is within what one answer of the engine may hold ([[StoreShape.messagePage]], which a
  *   serving process takes it from). A value given otherwise is the giver's to hold against the engine: the suites'
  *   fixture gives a small one to an engine of production's answers.
  * @param expiryPart how many messages and participants one call of `expire` deletes at the most. */
final case class StoreShape(bucket: Int, participantPage: Int, messagePage: Int, expiryPart: Int) {
  require(bucket >= 1, "a bucket holds a sequence")
  require(participantPage >= 1 && participantPage <= StoreShape.PageRows, "a page of participants is 1 to 256 rows")
  require(messagePage >= 1 && messagePage <= StoreShape.PageRows, "a page of messages is 1 to 256 rows")
  require(expiryPart >= 1, "a part of retention deletes a row")
}
object StoreShape {
  val ProductionBucket = 1024
  /** The most rows of a page. */
  val PageRows = 256
  /** How many messages a call of `expire` deletes at the most in a serving process, chosen by measurement (the
    * design's 13.6 and 14; `blabber/README.md`, "Search at a chat's size"; the program is
    * `ClickHouseSearchMeasurements` of the test sources). A part's sources are purged from the index in one call, by
    * ranges of its keys whatever their number up to the thousand rows one range of the index reads, so a part's unit
    * is nine statements at every size measured. Through the storage on an owned server, the median of a part's unit
    * with its least and its most:
    *
    *  - where each message has a job, an accepted vector and a publication (an index with a profile), at a load of 43
    *    to 47: 117 ms (105 to 134) for a part of 8, 113 ms (107 to 116) for 64, 147 ms (131 to 169) for 256, whose
    *    block is 1 537 row versions of the 1 048 448 a unit may change;
    *  - in an index without a profile, at the same load: 89 ms (81 to 96), 97 ms (82 to 97) and 112 ms (92 to 115);
    *  - a burst, 10 000 messages of one room due at once, without a profile at a load of 29 to 40: 178 s in 1 250
    *    parts of 8 (138 ms a part), 5.2 s in 40 parts of 256 (124 ms), 1.9 s in 10 parts of 1 024 (198 ms).
    *
    * So a part of 256 holds the writers' queue about as long as a post does, with a profile or without, and a
    * backlog costs 0.5 ms a message where a part of 8 cost 17.8. A part of 1 024 was measured without a profile only
    * and is beyond the thousand rows of one range of the index. The value was 8 while a message's source was purged
    * by four statements of its own. */
  val ProductionExpiryPart = 256
  /** How many messages one statement reads, for an engine that accepts answers of `maxAnswerBytes` and a service
    * of these three limits (the design's B9): as many of the heaviest row those limits admit as one answer holds
    * ([[MessageWeight.row]]: seven bytes for each byte of a body, and what the rest of a row weighs with every
    * recipient and every outlook it can have), at most 256. So no range of messages is answered beyond the engine's
    * bound, whatever the service admitted into its rows: every such range asks for a page at the most
    * ([[ClickHouseChatReads]]).
    *
    * A configuration whose heaviest message does not fit an answer by itself, as a point read returns it
    * ([[MessageWeight.Alone]]), is refused here, where the shape is built, and not by the first read of such a
    * message: no page of it could be read, on any attempt.
    *
    * The limits are those the store's messages were admitted under: a store that was served with larger ones can
    * hold rows heavier than the row counted here, and a page of such rows can be beyond an answer.
    * @throws ConfigFault that names the weight of that message and the engine's bound */
  def messagePage(maxAnswerBytes: Long, bodyBytes: Int, participantsPerRoom: Int, recipients: Int): Int = {
    require(bodyBytes >= 1 && participantsPerRoom >= 2 && recipients >= 1, "the limits of a service admit a message")
    val row = MessageWeight.row(bodyBytes, participantsPerRoom, recipients)
    val alone = row + MessageWeight.Alone
    if (alone > maxAnswerBytes) throw ConfigFault("limits.bodyBytes, limits.participantsPerRoom, limits.recipients: a message they admit weighs up to " +
      s"$alone bytes in an answer of the store, and the store's engine takes answers of $maxAnswerBytes bytes")
    (maxAnswerBytes / row).min(PageRows.toLong).toInt
  }
  /** The shape of a serving process whose engine accepts answers of `maxAnswerBytes` and whose service stores bodies
    * of at most `bodyBytes`, in rooms of at most `participantsPerRoom` active participants, for at most `recipients`
    * recipients. Without the last two it holds for every value of them that a configuration admits, and so whatever
    * those two limits are and were.
    * @throws ConfigFault for limits whose heaviest message one answer of the engine cannot hold ([[messagePage]]) */
  def production(maxAnswerBytes: Long, bodyBytes: Int, participantsPerRoom: Int = Limits.MaxParticipantsPerRoom, recipients: Int = Limits.MaxRecipients): StoreShape =
    StoreShape(ProductionBucket, PageRows, messagePage(maxAnswerBytes, bodyBytes, participantsPerRoom, recipients), ProductionExpiryPart)
}

/** The store's layout row: the layout's number and the size of a bucket. A process reads it once, with the first unit
  * that needs a message's key, or learns it from its own `migrate`; it never changes under a serving process (a
  * migration runs with the server stopped). */
private[clickhouse] final class StoreLayout {
  private val found = new java.util.concurrent.atomic.AtomicReference(Option.empty[Int])
  /** The size of a bucket of the store that `view` reads. */
  def bucket(view: ReadView): Int = found.get.getOrElse {
    val size = StoreLayout.read(view).getOrElse(throw ConfigFault("the store has no layout: migrate it first"))
    found.set(Some(size))
    size
  }
  /** What a unit of `migrate` that ended well found or wrote. */
  def learned(bucket: Int): Unit = found.set(Some(bucket))
}
private[clickhouse] object StoreLayout {
  private def unknown: Nothing = throw ConfigFault("unknown database migration")
  private def body(bucket: Int): String = Json.obj("layout" -> Json.fromInt(BlabberKinds.LayoutVersion), "bucket" -> Json.fromInt(bucket)).noSpaces
  /** The bucket of a store of this layout; nothing for a store without the row. A row of another layout, or one this
    * binary cannot read, is refused. */
  def read(view: ReadView): Option[Int] = view.get(BlabberKinds.Layout, BlabberKinds.LayoutKey).map { row =>
    val fields = io.circe.parser.parse(row.body).toOption.flatMap(_.asObject).getOrElse(unknown)
    val layout = fields("layout").flatMap(_.asNumber).flatMap(_.toInt).getOrElse(unknown)
    val bucket = fields("bucket").flatMap(_.asNumber).flatMap(_.toInt).filter(_ >= 1).getOrElse(unknown)
    if (layout != BlabberKinds.LayoutVersion) unknown
    bucket
  }
  /** Lays an empty store out with `bucket`, or finds the store laid out and answers its own bucket. */
  def settle(view: WriteView, bucket: Int): Int = read(view).getOrElse {
    view.put(Row(BlabberKinds.Layout, BlabberKinds.LayoutKey, body(bucket), Columns.empty))
    bucket
  }
}

/** The keys of Blabber's rows. A room id, an account id and a session key hold no `/`, so `/` separates the parts of a
  * key; a request id may hold one and comes last. A session key always holds a colon, so `human` in its place names
  * the person of an account. Numbers are written in a fixed number of digits, so keys order as the numbers do. */
private[clickhouse] object Keys {
  val Separator = "/"
  val Person = "human"
  private val SequenceDigits = 10
  private val IdDigits = 19
  private val MillisDigits = 13
  private val MaxMillis = 9999999999999L
  private def refuse(what: String): Nothing = throw new IllegalStateException("store invariant: " + what)
  /** Whether `text` can be a part of a key that another part follows. */
  def part(text: String): Boolean = text.nonEmpty && !text.contains(Separator)
  /** Whether `key` can be the session key of a key: a part, and not the word that names a person. */
  def session(key: String): Boolean = part(key) && key != Person
  private def digits(value: Long, width: Int): String = {
    if (value < 0) refuse("a number below zero in a key")
    String.format("%0" + width + "d", java.lang.Long.valueOf(value))
  }
  private def digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)).map(byte => f"${byte & 255}%02x").mkString

  /** Every key of a room's participants, and of its `seen` rows, begins with this. */
  def participants(room: String): String = room + Separator
  /** The key of a participant and of its `seen` row. Refused for parts that a key cannot hold. */
  def participant(room: String, owner: String, sessionKey: Option[String]): String = {
    if (!part(room) || !part(owner) || !sessionKey.forall(session)) refuse("a room, an owner or a session key that a key cannot hold")
    room + Separator + owner + Separator + sessionKey.getOrElse(Person)
  }
  /** The room, the owner and the session key of a participant's key. */
  def participant(key: String): (String, String, Option[String]) = key.split(Separator, -1) match {
    case Array(room, owner, session) => (room, owner, Option.when(session != Person)(session))
    case _ => refuse("a participant's key of another shape")
  }
  def participantId(id: Long): String = digits(id, IdDigits)
  def member(owner: String, room: String): String = owner + Separator + room
  /** Every key of the rooms an account is a member of begins with this. */
  def members(owner: String): String = owner + Separator
  /** The room of a member row of `owner`. */
  def memberRoom(owner: String, key: String): String = key.drop(owner.length + 1)

  /** How many digits a bucket has in a key: those of the bucket of the largest sequence. */
  private def bucketDigits(bucket: Int): Int = (Int.MaxValue / bucket).toString.length
  /** Every key of a room's messages begins with this; they order by sequence, across buckets. */
  def messages(room: String): String = room + Separator
  /** Every key of the messages of one bucket of a room begins with this. */
  def bucket(room: String, number: Long, bucket: Int): String = room + Separator + digits(number, bucketDigits(bucket)) + Separator
  /** The key of the message `seq` of a room; as a bound of a range also for a sequence no message has. */
  def message(room: String, seq: Long, bucket: Int): String = Keys.bucket(room, seq / bucket, bucket) + digits(seq, SequenceDigits)
  /** The sequence of a message's key. */
  def sequence(key: String): Int = key.takeRight(SequenceDigits).toInt
  def request(sender: Long, requestId: String): String = digits(sender, IdDigits) + Separator + requestId
  /** Every key of what retention may delete of a room begins with this; they order by creation time. */
  def dues(room: String): String = room + Separator
  def due(room: String, createdAt: Instant, seq: Int): String = {
    val millis = Math.floorDiv(Math.addExact(Math.multiplyExact(createdAt.getEpochSecond, 1000000000L), createdAt.getNano.toLong), 1000000L)
    if (millis < 0 || millis > MaxMillis) refuse("a creation time that a key cannot hold")
    room + Separator + digits(millis, MillisDigits) + Separator + digits(seq.toLong, SequenceDigits)
  }
  /** The creation time, in whole milliseconds, and the sequence of a `due` key. */
  def due(key: String): (Long, Int) = {
    val tail = key.takeRight(MillisDigits + 1 + SequenceDigits)
    (tail.take(MillisDigits).toLong, tail.takeRight(SequenceDigits).toInt)
  }
  /** The key of an account id that chat data has named: the SHA-256 of its UTF-8 form, as the account adapter keys an
    * owner, so that an id of any characters has a key. */
  def identity(account: String): String = digest(account)
}
