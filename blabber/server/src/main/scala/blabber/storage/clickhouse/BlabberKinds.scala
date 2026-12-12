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
  *  - `blabber.layout`, key `version`: the number of this layout, the size of a bucket of messages and the largest
  *    body the store was migrated for.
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
  *  - `blabber.import`: a migration's progress and completion marker. */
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
  /** The layout this binary reads and writes: its row holds the size of a bucket and the store's record of the
    * largest body ([[StoreLayout]]). The first layout, 1, held the bucket alone; no binary wrote 2, which the suites
    * hold as a layout to refuse. A store of another number is refused, the first one too: nothing was deployed on
    * it, so no step brings one over. */
  // Layout 4 marks stores that can be collected. An older serving binary must not open one.
  val LayoutVersion = 4
  val BeforeCollection = 3
}

/** What a storage is built with besides its engine, its index and the rule of its callers' standing: the values of
  * the store that are neither the engine's nor the service's configuration, and the one value of each of those two
  * that a page of messages is counted from.
  *
  * @param bucket how many sequences of a room share a part of their messages' keys, in a store that this storage lays
  *   out: a statement over the typed columns of messages names the buckets it needs. It is a value of the store's
  *   layout, written with it by `migrate` and read from it by every process; a store that is laid out keeps its own
  *   ([[StoreLayout]]). 1 024 in production.
  * @param participantPage how many participants of a room one statement reads: a room's participants are read to the
  *   end, a page a statement. At most 256.
  * @param messagePage how many messages one statement reads at the most: at most 256. A statement reads fewer where
  *   a page of the heaviest rows the store may hold would be beyond an answer of the engine ([[page]]).
  * @param expiryPart how many messages and participants one call of `expire` deletes at the most.
  * @param maxAnswerBytes the largest answer the storage's engine accepts (`EngineConfig.maxAnswerBytes`).
  * @param bodyBytes the largest body the service admits (`limits.bodyBytes`). `migrate` writes it with the layout of
  *   a store it lays out and raises the record of a store that was laid out for a smaller one; nothing lowers that
  *   record, and a page of messages is counted from the larger of it and this value ([[StoreLayout]]).
  * @throws ConfigFault for a `bodyBytes` whose heaviest message one answer of `maxAnswerBytes` cannot hold: such a
  *   configuration is refused here, where the shape is built, and not by the first read of such a message, which
  *   would fail at every attempt. The fault names the weight of that message and the engine's bound. */
