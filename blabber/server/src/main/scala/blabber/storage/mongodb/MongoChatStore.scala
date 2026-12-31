package blabber.storage.mongodb

import blabber.domain.*
import blabber.storage.*
import cats.effect.IO
import com.mongodb.client.model.{Filters, Projections, Sorts}
import java.time.Instant
import java.util.regex.Pattern
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.{RetrievalHit, RetrievalPage, RetrievalQuery, RetrievalReads, RetrievalUnit, SourceProjection}
import ponygirls.retrieval.mongodb.MongoRetrieval
import scala.util.control.NonFatal

/** Chat and its search projections in the same MongoDB transaction. Account standing uses the same snapshot. */
final class MongoChatStore(store: MongoStore, retrieval: MongoRetrieval, standingIn: ReadUnit => CallerStanding) extends ChatStore {
  import MongoChatStore.*
  def transaction[A](work: ChatTransaction => A): IO[A] = IO.blocking(store.write { view =>
    new Transaction(view, retrieval.on(view), standingIn(view)).run(work)
  })
  def read[A](work: ChatReads => A): IO[A] = IO.blocking(store.read { view =>
    work(new Reads(view, retrieval.reads(view), standingIn(view)))
  })
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
}

object MongoChatStore {
  import ChatDocuments.{Messages, Participants, Rooms, Layouts, ParticipantCounter, messageId, post}
  import Filters.{and, eq as equal, gt, gte, lt, lte, ne as notEqual, or, size}

  private val MessageIndexes = List(index("sequence", "room", "seq"), index("due", "room", "createdAt"), index("request", "sender.id", "requestId"))
  private val ParticipantIndexes = List(index("room", "room", "id"), index("owner", "owner", "room"))
  private def index(name: String, fields: String*): Index = Index(name, Doc(fields.map(_ -> Doc.int(1))*), unique = false)
  private[mongodb] val Collections = List(Rooms -> Nil, Participants -> ParticipantIndexes, Messages -> MessageIndexes, Layouts -> Nil)

  private def refuse(invariant: String): Nothing = throw new IllegalStateException("store invariant: " + invariant)
  private val Chat = equal("kind", MessageKind.Chat.toString)
  private val Public = size("to", 0)
  private val Oldest = Sorts.ascending("seq")
  private val Newest = Sorts.descending("seq")
  private val IdOnly = Projections.include("_id")
  private def inRoom(room: String): Bson = equal("room", room)
  private def forAccount(room: String, owner: String): Bson = and(inRoom(room), equal("owner", owner))
  private def visible(reader: Reader): Bson =
    if (reader.othersDirect) Query.all.filter else or(Public, equal("actor", reader.account), equal("to.owner", reader.account))

  /** A handle of the owner among the outlooks of a post: the owner, then the separator or the end ([[Handle.ownerOf]]). */
  private def reported(owner: String): Bson =
    Filters.regex("outlooks.handle", s"^${Pattern.quote(owner)}(${Pattern.quote(Handle.Separator)}|$$)")
  private[mongodb] def names(view: ReadUnit, id: String): Boolean =
    view.in(Rooms).first(Query(or(equal("createdBy", id), equal("archive.by", id))).projected(IdOnly)).nonEmpty ||
      view.in(Participants).first(Query(equal("owner", id)).projected(IdOnly)).nonEmpty ||
      view.in(Messages).first(Query(or(equal("actor", id), equal("to.owner", id), reported(id))).projected(IdOnly)).nonEmpty

  private class Reads(view: ReadUnit, retrieval: RetrievalReads, callerStanding: CallerStanding) extends ChatReads {
    protected def checked[A](work: => A): A = work
    def standing: CallerStanding = captured => checked(callerStanding.of(captured))
    protected def existingRoom(id: String): Room = room(id).getOrElse(refuse("unknown room"))
    protected def participant(id: Long): Option[Participant] = view.in(Participants).get(id.toString).map(ChatDocuments.participant)
    protected def members(account: String): Vector[String] = checked(view.in(Participants)
      .all(Query(equal("owner", account)).projected(Projections.include("room"))).map(Stored(Participants, _).text("room")).distinct.sorted)
    private def member(room: String, account: String): Boolean = view.in(Participants).first(Query(forAccount(room, account)).projected(IdOnly)).nonEmpty
    private def accessible(reader: Reader): Vector[String] = if (reader.anyRoom) roomIds else members(reader.account)
    def readable(id: String, reader: Reader): Option[Room] = checked(room(id).filter(found => reader.anyRoom || member(found.id, reader.account)))
    def readableRooms(reader: Reader): Map[String, Int] = checked(accessible(reader).map(id => id -> existingRoom(id).lastSeq).toMap)
    def room(id: String): Option[Room] = checked(view.in(Rooms).get(id).map(ChatDocuments.room))
    def roomIds: Vector[String] = checked(view.in(Rooms).all(Query.all.projected(IdOnly).sorted(Sorts.ascending("_id"))).map(Stored(Rooms, _).id))

