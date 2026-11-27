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

/** The newest messages of one read, oldest first, and how many older ones the limit left out. */
final case class Pending(messages: Vector[Message], omitted: Int)

/** What one room's retention sweep deleted. */
final case class Expired(messages: Int, participants: Int)

/** Storage primitives. They hold no rule of the service except the two visibility predicates of [[Message]], which a
  * store evaluates inside its own queries. A store refuses a write that breaks one of its invariants (an unknown room
  * or participant, a second participant of one owner and session key in a room, a second active holder of one handle,
  * a sequence other than the room head plus one, a second message of one sender and request id) by throwing. */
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
  /** Makes the participant active with the given description. */
  def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Activity, seenAt: Instant): Unit
  def leave(id: Long, at: Instant): Unit
  /** Records a pull of an active participant: the acknowledged sequence never decreases. False when the participant
    * is not active (any more). */
  def seen(id: Long, ackedSeq: Int, at: Instant, activity: Activity): Boolean

  def message(room: String, seq: Int): Option[Message]
  def messageByRequest(senderId: Long, requestId: String): Option[Message]
  /** Stores the message and advances the room head to its sequence, which must be the head plus one. */
  def appendMessage(message: Message, requestId: Option[String]): Unit
  /** The newest `limit` messages with `after < seq <= head` that are [[Message.deliverableTo]] the participant. */
  def pending(participant: Participant, after: Int, head: Int, limit: Int): Pending
  /** The newest `limit` messages with `seq < before` (no upper bound when empty), oldest first: all of them when
    * `owner` is empty, otherwise those [[Message.visibleToAccount]]. */
  def history(room: String, owner: Option[String], before: Option[Int], limit: Int): Vector[Message]

  /** Deletes the room's messages created before `cutoff`, then its participants that left before `cutoff` and are
    * neither sender nor recipient of a remaining message. */
  def expire(room: String, cutoff: Instant): Expired
}
