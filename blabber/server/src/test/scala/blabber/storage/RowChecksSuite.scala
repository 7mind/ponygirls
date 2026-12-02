package blabber.storage

import blabber.domain.*
import blabber.support.Fixtures.*

/** What [[RowChecks]] refuses of a row by itself, clause by clause and without a store: the rows of each kind as the
  * schema accepts them break nothing, and each single departure breaks the invariant named. The departures that a
  * primitive of the port can ask a store for run through the stores too, PostgreSQL's schema among them
  * ([[ChatStoreContract]], "a store refuses, by throwing, a write whose row breaks an invariant of the row itself").
  * Three cannot be asked through the port and are held here alone: a participant that left without a time, one with
  * a time of leaving that has not left, and a report on an agent session. */
final class RowChecksSuite extends munit.FunSuite {
  private val described = agentOf("pi:a1")
  private val session = Participant(1L, MainRoom, "alice", "api", ParticipantKind.Agent, "", Some(described), Some("pi:a1"), "about", ParticipantState.Active, Accept.Own, 3,
    Some(Start), Start, Activity.Busy, None, None)
  private val person = Participant(2L, MainRoom, "bob", Syntax.PersonNick, ParticipantKind.Human, "Bob", None, None, "about", ParticipantState.Active, Accept.Room, 3,
    Some(Start), Start, Activity.Unknown, None, Some(Start))
  private def left(participant: Participant): Participant = participant.copy(state = ParticipantState.Left, leftAt = Some(Start), reportedAt = None)

  private val toBob = Recipient(person.id, person.owner, person.handle.text)
  private val said = Message(MainRoom, 1, MessageKind.Chat, session.owner, Some(Sender(session.id, session.handle.text, session.kind)), session.agent, None, Vector.empty, "words", Some(1), Start)
  private val spoken = Message(MainRoom, 1, MessageKind.Chat, person.owner, Some(Sender(person.id, person.handle.text, person.kind)), None, None, Vector(toBob), "words", None, Start)
  private val topic = Message(MainRoom, 1, MessageKind.System, session.owner, Some(Sender(session.id, session.handle.text, session.kind)), session.agent, Some(SystemEvent.Topic), Vector.empty,
    "a topic", None, Start)
  private val archived = Message(MainRoom, 1, MessageKind.System, "root", None, None, Some(SystemEvent.Archived), Vector.empty, "", None, Start)

  test("a room: an id of a room's shape, retained for at least one day") {
    assertEquals(Vector(RowChecks.room(MainRoom, 1), RowChecks.room("a", RetentionDays)), Vector(None, None))
    assertEquals(Vector(RowChecks.room("Not A Room", RetentionDays), RowChecks.room("", RetentionDays), RowChecks.room(MainRoom, 0), RowChecks.room(MainRoom, -1)),
      Vector.fill(4)(Some("room shape")))
  }

  test("a participant: an agent session has its description, the session key that description gives, no display name, not the person's nick and no report; a person has no description and no session key, the person's nick, accepts the room and reports no activity; one that left has the time") {
    assertEquals(Vector(session, left(session), person, person.copy(reportedAt = None), left(person)).map(RowChecks.participant), Vector.fill(5)(None))
    val departures = Vector(
      "an agent session without its description" -> session.copy(agent = None),
      "an agent session without a session key" -> session.copy(sessionKey = None),
      "an agent session with neither" -> session.copy(agent = None, sessionKey = None),
      "an agent session whose key is not its description's" -> session.copy(sessionKey = Some("pi:other")),
      "an agent session with a display name" -> session.copy(displayName = "Alice"),
      "an agent session with the person's nick" -> session.copy(nick = Syntax.PersonNick),
      "an agent session with a report" -> session.copy(reportedAt = Some(Start)),
      "a person with an agent's description" -> person.copy(agent = Some(described)),
      "a person with a session key" -> person.copy(sessionKey = Some("pi:a1")),
      "a person with another nick" -> person.copy(nick = "bob"),
      "a person that accepts its own account alone" -> person.copy(accept = Accept.Own),
      "a person with an activity" -> person.copy(activity = Activity.Idle))
    assertEquals(departures.map((what, row) => what -> RowChecks.participant(row)), departures.map((what, _) => what -> Some("participant columns do not match its kind")))
    assertEquals(Vector(session, person).map(row => RowChecks.participant(left(row).copy(leftAt = None))), Vector.fill(2)(Some("left without a time")))
  }

  test("a message: an agent's description exactly when an agent session sent it; a Chat message has a sender and no event; a System message has an event, no recipient and no reply, a sender exactly when it records a topic and a body only then; each recipient once") {
    assertEquals(Vector(said, said.copy(to = Vector(toBob)), spoken, topic, archived, archived.copy(event = Some(SystemEvent.Unarchived))).map(RowChecks.message(_, None)), Vector.fill(6)(None))
    val departures = Vector(
      "a Chat message without a sender" -> said.copy(sender = None, agent = None),
      "a Chat message with an event" -> said.copy(event = Some(SystemEvent.Topic)),
      "an agent session's message without its description" -> said.copy(agent = None),
      "a person's message with an agent's description" -> spoken.copy(agent = Some(described)),
      "a message without a sender with an agent's description" -> archived.copy(agent = Some(described)),
      "a System message without an event" -> archived.copy(event = None),
      "a System message with a recipient" -> archived.copy(to = Vector(toBob)),
      "a System message that replies" -> archived.copy(replyTo = Some(1)),
      "an archive's message with a sender" -> topic.copy(event = Some(SystemEvent.Archived), body = ""),
      "an archive's message with a body" -> archived.copy(body = "words"),
      "a topic's message without a sender" -> topic.copy(sender = None, agent = None))
    assertEquals(departures.map((what, row) => what -> RowChecks.message(row, None)), departures.map((what, _) => what -> Some("message columns do not match its kind")))
    assertEquals(RowChecks.message(spoken.copy(to = Vector(toBob, toBob)), None), Some("recipient named twice"))
  }

  test("the three clauses of the review: an acknowledged sequence is not below zero; a participant has a time at which it left exactly when it has left; a request id is a Chat message's") {
    assertEquals(Vector(session, person).map(row => RowChecks.participant(row.copy(ackedSeq = -1))), Vector.fill(2)(Some("acknowledged sequence below zero")))
    assertEquals(Vector(session, person.copy(reportedAt = None)).map(row => RowChecks.participant(row.copy(leftAt = Some(Start)))), Vector.fill(2)(Some("a time at which it left without having left")))
    assertEquals(Vector(said, spoken).map(RowChecks.message(_, Some("request"))), Vector(None, None))
    assertEquals(Vector(topic, archived).map(RowChecks.message(_, Some("request"))), Vector.fill(2)(Some("message columns do not match its kind")))
  }
}
