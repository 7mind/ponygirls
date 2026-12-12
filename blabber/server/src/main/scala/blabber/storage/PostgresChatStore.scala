package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.sql.{Connection, PreparedStatement, ResultSet, Timestamp}
import java.time.Instant
import blabber.auth.Standing
import ponygirls.auth.SharedAccountStorage
import ponygirls.retrieval.{RetrievalHit, RetrievalPage, RetrievalQuery, SourceProjection}
import ponygirls.retrieval.postgres.PostgresRetrieval
import ponygirls.runtime.JdbcDatabase

/** Bound parameters only: no value is ever part of a statement's text. */
private[storage] object Sql {
  final case class TextArray(values: Vector[String])
  def prepared[A](c: Connection, sql: String, values: Seq[Any])(f: PreparedStatement => A): A = {
    val p = c.prepareStatement(sql)
    var arrays = Vector.empty[java.sql.Array]
    try {
      values.zipWithIndex.foreach { case (value, i) => value match {
        case s: String => p.setString(i + 1, s)
        case n: Int => p.setInt(i + 1, n)
        case n: Long => p.setLong(i + 1, n)
        case b: Boolean => p.setBoolean(i + 1, b)
        case t: Instant => p.setTimestamp(i + 1, Timestamp.from(t))
        case TextArray(texts) =>
          val array = c.createArrayOf("text", texts.toArray[AnyRef]); arrays = arrays :+ array; p.setArray(i + 1, array)
        case None => p.setObject(i + 1, null)
        case Some(inner: String) => p.setString(i + 1, inner)
        case Some(inner: Int) => p.setInt(i + 1, inner)
        case Some(inner: Long) => p.setLong(i + 1, inner)
        case Some(inner: Instant) => p.setTimestamp(i + 1, Timestamp.from(inner))
        case other => throw new IllegalArgumentException("unsupported SQL parameter type: " + other.getClass.getName)
      }}
      f(p)
    } finally { arrays.foreach(_.free()); p.close() }
  }
  def update(c: Connection, sql: String, values: Any*): Int = prepared(c, sql, values)(_.executeUpdate())
  def rows[A](c: Connection, sql: String, values: Any*)(f: ResultSet => A): Vector[A] = prepared(c, sql, values) { p =>
    val r = p.executeQuery(); val out = Vector.newBuilder[A]
    try { while (r.next()) out += f(r); out.result() } finally r.close()
  }
}

/** `index`: the shared retrieval library's index of the messages, whose rows are written in the transactions of this
  * store. `standing`: the rule by which a caller is judged; `accounts`: the account system, whose tables are in the
  * same database. A transaction judges a caller from the account reads of its own connection (`accounts.reads`), with
  * every call (no second connection, nothing kept from an earlier call), so the judgement and the operation are one
  * PostgreSQL transaction.
  *
  * How it keeps [[ChatStore]]: a unit of work is one transaction under READ COMMITTED. A statement that only reads
  * (every call of [[ChatReads]] but `standing` is one) reads the state at its own start, so a later statement of a
  * unit can see what ended after an earlier one. A statement that writes a row which another unit holds, or has
  * changed since that start, waits for that unit and applies itself to the row's newest version, while whatever else
  * it reads stays of its start: `seen`, `markRead`, `touch` and `withdraw` then write their participant in a later
  * state than the one whose head of the room they use, unless the unit locked the participant before
  * (`lockParticipants`), which makes the two one state. It excludes by row locks, which the later unit waits for: it
  * never fails a unit `conflict-with-writer`. It bounds neither what a unit changes nor, by itself, how long a unit
  * lasts (the role's statement and lock timeouts fail a unit with the JDBC runtime's failure, which carries no
  * class), so `unit-too-long` and `unit-too-large` never occur. The retirement trigger has its own refusal; other
  * JDBC failures are taken as an unknown outcome. */
