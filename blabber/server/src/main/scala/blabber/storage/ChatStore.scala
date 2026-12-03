package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.time.Instant
import ponygirls.retrieval.{RetrievalHit, RetrievalPage, RetrievalQuery, SourceProjection}

/** The durable state of the service, whatever keeps it, as units of work, one per call, and one operation that is no
  * general unit, a pull ([[pull]]). `work` is synchronous and runs once. A unit of work is atomic and isolated from the
  * effects of the units that have not ended: what it wrote takes effect together when it ends, every later unit of work
  * reads it, and of a unit that did not take effect none reads anything. A time given in whole milliseconds is stored
  * and read back as given.
  *
  * '''Failures of the store.''' A unit fails with what `work` threw (a refusal of the service, a write the store
  * refuses by its invariants), and then nothing of it exists. Every other failure is the store's own. A store may bound
  * how long one unit lasts and how much it changes (`unit-too-long`, `unit-too-large`) and may fail a unit because
  * another writer committed first (`conflict-with-writer`, after which the unit may be run again): nothing of such a
  * unit exists. Any other failure of the store leaves the outcome unknown, the whole unit or nothing, and a read made
  * right after it may still precede the unit's effect; a store that knows it could not learn the outcome says
  * `outcome-unknown`. The four codes are those of [[ponygirls.storage.StorageFailureClass]]. After an unknown outcome a
  * caller makes again only what the store recognises as the same or what is the same when made twice: a post under
  * its sender and request id ([[ChatReads.postByRequest]]); an attach, a join, a detach, a leave, an archive, an
  * acknowledgement, a retention pass and a projection, each of which finds what the earlier attempt left.
  *
  * '''Bounds.''' What one unit of work changes does not grow with the store, except where a primitive says so: that
  * primitive may then do a part of its work in one unit and says that more is left ([[ChatTransaction.expire]]). */
