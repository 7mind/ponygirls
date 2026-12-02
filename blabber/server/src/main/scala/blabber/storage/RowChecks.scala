package blabber.storage

import blabber.domain.*

/** What the PostgreSQL schema (`blabber/migrations/0001-initial.sql`) refuses of a room, a participant or a message by
  * the row alone, stated in Scala for the stores that have no schema of their own to refuse it: the in-memory store,
  * and a store that keeps rows without column constraints. Each check answers the invariant the row breaks, by the
  * name a refusal gives it, or nothing. A store refuses in its own words and before it keeps the row, by throwing
  * inside the unit of work, so that nothing of the unit exists ([[ChatTransaction]]).
  *
  * What takes other rows to decide is each store's own to keep: that a room or a participant exists, one participant
  * of a room, an owner and a session key, one person of a room and an owner, one active holder of a handle, a
  * sequence that is the room's head plus one, one message of a sender and a request id, a sender and recipients that
  * are of the message's room.
  *
  * '''It is not the whole schema.''' Not checked here, of what PostgreSQL refuses of a single row: text that holds
  * U+0000, which its text type cannot keep (the service refuses it before the store, in a body by name and in every
  * other text by its shape); a head below zero and a sequence below one, which follow from the store's own rule of
  * the head plus one. The schema's remaining constraints are of what the model cannot say otherwise (the kinds,
  * states and activities, an archive's time with its account, a sender's id with its handle and kind, an outlook for
  * each handle). Three checks were missing until the review of the slice that made this object, and are here now: an
  * acknowledged sequence below zero, a request id on a System message, and a time of leaving on a participant that
  * has not left. A store that takes this object for its row checks adds what its own layout can break beyond these. */
private[storage] object RowChecks {
  /** A room as it is created: the shape of its id, and a retention of at least one day. */
  def room(id: String, retentionDays: Int): Option[String] = Option.when(!id.matches(Syntax.RoomId) || retentionDays < 1)("room shape")

  /** A participant as it is to be kept: the columns of its kind; the time at which it left exactly when it has left;
    * an acknowledged sequence that is not below zero. */
  def participant(participant: Participant): Option[String] =
    if (!shaped(participant)) Some("participant columns do not match its kind")
    else if (participant.state == ParticipantState.Left && participant.leftAt.isEmpty) Some("left without a time")
    else if (participant.state != ParticipantState.Left && participant.leftAt.nonEmpty) Some("a time at which it left without having left")
    else if (participant.ackedSeq < 0) Some("acknowledged sequence below zero")
    else None

  /** A message as it is to be stored under `requestId`: the columns of its kind, a request id only for a Chat
    * message, and each recipient once. */
  def message(message: Message, requestId: Option[String]): Option[String] =
    if (!shaped(message) || (message.kind == MessageKind.System && requestId.nonEmpty)) Some("message columns do not match its kind")
    else if (message.to.map(_.participantId).distinct.size != message.to.size) Some("recipient named twice")
    else None

  /** The checks of the schema on a participant's columns: an agent session has its description, the session key that
    * the description gives, no display name and not the person's nick; a person has no description and no session
    * key, the person's nick, accepts the room and reports no activity; only a person has a report. */
  private def shaped(p: Participant): Boolean = (p.kind match {
    case ParticipantKind.Agent =>
      p.agent.nonEmpty && p.sessionKey == p.agent.map(_.sessionKey) && p.displayName.isEmpty && p.nick != Syntax.PersonNick
    case ParticipantKind.Human =>
      p.agent.isEmpty && p.sessionKey.isEmpty && p.nick == Syntax.PersonNick && p.accept == Accept.Room && p.activity == Activity.Unknown
  }) && (p.kind == ParticipantKind.Human || p.reportedAt.isEmpty)
  /** The checks of the schema on a message's columns: it carries an agent's description exactly when an agent session
    * sent it; a Chat message has a sender and no event; a System message has an event, no recipient and no reply, a
    * sender exactly when it records a topic, and a body only then. */
  private def shaped(m: Message): Boolean = {
    val agentMatchesSender = m.agent.isDefined == m.sender.exists(_.kind == ParticipantKind.Agent)
    val byKind = m.kind match {
      case MessageKind.Chat => m.event.isEmpty && m.sender.nonEmpty
      case MessageKind.System => m.event.nonEmpty && m.to.isEmpty && m.replyTo.isEmpty &&
        (m.event.contains(SystemEvent.Topic) == m.sender.nonEmpty) && (m.event.contains(SystemEvent.Topic) || m.body.isEmpty)
    }
    agentMatchesSender && byKind
  }
}