final case class StoreShape(bucket: Int, participantPage: Int, messagePage: Int, expiryPart: Int, maxAnswerBytes: Long, bodyBytes: Int) {
  require(bucket >= 1, "a bucket holds a sequence")
  require(participantPage >= 1 && participantPage <= StoreShape.PageRows, "a page of participants is 1 to 256 rows")
  require(messagePage >= 1 && messagePage <= StoreShape.PageRows, "a page of messages is 1 to 256 rows")
  require(expiryPart >= 1, "a part of retention deletes a row")
  require(bodyBytes >= 1, "a body has a byte")
  private val configured = StoreShape.heaviest(maxAnswerBytes, bodyBytes, "limits.bodyBytes: a message it admits")

  /** How many messages one statement reads in a store whose record of the largest body is `recorded` (the design's
    * B9): as many of the heaviest row a body of the larger of `recorded` and `bodyBytes` can have as one answer of
    * the engine holds ([[MessageWeight.row]]: seven bytes for each byte of the body, and the rest of a row with
    * every recipient and every outlook it can have), and `messagePage` at the most. So no range of messages is
    * answered beyond the engine's bound, whatever the store took into its rows under this configuration or an
    * earlier one: every such range asks for a page at the most ([[ClickHouseChatReads]]).
    * @throws ConfigFault where the record is of a body whose heaviest message one answer cannot hold (the engine's
    *   bound was lowered below what the store has taken): it names that weight, the engine's bound, and that the
    *   body is of the store's record and not of the configuration */
  def page(recorded: Int): Int = {
    val row = if (recorded <= bodyBytes) configured
      else StoreShape.heaviest(maxAnswerBytes, recorded, s"the store's record of limits.bodyBytes, $recorded: a message it has admitted")
    (maxAnswerBytes / row).min(messagePage.toLong).toInt
  }
}
object StoreShape {
  val ProductionBucket = 1024
  /** The most rows of a page. */
  val PageRows = 256
  /** How many messages a call of `expire` deletes at the most in a serving process, chosen by measurement (the
    * design's 13.6 and 14; `blabber/README.md`, "Search at a chat's size"; the program is
    * `ClickHouseSearchMeasurements` of the test sources). A part's sources are purged from the index in one call, by
    * ranges of its keys, a thousand rows a range: a part's unit is nine statements where its sources hold no more
    * rows of a kind than that, and one more for each further thousand of the rows of accepted vectors, of which a
    * source keeps one for each batch of chunks the worker accepted and which the unit deletes one by one. Through
    * the storage on an owned server, the median of a part's unit with its least and its most:
    *
    *  - messages of one chunk, each with a job, a row of accepted vectors and a publication (an index with a
    *    profile), at a load of 43 to 47: 117 ms (105 to 134) for a part of 8, 113 ms (107 to 116) for 64, 147 ms (131
    *    to 169) for 256, whose block is 1 537 row versions of the 1 048 448 a unit may change;
    *  - the same messages in an index without a profile, at the same load: 89 ms (81 to 96), 97 ms (82 to 97) and
    *    112 ms (92 to 115);
    *  - a burst, 10 000 such messages of one room due at once, without a profile at a load of 29 to 40: 178 s in
    *    1 250 parts of 8 (138 ms a part), 5.2 s in 40 parts of 256 (124 ms), 1.9 s in 10 parts of 1 024 (198 ms);
    *  - 256 messages of the largest body a configuration admits (1 MiB, 128 chunks, embedded in batches of four: 32
    *    rows of accepted vectors a message), at a load of 32: one part, 469 ms, 17 statements, 9 473 row versions.
    *
    * So a part of 256 messages of a chunk each holds the writers' queue about as long as a post does, and a backlog
    * costs 0.5 ms a message where a part of 8 cost 17.8. A part of 1 024 was measured without a profile only.
    *
    * A part is a number of messages and not a weight, and three things bound it by what its sources hold with a
    * profile (counted from the code and from measured bytes, not run at these sizes; an accepted batch is one
    * `accept` of a source's job, `retrieval.batchSize` chunks):
    *
    *  - what a unit may change: a row of accepted vectors that a unit deletes measures 707 bytes in its block, and a
    *    unit may change 268 402 943 bytes, so a part is refused `unit-too-large` from about 380 000 accepted batches
    *    on, about 1 482 a message for this part (47 454 for a part of 8);
    *  - the part's publications in one answer: the index reads them in one range of as many rows as the part names,
    *    before the rows of accepted vectors, and a publication's row names a stage for each accepted batch, 39 bytes
    *    in the answer, so a part of 256 published sources is an answer beyond the client's 64 MiB from about 1.72
    *    million accepted batches on, about 6 700 a message;
    *  - a thousand rows of accepted vectors in one answer: read from the part's first source on whatever the part
    *    names, they are beyond 64 MiB where batches hold about 915 chunks or more, for a part of one message too.
    *
    * In the first case the unit is refused with its class and the storage halves the room's part, down to one
    * message, until a part of the room ended well and left nothing ([[ExpiryMemory]]): by the counts that is what
    * happens from about 1 482 to about 6 700 accepted batches a message. In the other two the unit fails at a read
    * as an unavailable store, without a class: the part is not halved (an outage looks the same), the sweep of
    * that room raises, and the pass ends there for every later room, at every pass. The remedy is the shared
    * adapter's, reads by weight, binding before this store is fit for production. The value was 8 while a
    * message's source was purged by four statements of its own. */
  val ProductionExpiryPart = 256
  /** What the heaviest message with a body of `bodyBytes` weighs in the answer of a range. Of the three limits a
    * row's weight follows, the body's is the one counted as it is given: the recipients and the outlooks are counted
    * at the most a configuration admits (`Limits.MaxRecipients`, `Limits.MaxParticipantsPerRoom`), whatever the
    * configuration says. So the weight holds whatever those two limits are and were, and a store records the limit
    * of a body alone.
    * @throws ConfigFault when that message does not fit one answer of `maxAnswerBytes` by itself, as a point read
    *   returns it ([[MessageWeight.Alone]]): `whose` it is, its weight and the engine's bound */
  private def heaviest(maxAnswerBytes: Long, bodyBytes: Int, whose: String): Long = {
    val row = MessageWeight.row(bodyBytes, Limits.MaxParticipantsPerRoom, Limits.MaxRecipients)
    val alone = row + MessageWeight.Alone
    if (alone > maxAnswerBytes) throw ConfigFault(s"$whose weighs up to $alone bytes in an answer of the store, and the store's engine takes answers of $maxAnswerBytes bytes")
    row
  }
  /** The shape of a serving process whose engine accepts answers of `maxAnswerBytes` and whose service admits bodies
    * of at most `bodyBytes`.
    * @throws ConfigFault for a `bodyBytes` whose heaviest message one answer of the engine cannot hold */
  def production(maxAnswerBytes: Long, bodyBytes: Int): StoreShape = StoreShape(ProductionBucket, PageRows, PageRows, ProductionExpiryPart, maxAnswerBytes, bodyBytes)
}

