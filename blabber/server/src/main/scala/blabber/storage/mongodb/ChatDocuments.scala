package blabber.storage.mongodb

import blabber.domain.*
import java.nio.charset.StandardCharsets.UTF_8
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Stored}

private[mongodb] final case class StoredPostDocument(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook])

private[mongodb] object ChatDocuments {
  val Rooms = "blabber_rooms"
  val Participants = "blabber_participants"
  val Messages = "blabber_messages"
  val Layouts = "blabber_layout"
  val ParticipantCounter = "participant-counter"
  def messageId(room: String, seq: Int): String = s"$room/$seq"

  import Doc.*
  private def read[A](row: Stored, field: String, values: Array[A]): A = {
    val word = row.text(field)
    values.find(_.toString == word).getOrElse(throw MongoFailure.stored(row.collection, field))
  }
  private def optionalDoc[A](row: Stored, field: String)(read: Stored => A): Option[A] =
    if (Option(row.document.get(field)).exists(_.isNull)) None else Some(read(row.nested(field)))
  private def nestedArray[A](row: Stored, field: String)(read: Stored => A): Vector[A] = row.array(field).map {
    case document: BsonDocument => read(Stored(row.collection, document))
    case _ => throw MongoFailure.stored(row.collection, field)
  }
  private def agent(agent: AgentInfo): BsonDocument = Doc("username" -> text(agent.username), "hostname" -> text(agent.hostname),
    "harness" -> text(agent.harness), "sessionId" -> text(agent.sessionId), "model" -> text(agent.model), "effort" -> text(agent.effort))
  private def agent(row: Stored): AgentInfo = AgentInfo(row.text("username"), row.text("hostname"), row.text("harness"), row.text("sessionId"),
    row.text("model"), row.text("effort"))

  def room(room: Room): BsonDocument = Doc("_id" -> text(room.id), "topic" -> text(room.topic), "retentionDays" -> int(room.retentionDays),
    "lastSeq" -> int(room.lastSeq), "createdBy" -> text(room.createdBy), "createdAt" -> instant(room.createdAt),
    "archive" -> optional(room.archived)(a => Doc("at" -> instant(a.at), "by" -> text(a.by))))
  def room(document: BsonDocument): Room = {
    val row = Stored(Rooms, document)
    Room(row.id, row.text("topic"), row.int("retentionDays"), row.int("lastSeq"), row.text("createdBy"), row.instant("createdAt"),
      optionalDoc(row, "archive")(a => Archive(a.instant("at"), a.text("by"))))
  }

  def participant(p: Participant): BsonDocument = Doc("_id" -> text(p.id.toString), "id" -> long(p.id), "room" -> text(p.room), "owner" -> text(p.owner),
    "nick" -> text(p.nick), "kind" -> text(p.kind.toString), "displayName" -> text(p.displayName), "agent" -> optional(p.agent)(agent),
    "sessionKey" -> optional(p.sessionKey)(text), "about" -> text(p.about), "state" -> text(p.state.toString), "accept" -> text(p.accept.toString),
    "ackedSeq" -> int(p.ackedSeq), "lastSeenAt" -> optional(p.lastSeenAt)(instant), "activeSince" -> instant(p.activeSince),
    "activity" -> text(p.activity.toString), "leftAt" -> optional(p.leftAt)(instant), "reportedAt" -> optional(p.reportedAt)(instant))
  def participant(document: BsonDocument): Participant = {
    val row = Stored(Participants, document)
    Participant(row.long("id"), row.text("room"), row.text("owner"), row.text("nick"), read(row, "kind", ParticipantKind.values),
      row.text("displayName"), optionalDoc(row, "agent")(agent), row.textOption("sessionKey"), row.text("about"), read(row, "state", ParticipantState.values),
      read(row, "accept", Accept.values), row.int("ackedSeq"), row.instantOption("lastSeenAt"), row.instant("activeSince"),
      read(row, "activity", Activity.values), row.instantOption("leftAt"), row.instantOption("reportedAt"))
  }

  def post(m: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): BsonDocument = Doc(
    "_id" -> text(messageId(m.room, m.seq)), "room" -> text(m.room), "seq" -> int(m.seq), "kind" -> text(m.kind.toString), "actor" -> text(m.actor),
    "sender" -> optional(m.sender)(s => Doc("id" -> long(s.participantId), "handle" -> text(s.handle), "kind" -> text(s.kind.toString))),
    "agent" -> optional(m.agent)(agent), "event" -> optional(m.event)(e => text(e.toString)),
    "to" -> array(m.to.map(r => Doc("id" -> long(r.participantId), "owner" -> text(r.owner), "handle" -> text(r.handle)))),
    "body" -> text(m.body), "bodyBytes" -> int(m.body.getBytes(UTF_8).length), "replyTo" -> optional(m.replyTo)(int), "createdAt" -> instant(m.createdAt),
    "requestId" -> optional(requestId)(text),
    "outlooks" -> array(outlooks.map(o => Doc("handle" -> text(o.handle), "outlook" -> text(o.outlook.toString)))))
  def post(document: BsonDocument): StoredPostDocument = {
    val row = Stored(Messages, document)
    val sender = optionalDoc(row, "sender")(s => Sender(s.long("id"), s.text("handle"), read(s, "kind", ParticipantKind.values)))
    val event = row.textOption("event").map(word => SystemEvent.values.find(_.toString == word).getOrElse(throw MongoFailure.stored(Messages, "event")))
    val recipients = nestedArray(row, "to")(r => Recipient(r.long("id"), r.text("owner"), r.text("handle")))
    val outlooks = nestedArray(row, "outlooks")(o => RecipientOutlook(o.text("handle"), read(o, "outlook", Outlook.values)))
    StoredPostDocument(Message(row.text("room"), row.int("seq"), read(row, "kind", MessageKind.values), row.text("actor"), sender,
      optionalDoc(row, "agent")(agent), event, recipients, row.text("body"), row.intOption("replyTo"), row.instant("createdAt")), row.textOption("requestId"), outlooks)
  }
}