trait ChatStore {
  /** One unit of work that may write: it takes effect when `work` returns, and nothing of it exists when `work`
    * throws. */
  def transaction[A](work: ChatTransaction => A): IO[A]
  /** One unit of work that only reads: its view has no call that writes and none that excludes another unit. It reads
    * what units of work that ended wrote and nothing of any other unit, each call as [[ChatReads]] states. A store may
    * answer every call of the unit from the same state and need not: where it does not, a later call can see a unit
    * that ended after an earlier call. Where the store can run it so, it does not wait for units that write, nor they
    * for it. It leaves nothing behind, so after any failure it may be run again. */
  def read[A](work: ChatReads => A): IO[A]
  /** One read of a pull: what the room holds for a session's participant above its cursor, and the acknowledgement
    * that goes with it. It is an operation of its own, where [[transaction]] would hide it in a `work` the store
    * cannot see: a store that knows a pull need not run it as a unit of work that may write anything. Its rule is
    * written once, in [[PullRule]], and every store calls it: whose pull it is, when the caller is judged, what is
    * acknowledged and what is delivered.
    *
    * '''The answer.''' The participant is the one of the pull's room, owner and session key. `judge` is called each
    * time the pull is decided: once in every call that the store does not fail before, and again each time a store
    * decides the pull again (below); with the account system as [[ChatReads.standing]] gives it to
    * a unit of work then: before anything of the pull is decided and whatever the pull will find, so that a caller who
    * no longer stands learns nothing of the room; where a store waits for the participant
    * ([[ChatTransaction.lockParticipants]]), after that wait. What `judge` throws fails the pull, and then nothing of
    * the pull exists. The participant and the head of its room are then taken from one state of the store, the
    * answer's state, which is the one the judgement read or a later one. That state holds what every unit of work,
    * and every pull, that ended before the call began wrote: a pull that waits and reads again once a commit was
    * announced depends on it. The answer has that head, and of the messages
    * above `after` and not above that head that are [[blabber.domain.Message.deliverableTo]] the participant as that
    * state has it the newest `limit`, oldest first, with the number of those the limit left out: read as
    * [[ChatReads.pending]] reads them, each with its recipients and all of them with the count in one state of the
    * store, the answer's or a later one. What is stored after the answer's state lies above its head and is neither
    * returned nor passed; what [[ChatTransaction.expire]] deleted between the two states is not returned.
    *
    * '''The acknowledgement''' is decided in the answer's state and from nothing later: the acknowledged sequence
    * becomes the larger of what the participant has when the acknowledgement is written and the smaller of `after`
    * and the answer's head; the sight becomes `at`; the activity becomes the given one, and stays where none is given.
    * A store that writes it in a later state than the answer's writes that smaller value, which the answer's state
    * decided, and never `after`: the head of the room can have moved since, and what lies above the answer's head
    * was neither returned nor passed.
    * It is an acknowledgement as [[ChatTransaction]] states them ("Acknowledgements"): it writes its participant
    * alone, as that participant is when it is written, never backwards and never beyond the head of its room.
    *
    * '''One step for its participant.''' A pull and a unit of work that writes its participant otherwise than by an
    * acknowledgement (an attach of its session, also one that changes no value of the participant; a detach, an
    * archive, the absence sweep, retention's deletion of it) take effect one after the other:
    * that unit reads the pull's acknowledgement, or the pull is decided wholly after that unit, its caller judged and
    * its participant, the head and the messages read as that unit left them or later. So a pull is as if it had been
    * one unit of work at the moment its acknowledgement is written, in everything it reads of its participant: the
    * session it is bound to, whether it is active, what it accepts. A store may read the answer in an earlier state
    * than the one in which it writes the acknowledgement, and write the acknowledgements of several pulls together, as
    * long as it keeps this: where such a unit can have taken effect in between, it decides the pull again in the
    * state in which it writes, `judge` called again ([[PullRule.Decided]]), or fails the pull `conflict-with-writer`.
    * Between the answer's state and the acknowledgement's, then, no unit of work has written the participant
    * otherwise than by an acknowledgement. These can have taken effect: acknowledgements, of this participant or of
    * others; a post, whose message lies above the answer's head and is neither returned nor passed; retention, so
    * that a message it deleted in between can still be in the answer. No client can tell that from a pull that was
    * one unit of work: none of these waits for a pull or is waited for by one where a pull is a unit of work that
    * excludes by a lock (a post or a retention pass takes effect there between a pull's reading of the head and its
    * end), and no answer of a pull depends on an acknowledgement, so pulls show no order among themselves beyond what
    * the paragraph on pulls of one participant says.
    *
    * A unit of work that names the participant ([[ChatTransaction.lockParticipants]]) and writes nothing of it is
    * ordered with a pull where the store excludes by making the later of the two wait: the participant is that
    * unit's until it ends. A store that orders its units where it writes need not order such a unit with a pull,
    * whose answer it may have read before that unit and whose acknowledgement it may write after it. So naming is
    * not what a caller relies on here: a unit of work that answers from a participant's acknowledged state and is to
    * be ordered with that participant's pulls writes the participant, as an attach of its session does
    * ([[ChatTransaction.reattach]]).
    *
    * '''Empty''' when the room has no active participant of that owner and session key: none when the pull reads it,
    * or none any more when the acknowledgement is decided or written (another unit ended the participant
    * meanwhile). Nothing of a pull that answers empty exists: no acknowledgement, no sight, no activity.
    *
    * '''When the call returns''' an answer, its acknowledgement is recorded, as durably as what a unit of work that
    * ended wrote: every unit of work that begins afterwards reads it (the roster and the cursor of a returning session
    * show it, the room list counts by it, and the outlooks of a post and the absence sweep are decided from it). The
    * call returns no earlier; it may wait for the acknowledgements of other pulls to be written with its own.
    *
    * '''Pulls of one participant at the same time''' all take effect, one after another in an order that is the
    * store's and need not be that of their calls or of their answers' states. Afterwards the acknowledged sequence is
    * at least what each of them decided, the sight is the `at` of the one written last, and the activity is the one
    * given last: an activity that only one of them gives therefore stands. A store that cannot order two of them
    * fails one with its `conflict-with-writer`.
    *
    * '''Failures''' are those of a unit of work ([[ChatStore]], "Failures of the store"). After
    * `conflict-with-writer`, `unit-too-long` and `unit-too-large` nothing of the pull exists; any other failure of the
    * store leaves the outcome unknown, the whole acknowledgement or nothing of it, and no answer is given. After any
    * failure a pull may be made again: it finds what the earlier attempt left.
    *
    * '''Cancellation.''' A pull whose caller is cancelled leaves its whole acknowledgement or nothing of it, and never
    * gives an answer whose acknowledgement is not recorded. A store may defer the cancellation until what the pull
    * decided is written. */
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]]
}

