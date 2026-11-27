package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.time.Instant

/** The durable state of the service. One `transaction` is atomic and isolated from the effects of unfinished ones;
  * `work` is synchronous, runs once, and its failure leaves the state unchanged. */
trait ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A]
}

final case class NewParticipant(
  room: String,
  owner: String,
  nick: String,
  kind: ParticipantKind,
  agent: AgentInfo,
  sessionKey: String,
  about: String,
  accept: Accept,
  ackedSeq: Int,
  lastSeenAt: Instant
)

/** One read of a room for a participant: the room head, the newest deliverable messages above the cursor, oldest
  * first, and how many older ones the limit left out. All of it is one state of the store. */
final case class Pending(head: Int, messages: Vector[Message], omitted: Int)

/** A stored post: the message and what its post reported to the sender. */
final case class StoredPost(message: Message, outlooks: Vector[RecipientOutlook])

/** What one room's retention sweep deleted. */
final case class Expired(messages: Int, participants: Int)

/** Storage primitives. They hold no rule of the service except the two visibility predicates of [[Message]], which a
  * store evaluates inside its own queries. Every primitive that returns messages returns each with its recipients as
  * one state of the store, whatever commits meanwhile. A store refuses a write that breaks one of its invariants (an
  * unknown room or participant, a second participant of one owner and session key in a room, a second active holder
  * of one handle, a sequence other than the room head plus one, a second message of one sender and request id) by
  * throwing. */
trait ChatTransaction {
  def room(id: String): Option[Room]
  /** The room, locked against every other `lockRoom` and `lockOrCreateRoom` of it until the transaction ends. */
  def lockRoom(id: String): Option[Room]
  /** As [[lockRoom]], creating the room (no topic, head 0) when it is absent. */
  def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room
  /** Every room when `owner` is empty, otherwise the rooms with a participant (active or left) of that owner; by id. */
  def rooms(owner: Option[String]): Vector[Room]
  def setTopic(room: String, topic: String): Unit

  /** Active and left participants of the room, in creation order. */
  def participants(room: String): Vector[Participant]
  def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant]
  def insertParticipant(participant: NewParticipant): Participant
  /** Makes the participant active with the given description and returns it as it is after that. Its activity is
    * set only when one is given; its acknowledged sequence is never touched: a pull, which holds no room lock, may
    * have recorded both since the caller read the participant. */
  def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant
  def leave(id: Long, at: Instant): Unit
  /** Records a pull of an active participant: it acknowledges `after`, never backwards and never beyond the head of
    * its room. The participant as it is after that, and as it stays until the transaction ends (nothing else can
    * change it meanwhile); empty when it is not active (any more). */
  def seen(id: Long, after: Int, at: Instant, activity: Activity): Option[Participant]

  def message(room: String, seq: Int): Option[Message]
  def postByRequest(senderId: Long, requestId: String): Option[StoredPost]
  /** Stores the message with the outlooks its post reports and advances the room head to its sequence, which must be
    * the head plus one. */
  def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit
  /** The head of the participant's room and the newest `limit` messages above `after` that are
    * [[Message.deliverableTo]] the participant. Empty when the room is gone. */
  def pending(participant: Participant, after: Int, limit: Int): Option[Pending]
  /** The newest `limit` messages with `seq < before` (no upper bound when empty), oldest first: all of them when
    * `owner` is empty, otherwise those [[Message.visibleToAccount]]. Empty when the room does not exist or, with an
    * `owner`, holds no participant (active or left) of that owner: membership and messages are one state of the store. */
  def history(room: String, owner: Option[String], before: Option[Int], limit: Int): Option[Vector[Message]]
  /** The room and its participants in creation order, under the same condition and as one state of the store. */
  def roster(room: String, owner: Option[String]): Option[(Room, Vector[Participant])]

  /** Deletes the room's messages created before `cutoff` and its participants that left before `cutoff`. A remaining
    * message keeps the owner, handle and agent of a sender or recipient that is deleted. */
  def expire(room: String, cutoff: Instant): Expired
}
