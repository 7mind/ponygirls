package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.time.Instant
import ponygirls.retrieval.{RetrievalHit, RetrievalPage, RetrievalQuery, SourceProjection}

/** The durable state of the service. One `transaction` is atomic and isolated from the effects of unfinished ones;
  * `work` is synchronous, runs once, and its failure leaves the state unchanged. A time given in whole milliseconds is
  * stored and read back as given. */
trait ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A]
}

/** `agent` and `sessionKey` are present exactly for kind Agent; `displayName` is empty for kind Agent. */
final case class NewParticipant(
  room: String,
  owner: String,
  nick: String,
  kind: ParticipantKind,
  displayName: String,
  agent: Option[AgentInfo],
  sessionKey: Option[String],
  about: String,
  accept: Accept,
  ackedSeq: Int,
  lastSeenAt: Option[Instant],
  activeSince: Instant
)

/** One read of a room for a participant: the room head, the newest deliverable messages above the cursor, oldest
  * first, and how many older ones the limit left out. All of it is one state of the store. */
final case class Pending(head: Int, messages: Vector[Message], omitted: Int)

/** Which messages a history read selects: the newest, the newest below a sequence, or the oldest above one. */
enum HistoryPage {
  case Newest
  case Before(seq: Int)
  case After(seq: Int)
}
/** One history read: the room head and the selected messages, oldest first, as one state of the store. `more`: for
  * [[HistoryPage.After]], whether a visible message beyond the returned ones exists; false for the other pages. */
final case class HistoryRead(head: Int, messages: Vector[Message], more: Boolean)

/** The caller's own position in a room it has joined as a person: the read mark, and the counts of the room list
  * (each at most the cap the read was given). */
final case class Reading(readSeq: Int, unread: Int, unreadDirect: Int)
/** One entry of a room list, read with every other entry of the list in one state of the store. `member`: the reader's
  * account has a participant in the room. Counts are of active participants. `lastVisibleAt`: the creation time of the
  * newest message the reader may see. `reading`: present exactly when the reader's account has an active person in the
  * room. */
final case class RoomSummary(
  room: Room,
  member: Boolean,
  people: Int,
  agents: Int,
  peopleOnline: Int,
  agentsOnline: Int,
  lastVisibleAt: Option[Instant],
  reading: Option[Reading]
)

/** A pull recorded on its participant: the participant as it is after that, and the room head its acknowledgement was
  * clamped to, which the same answer reports as `next`. */
final case class Seen(participant: Participant, head: Int)

/** A stored post: the message and what its post reported to the sender. */
final case class StoredPost(message: Message, outlooks: Vector[RecipientOutlook])

/** What one room's sweep did: messages and left participants deleted by retention, active participants marked as left
  * for absence. */
final case class Expired(messages: Int, participants: Int, absent: Int) {
  def +(other: Expired): Expired = Expired(messages + other.messages, participants + other.participants, absent + other.absent)
  def changed: Boolean = messages > 0 || participants > 0 || absent > 0
}
object Expired {
  val none: Expired = Expired(0, 0, 0)
}

/** How the search index names the source of a message, so that sources of equal score are ordered by room and by
  * numeric sequence (F5): the library orders ties by the base64url form of the id's UTF-8 bytes, compared byte by byte
  * (the databases are `C.UTF-8`). The id is the room, one digit per character padded to the longest room id, then the
  * sequence in a fixed number of digits, all in the base of [[Digits]]: every three-byte group of such an id encodes to
  * four letters, whose order is the order of the bytes, and the id's fixed length keeps every group aligned. A hidden
  * message therefore moves no visible one past another, across a digit boundary too. */
object SearchSource {
  /** Bytes whose three-byte groups, whatever their order, encode to letters only (A-Z, a-z), in ascending order. */
  private val Digits = "!$%&()*,012@ABDEFHIJLPQRTUVXYZabdefhijlpqr"
  /** The characters of a room id in byte order; a room id's digit is one more than its character's index, 0 pads. */
  private val RoomChars = "-.0123456789_abcdefghijklmnopqrstuvwxyz"
  private val RoomWidth = 63
  /** 42^6 is above the largest sequence (i32). */
  private val SeqWidth = 6
  private val Base = Digits.length
  /** 69 digits: 23 groups of three bytes. */
  val Length: Int = RoomWidth + SeqWidth
  private def invalid: Nothing = throw new IllegalStateException("search index invariant: a source id that names no message")