    def rooms(reader: Reader, onlineSince: Instant, unreadCap: Int): Vector[RoomSummary] = checked {
      accessible(reader).map { id =>
        val found = existingRoom(id)
        val present = participants(id)
        val active = present.filter(_.active)
        def count(kind: ParticipantKind, online: Boolean): Int =
          active.count(p => p.kind == kind && (!online || (if (kind == ParticipantKind.Human) p.reportedAt else p.lastSeenAt).exists(!_.isBefore(onlineSince))))
        val scope = and(inRoom(id), visible(reader))
        val messages = view.in(Messages)
        val last = messages.first(Query(scope).sorted(Newest).projected(Projections.include("createdAt"))).map(Stored(Messages, _).instant("createdAt"))
        def capped(filter: Bson): Int = if (unreadCap <= 0) 0 else messages.all(Query(filter).projected(IdOnly).limited(unreadCap)).size
        val reading = active.find(p => p.kind == ParticipantKind.Human && p.owner == reader.account).map { person =>
          val unread = and(scope, Chat, gt("seq", person.ackedSeq), notEqual("sender.id", person.id))
          Reading(person.ackedSeq, capped(unread), capped(and(unread, equal("to.id", person.id))))
        }
        RoomSummary(found, present.exists(_.owner == reader.account), count(ParticipantKind.Human, online = false), count(ParticipantKind.Agent, online = false),
          count(ParticipantKind.Human, online = true), count(ParticipantKind.Agent, online = true), last, reading)
      }
    }
    def participants(room: String): Vector[Participant] = checked(view.in(Participants).all(Query(inRoom(room)).sorted(Sorts.ascending("id"))).map(ChatDocuments.participant))
    def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant] = checked(
      view.in(Participants).first(Query(and(forAccount(room, owner), equal("sessionKey", sessionKey)))).map(ChatDocuments.participant))
    def person(room: String, owner: String): Option[Participant] = checked(
      view.in(Participants).first(Query(and(forAccount(room, owner), equal("kind", ParticipantKind.Human.toString)))).map(ChatDocuments.participant))
    def message(room: String, seq: Int): Option[Message] = checked(view.in(Messages).get(messageId(room, seq)).map(post(_).message))
    def postByRequest(senderId: Long, requestId: String): Option[StoredPost] = checked {
      view.in(Messages).first(Query(and(equal("sender.id", senderId), equal("requestId", requestId)))).map { doc =>
        val found = post(doc)
        StoredPost(found.message, found.outlooks)
      }
    }
    private def select(filter: Bson, sort: Bson, limit: Int): Vector[Message] =
      if (limit <= 0) Vector.empty else view.in(Messages).all(Query(filter).sorted(sort).limited(limit)).map(post(_).message)
    def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = checked {
      room(participant.room).map { found =>
        val admission = if (participant.accept == Accept.Room) Query.all.filter else equal("actor", participant.owner)
        val filter = and(inRoom(found.id), gt("seq", after), lte("seq", head), notEqual("sender.id", participant.id),
          or(Public, equal("to.id", participant.id)), admission)
        val kept = select(filter, Newest, limit).reverse
        val missed = if (kept.size < limit) 0 else Math.toIntExact(view.in(Messages).count(filter, None)) - kept.size
        Pending(head, kept, missed)
      }
    }
    def history(room: String, reader: Reader, page: HistoryPage, limit: Int): Option[HistoryRead] = checked {
      readable(room, reader).map { found =>
        val scope = and(inRoom(found.id), visible(reader))
        page match {
          case HistoryPage.Newest => HistoryRead(found.lastSeq, select(scope, Newest, limit).reverse, more = false)
          case HistoryPage.Before(seq) => HistoryRead(found.lastSeq, select(and(scope, lt("seq", seq)), Newest, limit).reverse, more = false)
          case HistoryPage.After(seq) =>
            val filter = and(scope, gt("seq", seq))
            val rows = select(filter, Oldest, limit)
            val more = rows.size == limit && view.in(Messages).first(Query(and(filter, gt("seq", rows.lastOption.fold(seq)(_.seq)))).projected(IdOnly)).nonEmpty
            HistoryRead(found.lastSeq, rows, more)
        }
      }
    }
    def roster(room: String, reader: Reader): Option[(Room, Vector[Participant])] = readable(room, reader).map(found => found -> participants(found.id))
    def visibleMessage(room: String, seq: Int, reader: Reader): Option[Message] =
      readable(room, reader).flatMap(found => message(found.id, seq)).filter(_.visibleTo(reader))
    def memberRooms(account: String): Map[String, Boolean] = checked(members(account).map(id => id -> existingRoom(id).archived.nonEmpty).toMap)
    def chatMessages(room: String, sender: Option[String], after: Int, limit: Int): Vector[Message] = checked(
      select(and((Vector(inRoom(room), Chat, gt("seq", after)) ++ sender.map(equal("actor", _)))*), Oldest, limit))
    def chatMessagesOf(bytes: Int): Vector[Message] = checked(view.in(Messages).all(Query(and(Chat, gte("bodyBytes", bytes)))).map(post(_).message))
    def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = checked(retrieval.search(query, vector))
    def deliverable(query: RetrievalQuery, hit: RetrievalHit): Boolean = checked(retrieval.visible(query, hit))
  }

  private final class Transaction(view: WriteUnit, retrieval: RetrievalUnit, callerStanding: CallerStanding) extends Reads(view, retrieval, callerStanding) with ChatTransaction {
    private var failed: Option[Throwable] = None
    // A local refusal does not necessarily abort the server transaction. Never let a callback that catches it commit.
    def run[A](work: ChatTransaction => A): A = {
      val result = work(this)
      failed.foreach(throw _)
      result
    }
    override protected def checked[A](work: => A): A = {
      failed.foreach(throw _)
      try work catch {
        // Standing can report a rejected configuration reload; that is the policy's refusal, not the store's.
        case error: ConfigFault => throw error
        case NonFatal(error) => failed = Some(error); throw error
      }
    }
    private def existingParticipant(id: Long): Participant = participant(id).getOrElse(refuse("unknown participant"))
    private def put(collection: String, entries: Long, document: BsonDocument): Unit = {
      view.admit(1, entries)
      view.in(collection).put(document)
    }
    private val RoomEntries = 1L
    private val ParticipantEntries = 1L + ParticipantIndexes.size
    private val MessageEntries = 1L + MessageIndexes.size
    private def putRoom(room: Room): Unit = put(Rooms, RoomEntries, ChatDocuments.room(room))
    private def validate(p: Participant): Unit = {
      RowChecks.participant(p).foreach(refuse)
      val others = and(forAccount(p.room, p.owner), notEqual("id", p.id))
      def taken(filter: Bson): Boolean = view.in(Participants).first(Query(and(others, filter)).projected(IdOnly)).nonEmpty
      if (p.active && taken(and(equal("state", ParticipantState.Active.toString), equal("nick", p.nick)))) refuse("active handle taken")
      if (p.kind == ParticipantKind.Human && taken(equal("kind", ParticipantKind.Human.toString))) refuse("second person")
    }
    private def update(p: Participant): Unit = {
      validate(p)
      put(Participants, ParticipantEntries, ChatDocuments.participant(p))
    }
    // The runtime queues writing units before taking their snapshot, and checks its head at commit across processes.
    def lockRoom(id: String): Option[Room] = room(id)
    def lockParticipants(ids: Vector[Long]): Unit = ()
    def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room = checked {
      room(id).getOrElse {
        RowChecks.room(id, retentionDays).foreach(refuse)
        val created = Room(id, "", retentionDays, 0, createdBy, createdAt, None)
        putRoom(created)
        created
      }
    }
    def setTopic(room: String, topic: String): Unit = checked(putRoom(existingRoom(room).copy(topic = topic)))
    def setArchived(room: String, archived: Option[Archive]): Unit = checked(putRoom(existingRoom(room).copy(archived = archived)))

    def insertParticipant(input: NewParticipant): Participant = checked {
      existingRoom(input.room)
      if (input.sessionKey.exists(key => participantBySession(input.room, input.owner, key).nonEmpty)) refuse("session key taken")
      val counter = view.in(Layouts).get(ParticipantCounter).getOrElse(refuse("missing participant counter"))
      val id = Stored(Layouts, counter).long("next")
      val created = Participant(id, input.room, input.owner, input.nick, input.kind, input.displayName, input.agent, input.sessionKey,
        input.about, ParticipantState.Active, input.accept, input.ackedSeq, input.lastSeenAt, input.activeSince, Activity.Unknown, None, None)
      validate(created)
      val participants = view.in(Participants)
      if (participants.get(id.toString).nonEmpty) refuse("participant counter names an occupied id")
      val next = Math.incrementExact(id)
      view.admit(2, ParticipantEntries + 1)
      participants.insert(ChatDocuments.participant(created))
      view.in(Layouts).put(Doc("_id" -> Doc.text(ParticipantCounter), "next" -> Doc.long(next)))
      created
    }
    def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant = checked {
      val before = existingParticipant(id)
      val after = before.copy(nick = nick, agent = Some(agent), about = about, accept = accept, activity = activity.getOrElse(before.activity),
        lastSeenAt = Some(seenAt), activeSince = seenAt, state = ParticipantState.Active, leftAt = None)
      update(after)
      after
    }
    def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant = checked {
      val before = existingParticipant(id)
      if (before.kind != ParticipantKind.Human) refuse("rejoin requires a person")
      val after = before.copy(displayName = displayName, about = about, activeSince = at, state = ParticipantState.Active, leftAt = None)
      update(after)
      after
    }
    def touch(id: Long, at: Instant, unlessAfter: Instant): Option[Int] = checked {
      participant(id).filter(p => p.active && p.kind == ParticipantKind.Human && !p.reportedAt.exists(_.isAfter(unlessAfter))).map { p =>
        update(p.copy(lastSeenAt = Some(at), reportedAt = Some(at)))
        existingRoom(p.room).lastSeq
      }
    }
    def withdraw(id: Long): Option[Int] = checked {
      participant(id).filter(_.reportedAt.nonEmpty).map { p =>
        update(p.copy(reportedAt = None))
        existingRoom(p.room).lastSeq
      }
    }
    def leave(id: Long, at: Instant): Unit = checked(update(existingParticipant(id).copy(state = ParticipantState.Left, leftAt = Some(at))))
    def seen(id: Long, after: Int, at: Instant, activity: Option[Activity]): Option[Seen] = checked {
      participant(id).flatMap { p =>
        val seen = Acknowledgement(id, after, at, activity).recorded(p, existingRoom(p.room).lastSeq)
        seen.foreach(recorded => update(recorded.participant))
        seen
      }
    }
    def markRead(id: Long, seq: Int): Option[Int] = checked {
      participant(id).filter(_.active).map { p =>
        val marked = Acknowledgement.sequence[Acknowledgement.Read](p.ackedSeq, seq, existingRoom(p.room).lastSeq)
        update(p.copy(ackedSeq = marked))
        marked
      }
    }
    def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit = checked {
      val room = existingRoom(message.room)
      if (room.lastSeq == Int.MaxValue || message.seq != room.lastSeq + 1) refuse("sequence is not the head plus one")
      (message.sender.map(_.participantId).toVector ++ message.to.map(_.participantId)).foreach { id =>
        if (existingParticipant(id).room != room.id) refuse("participant of another room")
      }
      RowChecks.message(message, requestId).foreach(refuse)
      if (requestId.exists(id => message.sender.exists(sender => postByRequest(sender.participantId, id).nonEmpty))) refuse("request id taken")
      view.admit(2, MessageEntries + RoomEntries)
      view.in(Messages).insert(post(message, requestId, outlooks))
      view.in(Rooms).put(ChatDocuments.room(room.copy(lastSeq = message.seq)))
    }
    def indexSource(source: SourceProjection): Unit = checked(retrieval.put(source))
    def indexSources(sources: Vector[SourceProjection]): Unit = checked(retrieval.putAll(sources))
    def purgeSource(id: String): Unit = checked(retrieval.purge(id))
    def absent(room: String, seenBefore: Instant, at: Instant): Int = checked {
      val gone = participants(room).filter(p => p.active && p.activeSince.isBefore(seenBefore) && p.lastSeenAt.forall(_.isBefore(seenBefore)))
      gone.foreach(p => update(p.copy(state = ParticipantState.Left, leftAt = Some(at))))
      gone.size
    }
    // A wide source may occupy many chunk and vector documents. Purge one source per retention unit.
    private val MessagePart = 1
    private val ParticipantPart = Limits.MaxParticipantsPerRoom
    def expire(room: String, cutoff: Instant): ExpiredPart = checked {
      val messages = view.in(Messages)
      val participants = view.in(Participants)
      val before = Doc.instant(cutoff)
      val due = messages.all(Query(and(inRoom(room), lt("createdAt", before))).sorted(Sorts.ascending("createdAt")).limited(MessagePart + 1)
        .projected(Projections.include("seq"))).map(Stored(Messages, _))
      val gone = participants.all(Query(and(inRoom(room), lt("leftAt", before))).limited(ParticipantPart + 1).projected(IdOnly)).map(Stored(Participants, _))
      val oldMessages = due.take(MessagePart)
      val oldParticipants = gone.take(ParticipantPart)
      view.admit(oldMessages.size.toLong + oldParticipants.size, oldMessages.size * MessageEntries + oldParticipants.size * ParticipantEntries)
      oldMessages.foreach { row =>
        purgeSource(SearchSource.id(room, row.int("seq")))
        if (!messages.delete(row.id)) refuse("missing due message")
      }
      oldParticipants.foreach(p => if (!participants.delete(p.id)) refuse("missing due participant"))
      ExpiredPart(oldMessages.size, oldParticipants.size, due.size > MessagePart || gone.size > ParticipantPart)
    }
  }
}