/** One read of a pull as the store is asked for it ([[ChatStore.pull]]): the session by its room, the account that owns
  * it and its session key; the cursor `after`, which it acknowledges; how many messages at most; `at`, when the
  * service received the read, in whole milliseconds; the activity the session reports, which only the first read of a
  * pull gives. */
final case class SessionPull(room: String, owner: String, sessionKey: String, after: Int, limit: Int, at: Instant, activity: Option[Activity])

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

/** One read of a room for a participant: a head of the room, the newest deliverable messages above the cursor and
  * not above that head, oldest first, and how many older ones the limit left out. The messages, their recipients and
  * the count are one state of the store; the head is the one the read was given ([[ChatReads.pending]]): a head the
  * room had in that state or an earlier one. */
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

/** What one call of [[ChatTransaction.expire]] deleted: messages and left participants. `more`: something the call was
  * to delete is left, because the store deletes no more of it in one unit of work; the same call in a later unit of
  * work goes on. */
final case class ExpiredPart(messages: Int, participants: Int, more: Boolean)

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
  /** The beginning of the id of every source of the room's messages, and of no other room's: the room's digits with
    * their padding, [[RoomWidth]] bytes, which are whole groups of three. A search gives the prefixes of the rooms it
    * covers as a hint of where its scope lies (`ponygirls.retrieval.RetrievalQuery.under`). */
  def prefix(room: String): String = id(room, 0).take(RoomWidth)
  /** The room and sequence of a source id this store wrote. */
  def parse(id: String): (String, Int) = {
    if (id.length != Length) invalid
    val room = id.take(RoomWidth).takeWhile(_ != Digits(0)).map { d => val at = Digits.indexOf(d); if (at < 1 || at > RoomChars.length) invalid; RoomChars(at - 1) }
    val seq = id.drop(RoomWidth).foldLeft(0L) { (value, d) => val at = Digits.indexOf(d); if (at < 0) invalid; value * Base + at }
    if (room.isEmpty || seq > Int.MaxValue) invalid
    (room, seq.toInt)
  }
}

/** What a unit of work that only reads may ask of the store: the primitives that write nothing and exclude no other
  * unit. They hold no rule of the service except the two visibility predicates of [[Message]], which a store evaluates
  * inside its own queries. Each reads what units of work that ended wrote, in a unit that may write also what that unit
  * itself wrote before, and nothing of any other unit. Each call answers from one state of the store, whatever takes
  * effect meanwhile: a primitive that returns messages returns each with its recipients, a list its entries with their
  * counts, a room or a participant what was read with it. [[standing]] alone may read the parts of one judgement at
  * different states. */
