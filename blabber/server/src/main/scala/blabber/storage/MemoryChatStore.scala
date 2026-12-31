package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.time.Instant
import ponygirls.auth.MemoryMonitor
import ponygirls.retrieval.{MemoryRetrieval, RetrievalHit, RetrievalPage, RetrievalQuery, RetrievalReads, RetrievalUnit, SourceProjection}
import scala.collection.immutable.SortedMap

/** The hand-written in-memory store: one transaction at a time over an immutable state that a failing transaction
  * leaves untouched. It refuses the writes the PostgreSQL schema refuses: what a row breaks by itself through the
  * checks it shares with every store without a schema ([[RowChecks]]), what takes other rows to decide (uniqueness, a
  * room or a participant that exists, the head) by itself. Nothing survives the process. `retrieval`: the shared
  * library's in-memory index (`ponygirls.retrieval.MemoryRetrieval`), the one of the composition at the time of the
  * call: every unit of this store is one unit of it, so a unit that throws leaves neither chat rows nor index rows.
  * `accounts`: the caller's standing, asked by a unit that judges a caller ([[ChatReads.standing]]).
  * `monitor`: the lock of the composition this store is a part of ([[MemoryBlabberStorage]]), under which its units
  * of work run and the account storage's too: units run one at a time, so the judgement, which reads the account rows
  * as they are, and the operation are one step in which nothing else changes the chat state or the accounts.
  *
  * How it keeps [[ChatStore]]: units of work run one at a time, those that only read too, so every exclusion holds
  * without a call (a later unit reads what the earlier one left), a unit reads one state from its first call to its
  * last, and nothing waits for a lock or is refused for another writer. It takes no time and has no bounds: it fails
  * no unit by itself, leaves no outcome unknown and deletes everything `expire` names in one call. A case that needs
  * a store that fails wraps it (the test sources' `FailingChatStore`). */
final class MemoryChatStore private[storage] (monitor: MemoryMonitor, retrieval: () => MemoryRetrieval, accounts: CallerStanding, held: MemoryChatStore.Held) extends ChatStore {
  import MemoryChatStore.*
  private[storage] def this(monitor: MemoryMonitor, retrieval: () => MemoryRetrieval, accounts: CallerStanding) = this(monitor, retrieval, accounts, new MemoryChatStore.Held)
  /** The same chat data over another index handle (another profile): the rows are the ones of this store. */
  private[storage] def over(other: MemoryRetrieval): MemoryChatStore = new MemoryChatStore(monitor, () => other, accounts, held)
  private def state: State = held.state

  def transaction[A](work: ChatTransaction => A): IO[A] = IO.blocking(monitor.unit {
    // The chat unit is one unit of the index: a unit that throws leaves neither chat rows nor index rows.
    var ended = state
    val result = retrieval().unit { index =>
      val transaction = new Transaction(state, index, accounts)
      val result = work(transaction)
      // A write that was refused aborts the unit, also where the work caught the refusal and went on.
      transaction.refused.foreach(throw _)
      ended = transaction.ended
      result
    }
    held.state = ended
    result
  })
  /** Under the lock of the units that write, over the state as it is: every call of the unit answers from that one
    * state. */
  def read[A](work: ChatReads => A): IO[A] = IO.blocking(monitor.unit(retrieval().read(index => work(new Reads(state, index, accounts)))))
  /** Whether chat data names the account id, for a caller that holds the composition's lock, in a unit of work of the
    * composition that is none of this store's (an account unit that asks which identities chat data retains): the
    * chat state as the units that ended left it, read without a unit of this store. True exactly while a room (its
    * creator, whoever archived it), a participant (its owner), a message (its account, the owner of a handle among
    * the outlooks of its post) or a recipient names the id. Refused for a caller that does not hold the lock. */
  private[storage] def owns(id: String): Boolean = {
    if (!monitor.held) throw new IllegalStateException("the chat state was read by a caller that does not hold the storage's monitor")
    state.rooms.valuesIterator.exists(room => room.createdBy == id || room.archived.exists(_.by == id)) ||
      state.participants.valuesIterator.exists(_.owner == id) ||
      state.messages.valuesIterator.exists(_.valuesIterator.exists(stored => stored.message.actor == id || stored.message.to.exists(_.owner == id) ||
        stored.outlooks.exists(outlook => Handle.ownerOf(outlook.handle) == id)))
  }
  /** The rule in one unit of work, as PostgreSQL runs it: one state for the participant, the judgement, the
    * acknowledgement and the messages, and nothing of a pull that answers empty or whose judgement throws. */
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
}