  def id(room: String, seq: Int): String = {
    if (room.isEmpty || room.length > RoomWidth || seq < 0) throw new IllegalArgumentException("a source of a message of a valid room")
    val roomDigits = room.map { c => val at = RoomChars.indexOf(c); if (at < 0) throw new IllegalArgumentException("a room id character"); Digits(at + 1) }
    val seqDigits = (0 until SeqWidth).foldLeft((List.empty[Char], seq.toLong)) { case ((out, rest), _) => (Digits((rest % Base).toInt) :: out, rest / Base) }._1
    roomDigits + Digits(0).toString * (RoomWidth - room.length) + seqDigits.mkString
  }
  /** The room and sequence of a source id this store wrote. */
  def parse(id: String): (String, Int) = {
    if (id.length != Length) invalid
    val room = id.take(RoomWidth).takeWhile(_ != Digits(0)).map { d => val at = Digits.indexOf(d); if (at < 1 || at > RoomChars.length) invalid; RoomChars(at - 1) }
    val seq = id.drop(RoomWidth).foldLeft(0L) { (value, d) => val at = Digits.indexOf(d); if (at < 0) invalid; value * Base + at }
    if (room.isEmpty || seq > Int.MaxValue) invalid
    (room, seq.toInt)
  }
}

/** Storage primitives. They hold no rule of the service except the two visibility predicates of [[Message]], which a
  * store evaluates inside its own queries. Every primitive that returns messages returns each with its recipients as
  * one state of the store, whatever commits meanwhile. A store refuses a write that breaks one of its invariants (an
  * unknown room or participant, a second participant of one owner and session key in a room, a second person of one
  * owner in a room, a second active holder of one handle, a participant whose kind does not match its columns, a
  * sequence other than the room head plus one, a second message of one sender and request id, a message whose columns
  * do not match its kind) by throwing. */
trait ChatTransaction {
  /** The account system in this transaction, through which a caller is read again ([[blabber.domain.Caller.current]]):
    * a caller's standing is judged in the state of the store that this transaction reads and writes, as that state is
    * when the judgement is asked. It therefore follows every wait the transaction has made until then ([[lockRoom]],
    * [[lockOrCreateRoom]], [[lockParticipants]]), includes what committed during those waits, and includes nothing of
    * an unfinished transaction. It is made anew each time it is asked. The transaction is atomic with it as with any of
    * its reads: when `work` fails on a refusal, nothing of the transaction is kept. */
  def standing: CallerStanding
  def room(id: String): Option[Room]
  /** The room, locked against every other `lockRoom` and `lockOrCreateRoom` of it until the transaction ends. */
  def lockRoom(id: String): Option[Room]
  /** Locks the rows of the participants `ids` (in the order of their ids) against every other write of them until the
    * transaction ends: what an operation writes of a participant is locked before the caller's standing is judged, so
    * that no wait for a participant's row comes after the judgement. */
  def lockParticipants(ids: Vector[Long]): Unit
  /** As [[lockRoom]], creating the room (no topic, head 0, not archived) when it is absent. */
  def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room
  /** Every room id, in order. */
  def roomIds: Vector[String]
  /** The rooms `reader` may read (every room when `reader.anyRoom`, otherwise those in which its account has a
    * participant, active or left), by id, with what the room list shows of each; one state of the store. `lastVisibleAt`
    * and the counts of [[Reading]] follow [[Message.visibleTo]]; a participant counts as online when it was seen at
    * or after `onlineSince`; unread counts stop at `unreadCap`. */
  def rooms(reader: Reader, onlineSince: Instant, unreadCap: Int): Vector[RoomSummary]
  def setTopic(room: String, topic: String): Unit
  def setArchived(room: String, archived: Option[Archive]): Unit