trait ChatReads {
  /** The account system in this unit of work, through which a caller is read again ([[blabber.domain.Caller.current]]):
    * a caller's standing is judged in the state of the store that this unit reads when the judgement is asked; a store
    * may read the parts of one judgement (the credential, its account, the role) at different states. In a unit that
    * may write it follows every exclusion the unit has taken until then ([[ChatTransaction.lockRoom]],
    * [[ChatTransaction.lockOrCreateRoom]], [[ChatTransaction.lockParticipants]]): a unit that was ordered before this
    * one there has ended, and what it wrote is included; nothing of a unit that has not ended is. It is made anew each
    * time it is asked. The unit is atomic with it as with any of its reads: when `work` fails on a refusal, nothing of
    * the unit is kept. */
  def standing: CallerStanding
  def room(id: String): Option[Room]
  /** Every room id, in order. */
  def roomIds: Vector[String]
  /** The rooms `reader` may read (every room when `reader.anyRoom`, otherwise those in which its account has a
    * participant, active or left), by id, with what the room list shows of each; one state of the store. `lastVisibleAt`
    * and the counts of [[Reading]] follow [[Message.visibleTo]]; a participant counts as online when it was seen at
    * or after `onlineSince`; unread counts stop at `unreadCap`. */
  def rooms(reader: Reader, onlineSince: Instant, unreadCap: Int): Vector[RoomSummary]

  /** Active and left participants of the room, in creation order. */
  def participants(room: String): Vector[Participant]
  def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant]
  /** The participant of kind Human of the owner in the room, active or left. */
  def person(room: String, owner: String): Option[Participant]

  def message(room: String, seq: Int): Option[Message]
  def postByRequest(senderId: Long, requestId: String): Option[StoredPost]
  /** The newest `limit` messages above `after` and not above `head` that are [[Message.deliverableTo]] the participant,
    * with `head` as the answer's head: what takes effect above it later is neither returned nor passed. Empty when the
    * room is gone. */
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
    * [[Message.visibleTo]]), as one state of the store. */
  def visibleMessage(room: String, seq: Int, reader: Reader): Option[Message]
  /** The rooms in which the account has a participant, active or left, each with whether it is archived; one state of
    * the store. */
  def memberRooms(account: String): Map[String, Boolean]
  /** The Chat messages of the room with a sequence above `after`, of the sender account when one is given, oldest first,
    * at most `limit`. */
  def chatMessages(room: String, sender: Option[String], after: Int, limit: Int): Vector[Message]

  /** The Chat messages whose body has at least `bytes` UTF-8 bytes, in no particular order. */
  def chatMessagesOf(bytes: Int): Vector[Message]
  /** One page of the search index for the query: hits, total and pending of one state of the store. */
  def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage
  /** The search index's check of a hit at delivery, on the state of the store that this call reads: whether the hit,
    * as the index holds it, is still visible to the query's principals, its source's owners still indexed. Where a
    * store answers every call of a unit from one state, that state is the page's. */
  def deliverable(query: RetrievalQuery, hit: RetrievalHit): Boolean
}