final class PostgresChatStore(database: JdbcDatabase, index: PostgresRetrieval, standing: Standing, accounts: SharedAccountStorage) extends ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A] =
    database.transaction(connection => work(PostgresChatStore.on(connection, index, standing, accounts))).adaptError(PostgresTransfer.retirementFailure)
  /** A transaction as `transaction`'s, over a view that has no statement that writes or locks: each call is one
    * statement and so one state (the caller's standing is several); the unit waits for no row lock, and no unit that
    * writes waits for it. */
  def read[A](work: ChatReads => A): IO[A] = database.transaction(connection => work(PostgresChatStore.reads(connection, index, standing, accounts)))
  /** The rule in one transaction, the answer's state being that of the statement that writes the acknowledgement: the
    * statements, their order and their transaction are those the service made of a pull before the port had the
    * operation (the participant, the lock of its row, the caller's standing, the acknowledgement, the messages). A pull
    * that answers empty rolls its transaction back, as its refusal did. */
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
}

object PostgresChatStore {
  import Sql.*

  /** The primitives on a connection whose transaction the caller owns (READ COMMITTED: each statement that only
    * reads is one state of the database, which is why every primitive that returns messages is one statement; what
    * a statement that writes does is in the class's note). */
  def on(connection: Connection, index: PostgresRetrieval, standing: Standing, accounts: SharedAccountStorage): ChatTransaction =
    new Transaction(connection, index, standing.in(accounts.reads(connection)))
  /** The reading primitives alone on such a connection. */
  def reads(connection: Connection, index: PostgresRetrieval, standing: Standing, accounts: SharedAccountStorage): ChatReads =
    new Reads(connection, index, standing.in(accounts.reads(connection)))

  /** The rule of an acknowledgement ([[Acknowledgement]]) for the statements that decide it inside the database: its
    * values are terms of the statement, and what it leaves is rendered into the statement's assignments. */
  private type Term[A] = String
  private given Acknowledgement.Values[Term] with {
    def larger(left: String, right: String): String = s"GREATEST($left,$right)"
    def smaller(left: String, right: String): String = s"LEAST($left,$right)"
    def orKept[A](reported: String, kept: String): String = s"COALESCE($reported,$kept)"
  }
  /** What `seen` assigns: three parameters in this order, the acknowledged cursor, the sight and the activity. */
  private val SeenLeaves = Acknowledgement.left[Term](stored = "p.acked_seq", kept = "p.activity", head = "room.last_seq", after = "?", at = "?", reported = "?")
  /** What `markRead` assigns: one parameter, the mark. */
  private val MarkLeaves = Acknowledgement.sequence[Term](stored = "p.acked_seq", after = "?", head = "(SELECT r.last_seq FROM rooms r WHERE r.id=p.room_id)")

  /** A write that did not change exactly the row it names: the caller's view of the state is wrong. */
  private def refuse(invariant: String): Nothing = throw new IllegalStateException("store invariant: " + invariant)

  private val Kinds = Map(ParticipantKind.Agent -> "agent", ParticipantKind.Human -> "human")
  private val States = Map(ParticipantState.Active -> "active", ParticipantState.Left -> "left")
  private val Accepts = Map(Accept.Room -> "room", Accept.Own -> "own")
  private val Activities = Map(Activity.Unknown -> "unknown", Activity.Busy -> "busy", Activity.Idle -> "idle",
    Activity.IdleNoWake -> "idle-nowake", Activity.IdleBudgetSpent -> "idle-budget-spent", Activity.IdleHeld -> "idle-held",
    Activity.BlockedOnUser -> "blocked-on-user")
  private val MessageKinds = Map(MessageKind.Chat -> "chat", MessageKind.System -> "system")
  private val Events = Map(SystemEvent.Topic -> "topic", SystemEvent.Archived -> "archived", SystemEvent.Unarchived -> "unarchived")
  private def decode[A](names: Map[A, String], stored: String): A =
    names.collectFirst { case (value, name) if name == stored => value }.getOrElse(refuse("unknown stored value"))

