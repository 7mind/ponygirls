package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.sql.{Connection, PreparedStatement, ResultSet, Timestamp}
import java.time.Instant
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

final class PostgresChatStore(database: JdbcDatabase) extends ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A] = database.transaction(connection => work(PostgresChatStore.on(connection)))
}

object PostgresChatStore {
  import Sql.*

  /** The primitives on a connection whose transaction the caller owns (READ COMMITTED: each statement is one state
    * of the database, which is why every primitive that returns messages is one statement). */
  def on(connection: Connection): ChatTransaction = new Transaction(connection)

  /** A write that did not change exactly the row it names: the caller's view of the state is wrong. */
  private def refuse(invariant: String): Nothing = throw new IllegalStateException("store invariant: " + invariant)

  private val Kinds = Map(ParticipantKind.Agent -> "agent", ParticipantKind.Human -> "human")
  private val States = Map(ParticipantState.Active -> "active", ParticipantState.Left -> "left")
  private val Accepts = Map(Accept.Room -> "room", Accept.Own -> "own")
  private val Activities = Map(Activity.Unknown -> "unknown", Activity.Busy -> "busy", Activity.Idle -> "idle",
    Activity.IdleNoWake -> "idle-nowake", Activity.BlockedOnUser -> "blocked-on-user")
  private val MessageKinds = Map(MessageKind.Chat -> "chat", MessageKind.System -> "system")
  private def decode[A](names: Map[A, String], stored: String): A =
    names.collectFirst { case (value, name) if name == stored => value }.getOrElse(refuse("unknown stored value"))

  /** The six columns of an agent's self-description, in the order of [[agentValues]]. */
  private val AgentColumns = "agent_username,agent_hostname,agent_harness,agent_session_id,agent_model,agent_effort"
  private def agent(r: ResultSet): AgentInfo = AgentInfo(r.getString("agent_username"), r.getString("agent_hostname"), r.getString("agent_harness"),
    r.getString("agent_session_id"), r.getString("agent_model"), r.getString("agent_effort"))
  private def agentValues(agent: AgentInfo): Seq[Any] = Seq(agent.username, agent.hostname, agent.harness, agent.sessionId, agent.model, agent.effort)

  private val RoomColumns = "id,topic,retention_days,last_seq,created_by,created_at"
  private def room(r: ResultSet): Room =
    Room(r.getString("id"), r.getString("topic"), r.getInt("retention_days"), r.getInt("last_seq"), r.getString("created_by"), r.getTimestamp("created_at").toInstant)

  private val ParticipantColumns = s"id,room_id,owner,nick,kind,$AgentColumns,session_key,about,state,accept,acked_seq,last_seen_at,activity,left_at"
  private def participant(r: ResultSet): Participant = Participant(
    r.getLong("id"), r.getString("room_id"), r.getString("owner"), r.getString("nick"), decode(Kinds, r.getString("kind")), agent(r),
    r.getString("session_key"), r.getString("about"), decode(States, r.getString("state")), decode(Accepts, r.getString("accept")),
    r.getInt("acked_seq"), Option(r.getTimestamp("last_seen_at")).map(_.toInstant), decode(Activities, r.getString("activity")),
    Option(r.getTimestamp("left_at")).map(_.toInstant))

  /** A row `room` of `rooms` is readable: by everybody (the first parameter), or by the owner (the second) of one of
    * its participants, active or left. */
  private val Readable = "(? OR EXISTS (SELECT 1 FROM participants member WHERE member.room_id=room.id AND member.owner=?))"

  private val Outlooks = Map(Outlook.Busy -> "busy", Outlook.Idle -> "idle", Outlook.IdleNoWake -> "idle-nowake", Outlook.BlockedOnUser -> "blocked-on-user",
    Outlook.Away -> "away", Outlook.NotAccepting -> "not-accepting")

  /** A message with its recipients, read by the statement that selects the message. */
  private val MessageColumns = "m.room_id,m.seq,m.kind,m.sender_id,m.sender_owner,m.sender_handle,m.body,m.reply_to,m.created_at," +
    "m.agent_username,m.agent_hostname,m.agent_harness,m.agent_session_id,m.agent_model,m.agent_effort," +
    Vector("participant_id" -> "recipient_ids", "owner" -> "recipient_owners", "handle" -> "recipient_handles").map { case (column, name) =>
      s"ARRAY(SELECT r.$column FROM message_recipients r WHERE r.room_id=m.room_id AND r.seq=m.seq ORDER BY r.position) AS $name"
    }.mkString(",")
  private def texts(r: ResultSet, column: String): Vector[String] = r.getArray(column).getArray.asInstanceOf[Array[String]].toVector
  private def message(r: ResultSet): Message = {
    val replyTo = Option(r.getObject("reply_to", classOf[Integer])).map(_.intValue)
    val ids = r.getArray("recipient_ids").getArray.asInstanceOf[Array[java.lang.Long]].toVector.map(_.longValue)
    val recipients = ids.lazyZip(texts(r, "recipient_owners")).lazyZip(texts(r, "recipient_handles")).map(Recipient(_, _, _))
    Message(r.getString("room_id"), r.getInt("seq"), decode(MessageKinds, r.getString("kind")), r.getLong("sender_id"), r.getString("sender_owner"),
      r.getString("sender_handle"), agent(r), recipients, r.getString("body"), replyTo, r.getTimestamp("created_at").toInstant)
  }

