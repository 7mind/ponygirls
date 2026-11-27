package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.time.Instant
import scala.collection.immutable.SortedMap

/** The hand-written in-memory store: one transaction at a time over an immutable state that a failing transaction
  * leaves untouched. It refuses the writes the PostgreSQL schema refuses. Tests and local experiments only: nothing
  * survives the process. */
final class MemoryChatStore extends ChatStore {
  import MemoryChatStore.*
  private var state = State(Map.empty, SortedMap.empty, Map.empty, 1L)

  def transaction[A](work: ChatTransaction => A): IO[A] = IO.blocking(synchronized {
    val transaction = new Transaction(state)
    val result = work(transaction)
    state = transaction.state
    result
  })
}

object MemoryChatStore {
  private final case class Stored(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook])
  private final case class State(
    rooms: Map[String, Room],
    participants: SortedMap[Long, Participant],
    messages: Map[String, SortedMap[Int, Stored]],
    nextParticipant: Long
  )

  private def refuse(invariant: String): Nothing = throw new IllegalStateException("memory store invariant: " + invariant)

  private final class Transaction(var state: State) extends ChatTransaction {
    private def existingRoom(id: String): Room = state.rooms.getOrElse(id, refuse("unknown room"))
    private def existingParticipant(id: Long): Participant = state.participants.getOrElse(id, refuse("unknown participant"))
    private def stored(room: String): SortedMap[Int, Stored] = state.messages.getOrElse(room, SortedMap.empty)
    private def update(participant: Participant): Unit = {
      val others = state.participants.values.filter(p => p.room == participant.room && p.id != participant.id)
      if (participant.active && others.exists(p => p.active && p.handle == participant.handle)) refuse("active handle taken")
      if (participant.sessionKey != participant.agent.sessionKey) refuse("session key is not the agent's")
      state = state.copy(participants = state.participants.updated(participant.id, participant))
    }

    def room(id: String): Option[Room] = state.rooms.get(id)
    def lockRoom(id: String): Option[Room] = room(id)
    def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room = room(id).getOrElse {
      if (!id.matches(Syntax.RoomId) || retentionDays < 1) refuse("room shape")
      val created = Room(id, "", retentionDays, 0, createdBy, createdAt)
      state = state.copy(rooms = state.rooms.updated(id, created))
      created
    }
    def rooms(owner: Option[String]): Vector[Room] = state.rooms.values.toVector
      .filter(room => owner.forall(o => state.participants.values.exists(p => p.room == room.id && p.owner == o)))
      .sortBy(_.id)
    def setTopic(room: String, topic: String): Unit =
      state = state.copy(rooms = state.rooms.updated(room, existingRoom(room).copy(topic = topic)))

    def participants(room: String): Vector[Participant] = state.participants.values.filter(_.room == room).toVector
    def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant] =
      state.participants.values.find(p => p.room == room && p.owner == owner && p.sessionKey == sessionKey)
    def insertParticipant(participant: NewParticipant): Participant = {
      existingRoom(participant.room)
      if (participantBySession(participant.room, participant.owner, participant.sessionKey).nonEmpty) refuse("session key taken")
      val created = Participant(state.nextParticipant, participant.room, participant.owner, participant.nick, participant.kind,
        participant.agent, participant.sessionKey, participant.about, ParticipantState.Active, participant.accept,
        participant.ackedSeq, Some(participant.lastSeenAt), Activity.Unknown, None)
      state = state.copy(nextParticipant = state.nextParticipant + 1)
      update(created)
      created
    }
    def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant = {
      val before = existingParticipant(id)
      val after = before.copy(nick = nick, agent = agent, about = about, accept = accept, activity = activity.getOrElse(before.activity),
        lastSeenAt = Some(seenAt), state = ParticipantState.Active, leftAt = None)
      update(after)
      after
    }
    def leave(id: Long, at: Instant): Unit = update(existingParticipant(id).copy(state = ParticipantState.Left, leftAt = Some(at)))
    def seen(id: Long, after: Int, at: Instant, activity: Activity): Option[Participant] = state.participants.get(id).filter(_.active).map { participant =>
      val acknowledged = participant.ackedSeq.max(after.min(existingRoom(participant.room).lastSeq))
      val recorded = participant.copy(ackedSeq = acknowledged, lastSeenAt = Some(at), activity = activity)
      update(recorded)
      recorded
    }

    def message(room: String, seq: Int): Option[Message] = stored(room).get(seq).map(_.message)
    def postByRequest(senderId: Long, requestId: String): Option[StoredPost] =
      state.messages.valuesIterator.flatMap(_.valuesIterator).find(s => s.message.senderId == senderId && s.requestId.contains(requestId))
        .map(s => StoredPost(s.message, s.outlooks))
    def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit = {
      val room = existingRoom(message.room)
      if (room.lastSeq == Int.MaxValue || message.seq != room.lastSeq + 1) refuse("sequence is not the head plus one")
      (message.senderId +: message.to.map(_.participantId)).foreach { id =>
        if (existingParticipant(id).room != room.id) refuse("participant of another room")
      }
      if (message.to.map(_.participantId).distinct.size != message.to.size) refuse("recipient named twice")
      if (requestId.exists(postByRequest(message.senderId, _).nonEmpty)) refuse("request id taken")
      state = state.copy(
        rooms = state.rooms.updated(room.id, room.copy(lastSeq = message.seq)),
        messages = state.messages.updated(room.id, stored(room.id).updated(message.seq, Stored(message, requestId, outlooks))))
    }
    def pending(participant: Participant, after: Int, limit: Int): Option[Pending] = room(participant.room).map { found =>
      val visible = stored(found.id).valuesIterator.map(_.message).filter(m => m.seq > after && m.deliverableTo(participant)).toVector
      Pending(found.lastSeq, visible.takeRight(limit), (visible.size - limit).max(0))
    }
    private def readable(id: String, owner: Option[String]): Option[Room] =
      room(id).filter(found => owner.forall(account => state.participants.values.exists(p => p.room == found.id && p.owner == account)))
    def history(room: String, owner: Option[String], before: Option[Int], limit: Int): Option[Vector[Message]] = readable(room, owner).map { found =>
      stored(found.id).valuesIterator.map(_.message).filter(m => before.forall(m.seq < _) && owner.forall(m.visibleToAccount)).toVector.takeRight(limit)
    }
    def roster(room: String, owner: Option[String]): Option[(Room, Vector[Participant])] = readable(room, owner).map(found => found -> participants(found.id))

    def expire(room: String, cutoff: Instant): Expired = {
      val (old, kept) = stored(room).partition { case (_, s) => s.message.createdAt.isBefore(cutoff) }
      val gone = state.participants.values.filter(p => p.room == room && p.leftAt.exists(_.isBefore(cutoff))).map(_.id).toSet
      state = state.copy(messages = state.messages.updated(room, kept), participants = state.participants.filterNot { case (id, _) => gone(id) })
      Expired(old.size, gone.size)
    }
  }
}