/** One unit of work that may write: the reads of [[ChatReads]], and the primitives that write or that exclude other
  * units. A store refuses a write that breaks one of its invariants (an unknown room or participant, a second
  * participant of one owner and session key in a room, a second person of one owner in a room, a second active holder
  * of one handle, a participant whose kind does not match its columns, a sequence other than the room head plus one, a
  * second message of one sender and request id, a message whose columns do not match its kind, a room whose id or
  * retention is out of shape, a recipient named twice in one message, an acknowledged sequence below zero) by throwing. What a row breaks by itself is
  * stated once for the stores that have no schema to refuse it ([[RowChecks]]).
  *
  * '''Exclusion.''' [[lockRoom]], [[lockOrCreateRoom]] and [[lockParticipants]] order units of work; none of them
  * names how. A store that excludes by a lock holds it until the unit ends, and the later unit waits at its call. A
  * store that cannot make a unit wait fails one of the two with its `conflict-with-writer`, and nothing of that unit
  * exists. Either way a caller reads what it decides from after the call that excludes, never before it.
  *
  * '''Acknowledgements.''' [[seen]], [[markRead]], [[touch]] and [[withdraw]] record what a participant's own client
  * reports of it: how far it has read, when it was seen, what it does. Each writes its participant alone, as that
  * participant is when it is written, and uses a head of the participant's room: one the room had no later than
  * that, so that no acknowledged sequence exceeds the head of its room. The participant and the head are of one
  * state where the unit named the participant before the call ([[lockParticipants]]); without that a store may take
  * the head from an earlier state than the one in which it writes the participant, when another unit held or
  * changed the participant meanwhile. None takes part in the exclusion of the room: holding the room orders a unit
  * neither before nor after an acknowledgement; naming the participant does. An acknowledged sequence only grows,
  * whatever the order in which acknowledgements take effect; a sight and an activity are those of the acknowledgement
  * that took effect last. An acknowledgement is a write of its unit of work as any other, and no store records it
  * later than its unit ends: every later unit of work reads it. The roster and the cursor of a returning session show
  * it, the room list counts by it, and the outlooks of a post, the room list's counts of participants online and the
  * absence sweep are decided from it inside their units of work. The arithmetic of [[seen]] and [[markRead]] is
  * [[Acknowledgement]]'s, written once. A pull's acknowledgement is asked through [[ChatStore.pull]], which says when
  * it is recorded; a store that runs a pull otherwise than as one unit of work writes it by [[seen]] in a unit of work
  * of its own making, as the answer's state decided it ([[PullRule.Decided.written]]). */
trait ChatTransaction extends ChatReads {
  /** The room, for exclusion: of two units of work that call `lockRoom` or [[lockOrCreateRoom]] for the same room, one
    * takes effect after the other and reads, from its call on, what the earlier one left, or one fails with the
    * store's `conflict-with-writer` and nothing of it exists. Empty when the room does not exist: then the call
    * excludes nothing. */
  def lockRoom(id: String): Option[Room]
  /** The participants `ids`, for exclusion: of two units of work that each call it for, or write, a common participant,
    * one takes effect after the other, and what the later one reads of that participant after its call, or decides
    * its write of it against, is what the earlier one left; or one fails with the store's `conflict-with-writer` and
    * nothing of it exists. An id of no participant is named in vain. A caller names here what its operation writes of
    * a participant before it asks for its caller's standing ([[standing]]): where a store excludes by making the later
    * unit wait (it then takes the participants in the order of their ids), no wait for a participant comes after the
    * judgement. This orders units of work. With a pull that a store runs otherwise than as one unit of work, a unit is
    * ordered by what it writes of the participant, not by naming it ([[ChatStore.pull]], "One step"). */
  def lockParticipants(ids: Vector[Long]): Unit
  /** As [[lockRoom]], creating the room (no topic, head 0, not archived) when it is absent: of two units of work that
    * call it for an absent room, one creates the room and the other finds it, or fails with the store's
    * `conflict-with-writer`. */
  def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room
  def setTopic(room: String, topic: String): Unit
  def setArchived(room: String, archived: Option[Archive]): Unit