  private final class Transaction(c: Connection) extends ChatTransaction {
    def room(id: String): Option[Room] = rows(c, s"SELECT $RoomColumns FROM rooms WHERE id=?", id)(PostgresChatStore.room).headOption
    def lockRoom(id: String): Option[Room] = rows(c, s"SELECT $RoomColumns FROM rooms WHERE id=? FOR UPDATE", id)(PostgresChatStore.room).headOption
    def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room = {
      // A concurrent creator's uncommitted row makes this insert wait for it; then it inserts nothing.
      update(c, "INSERT INTO rooms(id,topic,retention_days,last_seq,created_by,created_at) VALUES(?,'',?,0,?,?) ON CONFLICT (id) DO NOTHING",
        id, retentionDays, createdBy, createdAt)
      lockRoom(id).getOrElse(refuse("created room is absent"))
    }
    def rooms(owner: Option[String]): Vector[Room] = owner match {
      case None => rows(c, s"SELECT $RoomColumns FROM rooms ORDER BY id COLLATE \"C\"")(PostgresChatStore.room)
      case Some(account) => rows(c,
        s"SELECT $RoomColumns FROM rooms r WHERE EXISTS (SELECT 1 FROM participants p WHERE p.room_id=r.id AND p.owner=?) ORDER BY id COLLATE \"C\"", account)(PostgresChatStore.room)
    }
    def setTopic(room: String, topic: String): Unit =
      if (update(c, "UPDATE rooms SET topic=? WHERE id=?", topic, room) != 1) refuse("unknown room")

    def participants(room: String): Vector[Participant] =
      rows(c, s"SELECT $ParticipantColumns FROM participants WHERE room_id=? ORDER BY id", room)(participant)
    def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant] =
      rows(c, s"SELECT $ParticipantColumns FROM participants WHERE room_id=? AND owner=? AND session_key=?", room, owner, sessionKey)(participant).headOption
    def insertParticipant(p: NewParticipant): Participant = rows(c,
      s"""INSERT INTO participants(room_id,owner,nick,kind,$AgentColumns,session_key,about,state,accept,acked_seq,last_seen_at,activity,left_at)
          VALUES(?,?,?,?,?,?,?,?,?,?,?,?,'active',?,?,?,?,NULL) RETURNING $ParticipantColumns""",
      (Seq[Any](p.room, p.owner, p.nick, Kinds(p.kind)) ++ agentValues(p.agent) ++
        Seq[Any](p.sessionKey, p.about, Accepts(p.accept), p.ackedSeq, p.lastSeenAt, Activities(Activity.Unknown)))*)(participant).head
    def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant =
      rows(c,
        s"""UPDATE participants SET nick=?,agent_username=?,agent_hostname=?,agent_harness=?,agent_session_id=?,agent_model=?,agent_effort=?,
            about=?,accept=?,activity=COALESCE(?,activity),last_seen_at=?,state='active',left_at=NULL WHERE id=? RETURNING $ParticipantColumns""",
        (Seq[Any](nick) ++ agentValues(agent) ++ Seq[Any](about, Accepts(accept), activity.map(Activities), seenAt, id))*)(participant)
        .headOption.getOrElse(refuse("unknown participant"))
    def leave(id: Long, at: Instant): Unit =
      if (update(c, "UPDATE participants SET state='left',left_at=? WHERE id=?", at, id) != 1) refuse("unknown participant")
    def seen(id: Long, after: Int, at: Instant, activity: Activity): Option[Participant] =
      // The update locks the row until the transaction ends: an attach that would change it waits.
      rows(c,
        s"""UPDATE participants p SET acked_seq=GREATEST(p.acked_seq,LEAST(?,(SELECT r.last_seq FROM rooms r WHERE r.id=p.room_id))),last_seen_at=?,activity=?
            WHERE p.id=? AND p.state='active' RETURNING $ParticipantColumns""",
        after, at, Activities(activity), id)(participant).headOption