  /** The six columns of an agent's self-description, in the order of [[agentValues]]. */
  private val AgentColumns = "agent_username,agent_hostname,agent_harness,agent_session_id,agent_model,agent_effort"
  /** Absent when the row holds none (a person, or a message that no agent sent). */
  private def agent(r: ResultSet): Option[AgentInfo] = Option(r.getString("agent_harness")).map { harness =>
    AgentInfo(r.getString("agent_username"), r.getString("agent_hostname"), harness, r.getString("agent_session_id"), r.getString("agent_model"), r.getString("agent_effort"))
  }
  private def agentValues(agent: Option[AgentInfo]): Seq[Any] = agent match {
    case Some(a) => Seq(a.username, a.hostname, a.harness, a.sessionId, a.model, a.effort)
    case None => Seq.fill(6)(None)
  }

  private[storage] val RoomColumns = "id,topic,retention_days,last_seq,created_by,created_at,archived_at,archived_by"
  /** The room of a row whose room columns carry `prefix`. */
  private def room(r: ResultSet, prefix: String): Room = Room(r.getString(prefix + "id"), r.getString(prefix + "topic"), r.getInt(prefix + "retention_days"),
    r.getInt(prefix + "last_seq"), r.getString(prefix + "created_by"), r.getTimestamp(prefix + "created_at").toInstant,
    Option(r.getTimestamp(prefix + "archived_at")).map(at => Archive(at.toInstant, r.getString(prefix + "archived_by"))))
  private[storage] def room(r: ResultSet): Room = room(r, "")
  /** The room columns of `alias` renamed with the prefix `r_`, for a statement that also selects participant columns. */
  private def prefixedRoom(alias: String): String = RoomColumns.split(',').map(column => s"$alias.$column AS r_$column").mkString(",")

  private[storage] val ParticipantColumns = s"id,room_id,owner,nick,kind,display_name,$AgentColumns,session_key,about,state,accept,acked_seq,last_seen_at,active_since,activity,left_at,reported_at"
  private[storage] def participant(r: ResultSet): Participant = Participant(
    r.getLong("id"), r.getString("room_id"), r.getString("owner"), r.getString("nick"), decode(Kinds, r.getString("kind")), r.getString("display_name"),
    agent(r), Option(r.getString("session_key")), r.getString("about"), decode(States, r.getString("state")), decode(Accepts, r.getString("accept")),
    r.getInt("acked_seq"), Option(r.getTimestamp("last_seen_at")).map(_.toInstant), r.getTimestamp("active_since").toInstant, decode(Activities, r.getString("activity")),
    Option(r.getTimestamp("left_at")).map(_.toInstant), Option(r.getTimestamp("reported_at")).map(_.toInstant))

  /** A row `room` of `rooms` is readable: by every room's reader (the first parameter), or by the owner (the second) of
    * one of its participants, active or left. */
  private val Readable = "(? OR EXISTS (SELECT 1 FROM participants member WHERE member.room_id=room.id AND member.owner=?))"
  private def readableBy(reader: Reader): Seq[Any] = Seq(reader.anyRoom, reader.account)
  /** A message `m` is [[Message.visibleTo]] a reader: a room message, others' direct messages read (the first
    * parameter), or a direct message whose sender's (the second) or a recipient's (the third) account is the reader's. */
  private val Visible = "(NOT m.direct OR ? OR m.sender_owner=? OR EXISTS (SELECT 1 FROM message_recipients r WHERE r.room_id=m.room_id AND r.seq=m.seq AND r.owner=?))"
  private def visible(reader: Reader): Seq[Any] = Seq(reader.othersDirect, reader.account, reader.account)

  private val Outlooks = Map(Outlook.Busy -> "busy", Outlook.Idle -> "idle", Outlook.IdleNoWake -> "idle-nowake", Outlook.BudgetSpent -> "budget-spent",
    Outlook.BudgetRestored -> "budget-restored", Outlook.Held -> "held", Outlook.BlockedOnUser -> "blocked-on-user",
    Outlook.Away -> "away", Outlook.NotAccepting -> "not-accepting", Outlook.Present -> "present", Outlook.Unknown -> "unknown")