  def insertParticipant(participant: NewParticipant): Participant
  /** Makes the agent participant active with the given description and returns it as it is after that. Its activity is
    * set only when one is given; its acknowledged sequence is never touched: an acknowledgement ([[seen]]) takes no
    * part in the exclusion of the room, so one may have taken effect, with its activity, since the caller read the
    * participant, and the result is the participant with it. It is a write of the participant that is no
    * acknowledgement whatever it changes, also when every value it is given is the one the participant has: a pull of
    * the session and the unit that calls it take effect one after the other ([[ChatStore.pull]], "One step"). */
  def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant
  /** Makes the person participant active since `at` with the given display name and description; the read mark and the
    * last-seen time are kept. */
  def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant
  /** Records that a live tab of the active person reports the room at `at`: its report time and its last sight become
    * `at`, unless a report after `unlessAfter` is recorded already. When it was recorded it answers a head of the
    * room, as [[seen]] does; empty otherwise. An acknowledgement. */
  def touch(id: Long, at: Instant, unlessAfter: Instant): Option[Int]
  /** Ends the person's report (no live tab shows the room any more), leaving its last sight. When a report was
    * recorded it answers a head of the room, as [[seen]] does; empty otherwise. An acknowledgement. */
  def withdraw(id: Long): Option[Int]
  def leave(id: Long, at: Instant): Unit
  /** Records a pull of an active participant, the write of [[ChatStore.pull]] ([[Acknowledgement]] is its
    * arithmetic): it acknowledges `after`, never backwards and never beyond a head of its room, which is returned
    * with it. Where the unit named the participant before ([[lockParticipants]]), that head is
    * the room's in the state in which the participant is written. Otherwise it is one the room had no later than that:
    * the participant's acknowledged sequence, which another unit raised meanwhile, can then be above the head
    * returned, and is never above the room's. Its sight becomes `at`, and its activity the reported one when one is
    * given (only a pull's first read gives one). The participant as it is after that; from this call to the end of the
    * unit no other unit's change of the participant takes effect, as after [[lockParticipants]] for it. Empty when it
    * is not active (any more). An acknowledgement. A store that writes a pull's acknowledgement in a later unit of
    * work than the one that read the pull's answer gives as `after` what the answer's state decided, the smaller of
    * the pull's cursor and that state's head ([[PullRule.Decided.reach]]). */
  def seen(id: Long, after: Int, at: Instant, activity: Option[Activity]): Option[Seen]
  /** Moves the acknowledged sequence of an active participant forward to `seq`, never backwards and never beyond a
    * head of its room: as for [[seen]], the head of the state in which the participant is written where the unit
    * named the participant before, otherwise one the room had no later than that. The value afterwards, or empty when
    * it is not active. An acknowledgement. */
  def markRead(id: Long, seq: Int): Option[Int]

  /** Stores the message with the outlooks its post reports and advances the room head to its sequence, which must be
    * the head plus one. */
  def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit

  /** Stores the projection in the search index, replacing what the index held for its source. */
  def indexSource(source: SourceProjection): Unit
  /** [[indexSource]] of each of `sources`, in their order, as one call: what the index holds afterwards, and what it
    * refuses, are those of the calls made one after another, and nothing else. A store may ask its index which of the
    * sources it holds as projected already and write the others alone, reading what they need together and not
    * source by source: a caller that projects again what it holds (the projection at start) gives a unit's sources
    * in one call, so that a start costs such a store a read for each batch and not one for each retained message.
    * The caller bounds what one call weighs: the call is made once a batch, or once for each part of a batch whose
    * bodies are heavier together than its bound ([[blabber.retrieval.MessageIndexer.PartBodyBytes]]) or whose
    * projections have more chunks together than one source may have
    * ([[blabber.retrieval.MessageIndexer.PartChunks]]), the parts in the order of the batch, so that neither the
    * caller nor a store holds the projections of a whole batch of the largest bodies or of the smallest chunks at
    * once. Nothing for no source. */
  def indexSources(sources: Vector[SourceProjection]): Unit
  /** Removes every row the search index holds for the source; nothing for a source it does not hold. */
  def purgeSource(id: String): Unit

  /** Marks as left at `at` the room's active participants whose last sight (the later of the last-seen time and the time
    * they became active) is before `seenBefore`; how many. A sight that an acknowledgement records in a unit of work
    * that ends first counts. */
  def absent(room: String, seenBefore: Instant, at: Instant): Int
  /** Deletes the room's messages created before `cutoff`, with every row the search index holds for them, and its
    * participants that left before `cutoff`. A remaining message keeps the owner, handle and agent of a sender or
    * recipient that is deleted. What it deletes grows with the room: a store may delete a part of it in one call, so
    * that no unit of work exceeds the store's bounds, and then answers `more`, having deleted something of it; the call
    * made again in a later unit of work goes on, and with `more` false nothing of it is left. */
  def expire(room: String, cutoff: Instant): ExpiredPart
}