/** What a process knows of its store's layout row: the layout's number, the size of a bucket, and the store's record
  * of the largest body, which is the largest `limits.bodyBytes` a `migrate` of the store was given. A process reads
  * the row once, with the first unit that needs a message's key or a page of messages, or learns it from its own
  * `migrate`, and keeps what it learned. A `migrate` beside a serving process may raise the record under it: the
  * serving process keeps the page it counted, which stays sufficient, because it stores no body above its own limit
  * and one process serves a database (owner decision Q293).
  *
  * '''The record of the largest body''' is what keeps a page of messages within an answer over starts. A store that
  * was served with bodies of 1 MiB holds heavy rows, and a start with a lower limit must go on reading them: the
  * page is counted from the larger of the record and the configured limit ([[StoreShape.page]]), `migrate` raises
  * the record where the configuration's limit is larger, and nothing lowers it. A process whose limit is above the
  * record, and which has not migrated, could store a body that the record does not count: its first unit that needs
  * the layout is refused, as one on a store without a layout is. The two other limits a row's weight follows are
  * not recorded: they are counted at the most a configuration admits, whatever a configuration says.
  *
  * `shape`: the values this process's storage was built with. */
private[clickhouse] final class StoreLayout(shape: StoreShape) {
  private val found = new java.util.concurrent.atomic.AtomicReference(Option.empty[StoreLayout.Learned])
  private def learn(view: ReadView): StoreLayout.Learned = found.get.getOrElse {
    val laid = StoreLayout.laid(view).getOrElse(throw ConfigFault("the store has no layout: migrate it first"))
    if (shape.bodyBytes > laid.bodyBytes) throw ConfigFault(s"the store's record of limits.bodyBytes is ${laid.bodyBytes}, below this configuration's: migrate it first")
    val learned = StoreLayout.Learned(laid.bucket, shape.page(laid.bodyBytes))
    found.set(Some(learned))
    learned
  }
  /** The size of a bucket of the store that `view` reads. */
  def bucket(view: ReadView): Int = learn(view).bucket
  /** How many messages one statement reads of the store that `view` reads. */
  def messagePage(view: ReadView): Int = learn(view).page
  /** In a unit of `migrate`: lays an empty store out with the shape's bucket and limit of a body, or finds the store
    * laid out, keeps its bucket and raises its record of the largest body where the shape's limit is larger. It
    * puts nothing where the row is already so. What the process then knows of the store, to be [[learned]] once the
    * unit has ended well.
    * @throws ConfigFault where the store's record is of a body that one answer of this process's engine cannot hold
    *   ([[StoreShape.page]]): nothing of the unit exists then */
  def settle(view: WriteView): StoreLayout.Learned = {
    val laid = StoreLayout.settle(view, shape.bucket, shape.bodyBytes)
    StoreLayout.Learned(laid.bucket, shape.page(laid.bodyBytes))
  }
  /** What a unit of `migrate` that ended well found or wrote. */
  def learned(known: StoreLayout.Learned): Unit = found.set(Some(known))
}
private[clickhouse] object StoreLayout {
  /** What the layout row of a store holds beside the layout's number: the size of a bucket, and the largest
    * `limits.bodyBytes` the store was migrated with. */
  final case class Laid(bucket: Int, bodyBytes: Int)
  /** What a process knows of its store: the size of a bucket, and how many messages one statement reads there. */
  final case class Learned(bucket: Int, page: Int)
  private def unknown: Nothing = throw ConfigFault("unknown database migration")
  private def row(laid: Laid): Row = Row(BlabberKinds.Layout, BlabberKinds.LayoutKey, Json.obj("layout" -> Json.fromInt(BlabberKinds.LayoutVersion),
    "bucket" -> Json.fromInt(laid.bucket), "bodyBytes" -> Json.fromInt(laid.bodyBytes)).noSpaces, Columns.empty)
  /** What the layout row of a store of this layout holds; nothing for a store without the row. A row of another
    * layout, or one this binary cannot read, is refused. */
  private def readLayout(view: ReadView): Option[(Int, Laid)] = view.get(BlabberKinds.Layout, BlabberKinds.LayoutKey).map { row =>
    val fields = io.circe.parser.parse(row.body).toOption.flatMap(_.asObject).getOrElse(unknown)
    def whole(name: String): Int = fields(name).flatMap(_.asNumber).flatMap(_.toInt).getOrElse(unknown)
    val laid = Laid(whole("bucket"), whole("bodyBytes"))
    if (laid.bucket < 1 || laid.bodyBytes < 1) unknown
    (whole("layout"), laid)
  }
  def laid(view: ReadView): Option[Laid] = readLayout(view).map { (version, laid) =>
    if (version != BlabberKinds.LayoutVersion) unknown
    laid
  }
  /** The bucket of a store of this layout; nothing for a store without the row. A row of another layout, or one this
    * binary cannot read, is refused. */
  def read(view: ReadView): Option[Int] = laid(view).map(_.bucket)
  /** Lays an empty store out with `bucket` and `bodyBytes`, or finds the store laid out, keeps its bucket and raises
    * its record of the largest body to `bodyBytes` where that is larger. What the row holds afterwards. */
  def settle(view: WriteView, bucket: Int, bodyBytes: Int): Laid = {
    def written(laid: Laid): Laid = { view.put(row(laid)); laid }
    readLayout(view) match {
      case None => written(Laid(bucket, bodyBytes))
      case Some((version, _)) if version != BlabberKinds.LayoutVersion && version != BlabberKinds.BeforeCollection => unknown
      case Some((version, found)) if version == BlabberKinds.BeforeCollection || found.bodyBytes < bodyBytes =>
        written(found.copy(bodyBytes = found.bodyBytes.max(bodyBytes)))
      case Some((_, found)) => found
    }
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
    String.format(java.util.Locale.ROOT, "%0" + width + "d", java.lang.Long.valueOf(value))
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