  /** A message with its recipients, read by the statement that selects the message. */
  private[storage] val MessageColumns = "m.room_id,m.seq,m.kind,m.event,m.sender_owner,m.sender_id,m.sender_handle,m.sender_kind,m.body,m.reply_to,m.created_at," +
    "m.agent_username,m.agent_hostname,m.agent_harness,m.agent_session_id,m.agent_model,m.agent_effort," +
    Vector("participant_id" -> "recipient_ids", "owner" -> "recipient_owners", "handle" -> "recipient_handles").map { case (column, name) =>
      s"ARRAY(SELECT r.$column FROM message_recipients r WHERE r.room_id=m.room_id AND r.seq=m.seq ORDER BY r.position) AS $name"
    }.mkString(",")
  private def texts(r: ResultSet, column: String): Vector[String] = r.getArray(column).getArray.asInstanceOf[Array[String]].toVector
  private[storage] def message(r: ResultSet): Message = {
    val replyTo = Option(r.getObject("reply_to", classOf[Integer])).map(_.intValue)
    val ids = r.getArray("recipient_ids").getArray.asInstanceOf[Array[java.lang.Long]].toVector.map(_.longValue)
    val recipients = ids.lazyZip(texts(r, "recipient_owners")).lazyZip(texts(r, "recipient_handles")).map(Recipient(_, _, _))
    val sender = Option(r.getObject("sender_id", classOf[java.lang.Long])).map(id => Sender(id.longValue, r.getString("sender_handle"), decode(Kinds, r.getString("sender_kind"))))
    Message(r.getString("room_id"), r.getInt("seq"), decode(MessageKinds, r.getString("kind")), r.getString("sender_owner"), sender, agent(r),
      Option(r.getString("event")).map(decode(Events, _)), recipients, r.getString("body"), replyTo, r.getTimestamp("created_at").toInstant)
  }

  private[storage] def recordedPost(r: ResultSet): StoredPost =
    StoredPost(message(r), texts(r, "outlook_handles").zip(texts(r, "outlooks").map(decode(Outlooks, _))).map(RecipientOutlook(_, _)))