object MemoryChatStore {
  private[storage] final case class Stored(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook])
  /** The chat rows of a store, which its handles over other indexes share. */
  private[storage] final class Held { var state: State = State(Map.empty, SortedMap.empty, Map.empty, 1L) }
  private[storage] final case class State(
    rooms: Map[String, Room],
    participants: SortedMap[Long, Participant],
    messages: Map[String, SortedMap[Int, Stored]],
    nextParticipant: Long
  )

  /** A write that breaks an invariant: of a row by itself ([[RowChecks]], which names it), or one that takes the
    * other rows to decide, which this store keeps itself. */
  private def refuse(invariant: String): Nothing = throw new IllegalStateException("memory store invariant: " + invariant)

  /** The reads over one state: a view with nothing that writes. */
  private class Reads(protected var state: State, protected val index: RetrievalReads, val standing: CallerStanding) extends ChatReads {
    /** A refusal of the store's own invariants; a unit that writes records it ([[Transaction]]). */
    protected def refuse(invariant: String): Nothing = MemoryChatStore.refuse(invariant)
    protected def existingRoom(id: String): Room = state.rooms.getOrElse(id, refuse("unknown room"))
    protected def stored(room: String): SortedMap[Int, Stored] = state.messages.getOrElse(room, SortedMap.empty)
    protected def member(room: String, account: String): Boolean = state.participants.values.exists(p => p.room == room && p.owner == account)
    def readable(id: String, reader: Reader): Option[Room] = room(id).filter(found => reader.anyRoom || member(found.id, reader.account))
    def readableRooms(reader: Reader): Map[String, Int] = roomIds.flatMap(id => readable(id, reader)).map(found => found.id -> found.lastSeq).toMap

    def room(id: String): Option[Room] = state.rooms.get(id)
    def roomIds: Vector[String] = state.rooms.keys.toVector.sorted
    def rooms(reader: Reader, onlineSince: Instant, unreadCap: Int): Vector[RoomSummary] = roomIds.flatMap(id => readable(id, reader)).map { found =>
      val present = participants(found.id)
      val active = present.filter(_.active)
      // A person is online by its live tabs' report, an agent session by its last sight.
      def count(kind: ParticipantKind, online: Boolean): Int =
        active.count(p => p.kind == kind && (!online || (if (kind == ParticipantKind.Human) p.reportedAt else p.lastSeenAt).exists(!_.isBefore(onlineSince))))
      val visible = stored(found.id).valuesIterator.map(_.message).filter(_.visibleTo(reader)).toVector
      val reading = present.find(p => p.active && p.kind == ParticipantKind.Human && p.owner == reader.account).map { person =>
        val unread = visible.filter(m => m.seq > person.ackedSeq && m.kind == MessageKind.Chat && !m.sender.exists(_.participantId == person.id))
        Reading(person.ackedSeq, unread.size.min(unreadCap), unread.count(_.to.exists(_.participantId == person.id)).min(unreadCap))
      }
      RoomSummary(found, member(found.id, reader.account), count(ParticipantKind.Human, online = false), count(ParticipantKind.Agent, online = false),
        count(ParticipantKind.Human, online = true), count(ParticipantKind.Agent, online = true), visible.lastOption.map(_.createdAt), reading)
    }
    def participants(room: String): Vector[Participant] = state.participants.values.filter(_.room == room).toVector
    def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant] =
      state.participants.values.find(p => p.room == room && p.owner == owner && p.sessionKey.contains(sessionKey))
    def person(room: String, owner: String): Option[Participant] =
      state.participants.values.find(p => p.room == room && p.owner == owner && p.kind == ParticipantKind.Human)
    def message(room: String, seq: Int): Option[Message] = stored(room).get(seq).map(_.message)
    def postByRequest(senderId: Long, requestId: String): Option[StoredPost] =
      state.messages.valuesIterator.flatMap(_.valuesIterator).find(s => s.message.sender.exists(_.participantId == senderId) && s.requestId.contains(requestId))
        .map(s => StoredPost(s.message, s.outlooks))
    def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = room(participant.room).map { found =>
      val visible = stored(found.id).valuesIterator.map(_.message).filter(m => m.seq > after && m.seq <= head && m.deliverableTo(participant)).toVector
      Pending(head, visible.takeRight(limit), (visible.size - limit).max(0))
    }
    def history(room: String, reader: Reader, page: HistoryPage, limit: Int): Option[HistoryRead] = readable(room, reader).map { found =>
      val visible = stored(found.id).valuesIterator.map(_.message).filter(_.visibleTo(reader)).toVector
      page match {
        case HistoryPage.Newest => HistoryRead(found.lastSeq, visible.takeRight(limit), more = false)
        case HistoryPage.Before(seq) => HistoryRead(found.lastSeq, visible.filter(_.seq < seq).takeRight(limit), more = false)
        case HistoryPage.After(seq) =>
          val above = visible.filter(_.seq > seq)
          HistoryRead(found.lastSeq, above.take(limit), more = above.size > limit)
      }
    }
    def roster(room: String, reader: Reader): Option[(Room, Vector[Participant])] = readable(room, reader).map(found => found -> participants(found.id))
    def visibleMessage(room: String, seq: Int, reader: Reader): Option[Message] =
      readable(room, reader).flatMap(found => message(found.id, seq)).filter(_.visibleTo(reader))
    def memberRooms(account: String): Map[String, Boolean] =
      roomIds.filter(member(_, account)).map(id => id -> existingRoom(id).archived.nonEmpty).toMap
    def chatMessages(room: String, sender: Option[String], after: Int, limit: Int): Vector[Message] =
      stored(room).valuesIterator.map(_.message).filter(m => m.kind == MessageKind.Chat && m.seq > after && sender.forall(_ == m.actor)).take(limit).toVector

    def chatMessagesOf(bytes: Int): Vector[Message] = state.messages.valuesIterator.flatMap(_.valuesIterator).map(_.message)
      .filter(m => m.kind == MessageKind.Chat && m.body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length >= bytes).toVector
    def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = index.search(query, vector)
    def deliverable(query: RetrievalQuery, hit: RetrievalHit): Boolean = index.visible(query, hit)
  }

  private final class Transaction(start: State, unit: RetrievalUnit, standing: CallerStanding) extends Reads(start, unit, standing) with ChatTransaction {
    /** The state as the unit leaves it. */
    def ended: State = state
    private var failed = Option.empty[Throwable]
    /** The first write this unit had refused, whether or not the work caught it. */
    def refused: Option[Throwable] = failed
    private def noting[A](write: => A): A = try write catch { case error: Throwable => failed = failed.orElse(Some(error)); throw error }
    override protected def refuse(invariant: String): Nothing = noting(super.refuse(invariant))
    private def existingParticipant(id: Long): Participant = state.participants.getOrElse(id, refuse("unknown participant"))
    private def update(participant: Participant): Unit = {
      val others = state.participants.values.filter(p => p.room == participant.room && p.id != participant.id)
      if (participant.active && others.exists(p => p.active && p.handle == participant.handle)) refuse("active handle taken")
      if (participant.kind == ParticipantKind.Human && others.exists(p => p.kind == ParticipantKind.Human && p.owner == participant.owner)) refuse("second person")
      RowChecks.participant(participant).foreach(refuse)
      state = state.copy(participants = state.participants.updated(participant.id, participant))
    }
    def lockRoom(id: String): Option[Room] = room(id)
    // Transactions run one at a time: nothing else holds a row.
    def lockParticipants(ids: Vector[Long]): Unit = ()
    def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room = room(id).getOrElse {
      RowChecks.room(id, retentionDays).foreach(refuse)
      val created = Room(id, "", retentionDays, 0, createdBy, createdAt, None)
      state = state.copy(rooms = state.rooms.updated(id, created))
      created
    }
    def setTopic(room: String, topic: String): Unit =
      state = state.copy(rooms = state.rooms.updated(room, existingRoom(room).copy(topic = topic)))
    def setArchived(room: String, archived: Option[Archive]): Unit =
      state = state.copy(rooms = state.rooms.updated(room, existingRoom(room).copy(archived = archived)))

    def insertParticipant(participant: NewParticipant): Participant = {
      existingRoom(participant.room)
      if (participant.sessionKey.exists(key => participantBySession(participant.room, participant.owner, key).nonEmpty)) refuse("session key taken")
      val created = Participant(state.nextParticipant, participant.room, participant.owner, participant.nick, participant.kind, participant.displayName,
        participant.agent, participant.sessionKey, participant.about, ParticipantState.Active, participant.accept,
        participant.ackedSeq, participant.lastSeenAt, participant.activeSince, Activity.Unknown, None, None)
      state = state.copy(nextParticipant = state.nextParticipant + 1)
      update(created)
      created
    }
    def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant = {
      val before = existingParticipant(id)
      val after = before.copy(nick = nick, agent = Some(agent), about = about, accept = accept, activity = activity.getOrElse(before.activity),
        lastSeenAt = Some(seenAt), activeSince = seenAt, state = ParticipantState.Active, leftAt = None)
      update(after)
      after
    }
    def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant = {
      val after = existingParticipant(id).copy(displayName = displayName, about = about, activeSince = at, state = ParticipantState.Active, leftAt = None)
      update(after)
      after
    }
    def touch(id: Long, at: Instant, unlessAfter: Instant): Option[Int] =
      state.participants.get(id).filter(p => p.active && p.kind == ParticipantKind.Human && !p.reportedAt.exists(_.isAfter(unlessAfter))).map { participant =>
        update(participant.copy(lastSeenAt = Some(at), reportedAt = Some(at)))
        existingRoom(participant.room).lastSeq
      }
    def withdraw(id: Long): Option[Int] = state.participants.get(id).filter(_.reportedAt.nonEmpty).map { participant =>
      update(participant.copy(reportedAt = None))
      existingRoom(participant.room).lastSeq
    }
    def leave(id: Long, at: Instant): Unit = update(existingParticipant(id).copy(state = ParticipantState.Left, leftAt = Some(at)))
    def seen(id: Long, after: Int, at: Instant, activity: Option[Activity]): Option[Seen] = state.participants.get(id).flatMap { participant =>
      // The rule answers nothing for a participant that is not active.
      val seen = Acknowledgement(id, after, at, activity).recorded(participant, existingRoom(participant.room).lastSeq)
      seen.foreach(recorded => update(recorded.participant))
      seen
    }
    def markRead(id: Long, seq: Int): Option[Int] = state.participants.get(id).filter(_.active).map { participant =>
      val marked = Acknowledgement.sequence[Acknowledgement.Read](participant.ackedSeq, seq, existingRoom(participant.room).lastSeq)
      update(participant.copy(ackedSeq = marked))
      marked
    }

    def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit = {
      val room = existingRoom(message.room)
      if (room.lastSeq == Int.MaxValue || message.seq != room.lastSeq + 1) refuse("sequence is not the head plus one")
      (message.sender.map(_.participantId).toVector ++ message.to.map(_.participantId)).foreach { id =>
        if (existingParticipant(id).room != room.id) refuse("participant of another room")
      }
      RowChecks.message(message, requestId).foreach(refuse)
      if (requestId.exists(id => message.sender.exists(sender => postByRequest(sender.participantId, id).nonEmpty))) refuse("request id taken")
      state = state.copy(
        rooms = state.rooms.updated(room.id, room.copy(lastSeq = message.seq)),
        messages = state.messages.updated(room.id, stored(room.id).updated(message.seq, Stored(message, requestId, outlooks))))
    }
    def indexSource(source: SourceProjection): Unit = noting(unit.put(source))
    def indexSources(sources: Vector[SourceProjection]): Unit = sources.foreach(indexSource)
    def purgeSource(id: String): Unit = noting(unit.purge(id))
    def absent(room: String, seenBefore: Instant, at: Instant): Int = {
      val gone = participants(room).filter(p => p.active && p.lastSeenAt.fold(p.activeSince)(seen => if (seen.isAfter(p.activeSince)) seen else p.activeSince).isBefore(seenBefore))
      gone.foreach(p => leave(p.id, at))
      gone.size
    }
    def expire(room: String, cutoff: Instant): ExpiredPart = {
      val (old, kept) = stored(room).partition { case (_, s) => s.message.createdAt.isBefore(cutoff) }
      val gone = state.participants.values.filter(p => p.room == room && p.leftAt.exists(_.isBefore(cutoff))).map(_.id).toSet
      state = state.copy(messages = state.messages.updated(room, kept), participants = state.participants.filterNot { case (id, _) => gone(id) })
      old.keys.foreach(seq => noting(unit.purge(SearchSource.id(room, seq))))
      ExpiredPart(old.size, gone.size, more = false)
    }
  }
}