    def message(room: String, seq: Int): Option[Message] =
      rows(c, s"SELECT $MessageColumns FROM messages m WHERE m.room_id=? AND m.seq=?", room, seq)(PostgresChatStore.message).headOption
    def postByRequest(senderId: Long, requestId: String): Option[StoredPost] =
      rows(c, s"SELECT $MessageColumns,m.outlook_handles,m.outlooks FROM messages m WHERE m.sender_id=? AND m.request_id=?", senderId, requestId) { r =>
        StoredPost(PostgresChatStore.message(r), texts(r, "outlook_handles").zip(texts(r, "outlooks")).map((handle, outlook) => RecipientOutlook(handle, decode(Outlooks, outlook))))
      }.headOption
    def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit = {
      if (update(c, "UPDATE rooms SET last_seq=? WHERE id=? AND last_seq=?-1", message.seq, message.room, message.seq) != 1)
        refuse("sequence is not the head plus one")
      update(c,
        s"""INSERT INTO messages(room_id,seq,kind,sender_id,sender_owner,sender_handle,direct,body,reply_to,request_id,outlook_handles,outlooks,created_at,$AgentColumns)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
        (Seq[Any](message.room, message.seq, MessageKinds(message.kind), message.senderId, message.senderOwner, message.senderHandle, message.direct,
          message.body, message.replyTo, requestId, TextArray(outlooks.map(_.handle)), TextArray(outlooks.map(o => Outlooks(o.outlook))), message.createdAt) ++
          agentValues(message.agent))*)
      message.to.zipWithIndex.foreach { case (recipient, position) =>
        update(c, "INSERT INTO message_recipients(room_id,seq,position,participant_id,owner,handle) VALUES(?,?,?,?,?,?)",
          message.room, message.seq, position, recipient.participantId, recipient.owner, recipient.handle)
      }
    }
    def pending(participant: Participant, after: Int, limit: Int): Option[Pending] = {
      // One statement: the head, the messages (Message.deliverableTo, evaluated by the database), their recipients and
      // the count are one snapshot. A room without a deliverable message is one row without a message.
      val found = rows(c,
        s"""SELECT room.last_seq AS head, v.* FROM rooms room LEFT JOIN LATERAL (
              SELECT $MessageColumns, count(*) OVER () AS visible FROM messages m
              WHERE m.room_id=room.id AND m.seq>? AND m.seq<=room.last_seq AND m.sender_id<>?
                AND (NOT m.direct OR EXISTS (SELECT 1 FROM message_recipients r WHERE r.room_id=m.room_id AND r.seq=m.seq AND r.participant_id=?))
                AND (? OR m.sender_owner=?)
              ORDER BY m.seq DESC LIMIT ?) v ON true
            WHERE room.id=?""",
        after, participant.id, participant.id, participant.accept == Accept.Room, participant.owner, limit, participant.room) { r =>
        val head = r.getInt("head")
        (head, Option.when(r.getObject("seq") != null)(PostgresChatStore.message(r) -> r.getLong("visible")))
      }
      found.headOption.map { case (head, _) =>
        val messages = found.flatMap(_._2)
        Pending(head, messages.map(_._1).reverse, Math.toIntExact(messages.headOption.fold(0L)(_._2) - messages.size))
      }
    }
    def history(room: String, owner: Option[String], before: Option[Int], limit: Int): Option[Vector[Message]] = {
      // One statement: whether the room is readable for the owner, and the messages (Message.visibleToAccount,
      // evaluated by the database) with their recipients. A readable room without a message is one row without one;
      // no row is a room that is absent or not the owner's to read. No `before`: one above the largest sequence.
      val found = rows(c,
        s"""SELECT v.* FROM (SELECT room.id FROM rooms room WHERE room.id=? AND $Readable) readable LEFT JOIN LATERAL (
              SELECT $MessageColumns FROM messages m
              WHERE m.room_id=readable.id AND m.seq<?
                AND (? OR NOT m.direct OR m.sender_owner=?
                  OR EXISTS (SELECT 1 FROM message_recipients r WHERE r.room_id=m.room_id AND r.seq=m.seq AND r.owner=?))
              ORDER BY m.seq DESC LIMIT ?) v ON true""",
        room, owner.isEmpty, owner.getOrElse(""), before.fold(Int.MaxValue.toLong + 1)(_.toLong), owner.isEmpty, owner.getOrElse(""), owner.getOrElse(""), limit)(r =>
        Option.when(r.getObject("seq") != null)(PostgresChatStore.message(r)))
      Option.when(found.nonEmpty)(found.flatten.reverse)
    }
    def roster(room: String, owner: Option[String]): Option[(Room, Vector[Participant])] = {
      // One statement, as history: the room, whether it is readable, and its participants.
      val found = rows(c,
        s"""SELECT room.id AS r_id,room.topic AS r_topic,room.retention_days AS r_retention_days,room.last_seq AS r_last_seq,
                   room.created_by AS r_created_by,room.created_at AS r_created_at,p.*
            FROM rooms room LEFT JOIN participants p ON p.room_id=room.id WHERE room.id=? AND $Readable ORDER BY p.id""",
        room, owner.isEmpty, owner.getOrElse("")) { r =>
        val read = Room(r.getString("r_id"), r.getString("r_topic"), r.getInt("r_retention_days"), r.getInt("r_last_seq"), r.getString("r_created_by"),
          r.getTimestamp("r_created_at").toInstant)
        read -> Option.when(r.getObject("id") != null)(participant(r))
      }
      found.headOption.map((read, _) => read -> found.flatMap(_._2))
    }

    def expire(room: String, cutoff: Instant): Expired = {
      val messages = update(c, "DELETE FROM messages WHERE room_id=? AND created_at<?", room, cutoff)
      val participants = update(c, "DELETE FROM participants WHERE room_id=? AND state='left' AND left_at<?", room, cutoff)
      Expired(messages, participants)
    }
  }
}