  /** The reads on a connection: a view with no statement that writes or locks. `standing`: the rule over the account
    * reads of this connection, which reads them when a judgement is asked. */
  private class Reads(c: Connection, index: PostgresRetrieval, val standing: CallerStanding) extends ChatReads {
    def room(id: String): Option[Room] = rows(c, s"SELECT $RoomColumns FROM rooms WHERE id=?", id)(PostgresChatStore.room).headOption
    def roomIds: Vector[String] = rows(c, "SELECT id FROM rooms ORDER BY id COLLATE \"C\"")(_.getString("id"))
    def rooms(reader: Reader, onlineSince: Instant, unreadCap: Int): Vector[RoomSummary] = {
      // One statement: every entry and every count of the list are one state of the database.
      val unread = s"""(SELECT count(*) FROM (SELECT 1 FROM messages m WHERE m.room_id=room.id AND m.seq>person.acked_seq AND m.kind='chat'
                         AND m.sender_id IS DISTINCT FROM person.id AND $Visible %s LIMIT ?) counted)"""
      val direct = "AND EXISTS (SELECT 1 FROM message_recipients d WHERE d.room_id=m.room_id AND d.seq=m.seq AND d.participant_id=person.id)"
      rows(c,
        s"""SELECT ${RoomColumns.split(',').map("room." + _).mkString(",")},
              EXISTS (SELECT 1 FROM participants member WHERE member.room_id=room.id AND member.owner=?) AS member,
              counts.people, counts.agents, counts.people_online, counts.agents_online,
              (SELECT m.created_at FROM messages m WHERE m.room_id=room.id AND $Visible ORDER BY m.seq DESC LIMIT 1) AS last_visible_at,
              person.id AS person_id, person.acked_seq AS read_seq,
              ${unread.format("")} AS unread, ${unread.format(direct)} AS unread_direct
            FROM rooms room
            CROSS JOIN LATERAL (SELECT count(*) FILTER (WHERE p.kind='human') AS people, count(*) FILTER (WHERE p.kind='agent') AS agents,
                count(*) FILTER (WHERE p.kind='human' AND p.reported_at>=?) AS people_online,
                count(*) FILTER (WHERE p.kind='agent' AND p.last_seen_at>=?) AS agents_online
              FROM participants p WHERE p.room_id=room.id AND p.state='active') counts
            LEFT JOIN LATERAL (SELECT p.id, p.acked_seq FROM participants p
              WHERE p.room_id=room.id AND p.owner=? AND p.kind='human' AND p.state='active') person ON true
            WHERE $Readable
            ORDER BY room.id COLLATE "C"""",
        (Seq[Any](reader.account) ++ visible(reader) ++ visible(reader) ++ Seq[Any](unreadCap) ++ visible(reader) ++ Seq[Any](unreadCap) ++
          Seq[Any](onlineSince, onlineSince, reader.account) ++ readableBy(reader))*) { r =>
        val reading = Option(r.getObject("person_id")).map(_ => Reading(r.getInt("read_seq"), r.getInt("unread"), r.getInt("unread_direct")))
        RoomSummary(PostgresChatStore.room(r), r.getBoolean("member"), r.getInt("people"), r.getInt("agents"), r.getInt("people_online"), r.getInt("agents_online"),
          Option(r.getTimestamp("last_visible_at")).map(_.toInstant), reading)
      }
    }
    def participants(room: String): Vector[Participant] =
      rows(c, s"SELECT $ParticipantColumns FROM participants WHERE room_id=? ORDER BY id", room)(participant)
    def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant] =
      rows(c, s"SELECT $ParticipantColumns FROM participants WHERE room_id=? AND owner=? AND session_key=?", room, owner, sessionKey)(participant).headOption
    def person(room: String, owner: String): Option[Participant] =
      rows(c, s"SELECT $ParticipantColumns FROM participants WHERE room_id=? AND owner=? AND kind='human'", room, owner)(participant).headOption
    def message(room: String, seq: Int): Option[Message] =
      rows(c, s"SELECT $MessageColumns FROM messages m WHERE m.room_id=? AND m.seq=?", room, seq)(PostgresChatStore.message).headOption
    def postByRequest(senderId: Long, requestId: String): Option[StoredPost] =
      rows(c, s"SELECT $MessageColumns,m.outlook_handles,m.outlooks FROM messages m WHERE m.sender_id=? AND m.request_id=?", senderId, requestId)(recordedPost).headOption
    def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = {
      // One statement: the messages up to the given head (Message.deliverableTo, evaluated by the database), their
      // recipients and the count are one snapshot. A room without a deliverable message is one row without a message.
      val found = rows(c,
        s"""SELECT ? AS head, v.* FROM rooms room LEFT JOIN LATERAL (
              SELECT $MessageColumns, count(*) OVER () AS visible FROM messages m
              WHERE m.room_id=room.id AND m.seq>? AND m.seq<=? AND m.sender_id IS DISTINCT FROM ?
                AND (NOT m.direct OR EXISTS (SELECT 1 FROM message_recipients r WHERE r.room_id=m.room_id AND r.seq=m.seq AND r.participant_id=?))
                AND (? OR m.sender_owner=?)
              ORDER BY m.seq DESC LIMIT ?) v ON true
            WHERE room.id=?""",
        head, after, head, participant.id, participant.id, participant.accept == Accept.Room, participant.owner, limit, participant.room) { r =>
        val head = r.getInt("head")
        (head, Option.when(r.getObject("seq") != null)(PostgresChatStore.message(r) -> r.getLong("visible")))
      }
      found.headOption.map { case (head, _) =>
        val messages = found.flatMap(_._2)
        Pending(head, messages.map(_._1).reverse, Math.toIntExact(messages.headOption.fold(0L)(_._2) - messages.size))
      }
    }
    def history(room: String, reader: Reader, page: HistoryPage, limit: Int): Option[HistoryRead] = {
      // One statement: whether the room is readable for the reader, its head, and the messages (Message.visibleTo,
      // evaluated by the database) with their recipients. A readable room without a message is one row without one; no
      // row is a room that is absent or not the reader's to read. An `after` page reads one message more than it returns,
      // to learn whether there are more.
      val (above, below, order, fetched) = page match {
        case HistoryPage.Newest => (0L, Int.MaxValue.toLong + 1, "DESC", limit)
        case HistoryPage.Before(seq) => (0L, seq.toLong, "DESC", limit)
        case HistoryPage.After(seq) => (seq.toLong, Int.MaxValue.toLong + 1, "ASC", limit + 1)
      }
      val found = rows(c,
        s"""SELECT readable.last_seq AS head, v.* FROM (SELECT room.id, room.last_seq FROM rooms room WHERE room.id=? AND $Readable) readable LEFT JOIN LATERAL (
              SELECT $MessageColumns FROM messages m
              WHERE m.room_id=readable.id AND m.seq>? AND m.seq<? AND $Visible
              ORDER BY m.seq $order LIMIT ?) v ON true""",
        (Seq[Any](room) ++ readableBy(reader) ++ Seq[Any](above, below) ++ visible(reader) ++ Seq[Any](fetched))*)(r =>
        r.getInt("head") -> Option.when(r.getObject("seq") != null)(PostgresChatStore.message(r)))
      found.headOption.map { case (head, _) =>
        val messages = found.flatMap(_._2).sortBy(_.seq)
        page match {
          case HistoryPage.After(_) => HistoryRead(head, messages.take(limit), more = messages.size > limit)
          case _ => HistoryRead(head, messages, more = false)
        }
      }
    }
    def readable(room: String, reader: Reader): Option[Room] =
      rows(c, s"SELECT ${RoomColumns.split(',').map("room." + _).mkString(",")} FROM rooms room WHERE room.id=? AND $Readable", (Seq[Any](room) ++ readableBy(reader))*)(PostgresChatStore.room).headOption
    def readableRooms(reader: Reader): Map[String, Int] =
      rows(c, s"SELECT room.id, room.last_seq FROM rooms room WHERE $Readable", readableBy(reader)*)(r => r.getString("id") -> r.getInt("last_seq")).toMap
    def roster(room: String, reader: Reader): Option[(Room, Vector[Participant])] = {
      // One statement, as history: the room, whether it is readable, and its participants.
      val found = rows(c,
        s"""SELECT ${prefixedRoom("room")},p.*
            FROM rooms room LEFT JOIN participants p ON p.room_id=room.id WHERE room.id=? AND $Readable ORDER BY p.id""",
        (Seq[Any](room) ++ readableBy(reader))*) { r =>
        PostgresChatStore.room(r, "r_") -> Option.when(r.getObject("id") != null)(participant(r))
      }
      found.headOption.map((read, _) => read -> found.flatMap(_._2))
    }
    def visibleMessage(room: String, seq: Int, reader: Reader): Option[Message] =
      rows(c, s"SELECT $MessageColumns FROM messages m JOIN rooms room ON room.id=m.room_id WHERE m.room_id=? AND m.seq=? AND $Readable AND $Visible",
        (Seq[Any](room, seq) ++ readableBy(reader) ++ visible(reader))*)(PostgresChatStore.message).headOption
    def memberRooms(account: String): Map[String, Boolean] =
      rows(c, "SELECT room.id, room.archived_at IS NOT NULL AS archived FROM rooms room WHERE EXISTS (SELECT 1 FROM participants member WHERE member.room_id=room.id AND member.owner=?)",
        account)(r => r.getString("id") -> r.getBoolean("archived")).toMap
    def chatMessages(room: String, sender: Option[String], after: Int, limit: Int): Vector[Message] =
      rows(c, s"SELECT $MessageColumns FROM messages m WHERE m.room_id=? AND m.kind='chat' AND m.seq>? AND (? OR m.sender_owner=?) ORDER BY m.seq LIMIT ?",
        room, after, sender.isEmpty, sender.getOrElse(""), limit)(PostgresChatStore.message)