  /** Active and left participants of the room, in creation order. */
  def participants(room: String): Vector[Participant]
  def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant]
  /** The participant of kind Human of the owner in the room, active or left. */
  def person(room: String, owner: String): Option[Participant]
  def insertParticipant(participant: NewParticipant): Participant
  /** Makes the agent participant active with the given description and returns it as it is after that. Its activity is
    * set only when one is given; its acknowledged sequence is never touched: a pull, which holds no room lock, may
    * have recorded both since the caller read the participant. */
  def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant
  /** Makes the person participant active since `at` with the given display name and description; the read mark and the
    * last-seen time are kept. */
  def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant
  /** Records that a live tab of the active person reports the room at `at`: its report time and its last sight become
    * `at`, unless a report after `unlessAfter` is recorded already; the room head when it was recorded, empty otherwise. */
  def touch(id: Long, at: Instant, unlessAfter: Instant): Option[Int]
  /** Ends the person's report (no live tab shows the room any more), leaving its last sight; the room head when a report
    * was recorded, empty otherwise. */
  def withdraw(id: Long): Option[Int]
  def leave(id: Long, at: Instant): Unit
  /** Records a pull of an active participant: it acknowledges `after`, never backwards and never beyond the head of
    * its room, read by the same statement and returned with it, and the reported activity when one is given (only a
    * pull's first read gives one). The participant as it is after that, and as it stays
    * until the transaction ends (nothing else can change it meanwhile); empty when it is not active (any more). Takes no
    * lock on the room. */
  def seen(id: Long, after: Int, at: Instant, activity: Option[Activity]): Option[Seen]
  /** Moves the acknowledged sequence of an active participant forward to `seq`, never backwards and never beyond the
    * head of its room, in one statement; the value afterwards, or empty when it is not active. */
  def markRead(id: Long, seq: Int): Option[Int]

  def message(room: String, seq: Int): Option[Message]
  def postByRequest(senderId: Long, requestId: String): Option[StoredPost]
  /** Stores the message with the outlooks its post reports and advances the room head to its sequence, which must be
    * the head plus one. */
  def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit
  /** The newest `limit` messages above `after` and not above `head` that are [[Message.deliverableTo]] the participant,
    * with `head` as the answer's head: what commits above it later is neither returned nor passed. Empty when the room
    * is gone. */
  def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending]
  /** The messages of `page` that are [[Message.visibleTo]] the reader, at most `limit`, oldest first, with the room head.
    * Empty when the room does not exist or the reader may not read it (no participant, active or left, of its account,
    * unless `reader.anyRoom`): membership, messages and head are one state of the store. */
  def history(room: String, reader: Reader, page: HistoryPage, limit: Int): Option[HistoryRead]
  /** The room when the reader may read it, under the same condition as [[history]]. */
  def readable(room: String, reader: Reader): Option[Room]
  /** Every room the reader may read, under the same condition as [[history]], with its head; one state of the store. */
  def readableRooms(reader: Reader): Map[String, Int]
  /** The room and its participants in creation order, under the same condition and as one state of the store. */
  def roster(room: String, reader: Reader): Option[(Room, Vector[Participant])]
  /** The message when the reader may read its room and see it, under the predicates of [[history]] (membership and
    * [[Message.visibleTo]]), evaluated by one statement. */
  def visibleMessage(room: String, seq: Int, reader: Reader): Option[Message]
  /** The rooms in which the account has a participant, active or left, each with whether it is archived; one state of
    * the store. */
  def memberRooms(account: String): Map[String, Boolean]
  /** The Chat messages of the room with a sequence above `after`, of the sender account when one is given, oldest first,
    * at most `limit`. */
  def chatMessages(room: String, sender: Option[String], after: Int, limit: Int): Vector[Message]

  /** Stores the projection in the search index, replacing what the index held for its source. */
  def indexSource(source: SourceProjection): Unit
  /** Removes every row the search index holds for the source; nothing for a source it does not hold. */
  def purgeSource(id: String): Unit
  /** The Chat messages whose body has at least `bytes` UTF-8 bytes, in no particular order. */
  def chatMessagesOf(bytes: Int): Vector[Message]
  /** One page of the search index for the query: hits, total and pending of one state of the store. */
  def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage
  /** The search index's check of a hit at delivery, on the state of the store when the check is made: whether the hit,
    * as the index holds it, is still visible to the query's principals, its source's owners still indexed. */
  def deliverable(query: RetrievalQuery, hit: RetrievalHit): Boolean

  /** Marks as left at `at` the room's active participants whose last sight (the later of the last-seen time and the time
    * they became active) is before `seenBefore`; how many. */
  def absent(room: String, seenBefore: Instant, at: Instant): Int
  /** Deletes the room's messages created before `cutoff`, with every row the search index holds for them, and its
    * participants that left before `cutoff`. A remaining message keeps the owner, handle and agent of a sender or
    * recipient that is deleted. */
  def expire(room: String, cutoff: Instant): Expired
}