    def chatMessagesOf(bytes: Int): Vector[Message] =
      rows(c, s"SELECT $MessageColumns FROM messages m WHERE m.kind='chat' AND octet_length(m.body)>=?", bytes)(PostgresChatStore.message)
    def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = index.reads(c).search(query, vector)
    def deliverable(query: RetrievalQuery, hit: RetrievalHit): Boolean = index.reads(c).visible(query, hit)
  }

  private final class Transaction(c: Connection, index: PostgresRetrieval, standing: CallerStanding) extends Reads(c, index, standing) with ChatTransaction {
    def lockRoom(id: String): Option[Room] = rows(c, s"SELECT $RoomColumns FROM rooms WHERE id=? FOR UPDATE", id)(PostgresChatStore.room).headOption
    def lockParticipants(ids: Vector[Long]): Unit = ids.distinct.sorted.foreach { id =>
      rows(c, "SELECT id FROM participants WHERE id=? FOR NO KEY UPDATE", id)(_ => ())
    }
    def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room = {
      // A concurrent creator's uncommitted row makes this insert wait for it; then it inserts nothing.
      update(c, "INSERT INTO rooms(id,topic,retention_days,last_seq,created_by,created_at) VALUES(?,'',?,0,?,?) ON CONFLICT (id) DO NOTHING",
        id, retentionDays, createdBy, createdAt)
      lockRoom(id).getOrElse(refuse("created room is absent"))
    }
    def setTopic(room: String, topic: String): Unit =
      if (update(c, "UPDATE rooms SET topic=? WHERE id=?", topic, room) != 1) refuse("unknown room")
    def setArchived(room: String, archived: Option[Archive]): Unit =
      if (update(c, "UPDATE rooms SET archived_at=?,archived_by=? WHERE id=?", archived.map(_.at), archived.map(_.by), room) != 1) refuse("unknown room")

    def insertParticipant(p: NewParticipant): Participant = rows(c,
      s"""INSERT INTO participants(room_id,owner,nick,kind,display_name,$AgentColumns,session_key,about,state,accept,acked_seq,last_seen_at,active_since,activity,left_at)
          VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'active',?,?,?,?,?,NULL) RETURNING $ParticipantColumns""",
      (Seq[Any](p.room, p.owner, p.nick, Kinds(p.kind), p.displayName) ++ agentValues(p.agent) ++
        Seq[Any](p.sessionKey, p.about, Accepts(p.accept), p.ackedSeq, p.lastSeenAt, p.activeSince, Activities(Activity.Unknown)))*)(participant).head
    def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant =
      rows(c,
        s"""UPDATE participants SET nick=?,agent_username=?,agent_hostname=?,agent_harness=?,agent_session_id=?,agent_model=?,agent_effort=?,
            about=?,accept=?,activity=COALESCE(?,activity),last_seen_at=?,active_since=?,state='active',left_at=NULL WHERE id=? AND kind='agent' RETURNING $ParticipantColumns""",
        (Seq[Any](nick) ++ agentValues(Some(agent)) ++ Seq[Any](about, Accepts(accept), activity.map(Activities), seenAt, seenAt, id))*)(participant)
        .headOption.getOrElse(refuse("unknown participant"))
    def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant =
      rows(c,
        s"""UPDATE participants SET display_name=?,about=?,active_since=?,state='active',left_at=NULL WHERE id=? AND kind='human' RETURNING $ParticipantColumns""",
        displayName, about, at, id)(participant).headOption.getOrElse(refuse("unknown participant"))
    def touch(id: Long, at: Instant, unlessAfter: Instant): Option[Int] =
      rows(c,
        """UPDATE participants p SET last_seen_at=?,reported_at=? WHERE p.id=? AND p.kind='human' AND p.state='active'
            AND (p.reported_at IS NULL OR p.reported_at<=?) RETURNING (SELECT r.last_seq FROM rooms r WHERE r.id=p.room_id) AS head""",
        at, at, id, unlessAfter)(_.getInt("head")).headOption
    def withdraw(id: Long): Option[Int] =
      rows(c,
        """UPDATE participants p SET reported_at=NULL WHERE p.id=? AND p.reported_at IS NOT NULL
            RETURNING (SELECT r.last_seq FROM rooms r WHERE r.id=p.room_id) AS head""", id)(_.getInt("head")).headOption
    def leave(id: Long, at: Instant): Unit =
      if (update(c, "UPDATE participants SET state='left',left_at=? WHERE id=?", at, id) != 1) refuse("unknown participant")
    def seen(id: Long, after: Int, at: Instant, activity: Option[Activity]): Option[Seen] =
      // The update locks the participant's row until the transaction ends: an attach that would change it waits. The head
      // is read once, by this statement, without a lock on the room: the acknowledgement is clamped to the answer's head.
      // A row that another transaction changed after this statement started is written in its newest version, whose
      // acknowledgement can be above that head; a caller that locked the row before (lockParticipants) meets none.
      rows(c,
        s"""WITH room AS (SELECT r.last_seq FROM rooms r JOIN participants q ON q.room_id=r.id WHERE q.id=?)
            UPDATE participants p SET acked_seq=${SeenLeaves.ackedSeq},last_seen_at=${SeenLeaves.lastSeenAt},activity=${SeenLeaves.activity}
            FROM room WHERE p.id=? AND p.state='active' RETURNING ${ParticipantColumns.split(',').map("p." + _).mkString(",")},room.last_seq AS head""",
        id, after, at, activity.map(Activities), id)(r => Seen(participant(r), r.getInt("head"))).headOption
    def markRead(id: Long, seq: Int): Option[Int] =
      rows(c,
        s"""UPDATE participants p SET acked_seq=$MarkLeaves
            WHERE p.id=? AND p.state='active' RETURNING p.acked_seq""", seq, id)(_.getInt("acked_seq")).headOption

    def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit = {
      if (update(c, "UPDATE rooms SET last_seq=? WHERE id=? AND last_seq=?-1", message.seq, message.room, message.seq) != 1)
        refuse("sequence is not the head plus one")
      update(c,
        s"""INSERT INTO messages(room_id,seq,kind,event,sender_owner,sender_id,sender_handle,sender_kind,direct,body,reply_to,request_id,outlook_handles,outlooks,created_at,$AgentColumns)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
        (Seq[Any](message.room, message.seq, MessageKinds(message.kind), message.event.map(Events), message.actor, message.sender.map(_.participantId),
          message.sender.map(_.handle), message.sender.map(s => Kinds(s.kind)), message.direct, message.body, message.replyTo, requestId,
          TextArray(outlooks.map(_.handle)), TextArray(outlooks.map(o => Outlooks(o.outlook))), message.createdAt) ++
          agentValues(message.agent))*)
      message.to.zipWithIndex.foreach { case (recipient, position) =>
        update(c, "INSERT INTO message_recipients(room_id,seq,position,participant_id,owner,handle) VALUES(?,?,?,?,?,?)",
          message.room, message.seq, position, recipient.participantId, recipient.owner, recipient.handle)
      }
    }
    def indexSource(source: SourceProjection): Unit = index.on(c).put(source)
    // The statements of `indexSource` for each source, in the order given: this index is asked nothing beforehand.
    def indexSources(sources: Vector[SourceProjection]): Unit = sources.foreach(indexSource)
    def purgeSource(id: String): Unit = index.on(c).purge(id)
    def absent(room: String, seenBefore: Instant, at: Instant): Int =
      update(c, "UPDATE participants SET state='left',left_at=? WHERE room_id=? AND state='active' AND GREATEST(last_seen_at,active_since)<?", at, room, seenBefore)
    def expire(room: String, cutoff: Instant): ExpiredPart = {
      // Under the room's lock: no message of the room is stored between this read and the delete.
      rows(c, "SELECT seq FROM messages WHERE room_id=? AND created_at<?", room, cutoff)(_.getInt("seq")).foreach(seq => index.on(c).purge(SearchSource.id(room, seq)))
      val messages = update(c, "DELETE FROM messages WHERE room_id=? AND created_at<?", room, cutoff)
      val participants = update(c, "DELETE FROM participants WHERE room_id=? AND state='left' AND left_at<?", room, cutoff)
      // Everything in one call: PostgreSQL bounds neither what a transaction deletes nor, by itself, how long it lasts.
      ExpiredPart(messages, participants, more = false)
    }
  }
}
