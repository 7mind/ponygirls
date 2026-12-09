package blabber.storage.clickhouse

import blabber.domain.*
import io.circe.{Json, JsonObject}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import ponygirls.clickhouse.{Columns, Row}

/** A message as its row keeps it: with the request id of its post and the outlooks the post reported. */
private[clickhouse] final case class StoredMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook])

/** The rows of Blabber's kinds ([[BlabberKinds]]): how a room, a participant and a message are written into a key, a
  * body and the typed columns, and read back. A body is one JSON object, read strictly: a field that is absent or of
  * another type, or a word that names no value, is a row this code did not write, which is a broken invariant of the
  * store and never a default. A time is written as the instant it is (ISO-8601), so one given in whole milliseconds is
  * read back as given; the typed columns keep a time to the microsecond (`t1`) or to the millisecond (a number).
  *
  * What is rewritten often has no body and a kind of its own (the design's B6): the head of a room (`blabber.head`,
  * every post) and what acknowledgements write of a participant (`blabber.seen`, every pull). A read of several keys
  * or of a range reads every version of them that nothing collected, so these versions are small. */
private[clickhouse] object BlabberRows {
  import BlabberKinds.*
  private def unreadable(kind: String): Nothing = throw new IllegalStateException(s"store invariant: a row of $kind that this code cannot read")
  private val Micros = 1000000L

  private final class Fields(kind: String, json: JsonObject) {
    private def field(name: String): Json = json(name).getOrElse(unreadable(kind))
    def text(name: String): String = field(name).asString.getOrElse(unreadable(kind))
    def whole(name: String): Long = field(name).asNumber.flatMap(_.toLong).getOrElse(unreadable(kind))
    def int(name: String): Int = field(name).asNumber.flatMap(_.toInt).getOrElse(unreadable(kind))
    def instant(name: String): Instant = BlabberRows.instant(kind, field(name))
    def optional[A](name: String)(read: Json => A): Option[A] = { val value = field(name); Option.unless(value.isNull)(read(value)) }
    def array[A](name: String)(read: Json => A): Vector[A] = field(name).asArray.getOrElse(unreadable(kind)).map(read)
    def nested(json: Json): Fields = new Fields(kind, json.asObject.getOrElse(unreadable(kind)))
    def string(json: Json): String = json.asString.getOrElse(unreadable(kind))
  }
  private def fields(kind: String, body: String): Fields =
    new Fields(kind, io.circe.parser.parse(body).toOption.flatMap(_.asObject).getOrElse(unreadable(kind)))
  private def instant(kind: String, json: Json): Instant =
    json.asString.flatMap(text => try Some(Instant.parse(text)) catch { case _: java.time.format.DateTimeParseException => None }).getOrElse(unreadable(kind))
  private def text(at: Instant): Json = Json.fromString(at.toString)
  private def nullable[A](value: Option[A])(write: A => Json): Json = value.fold(Json.Null)(write)
  private def micros(at: Instant): Long = Math.addExact(Math.multiplyExact(at.getEpochSecond, Micros), (at.getNano / 1000).toLong)
  private def ofMicros(value: Long): Instant = Instant.ofEpochSecond(Math.floorDiv(value, Micros), Math.floorMod(value, Micros) * 1000L)

  private final class Words[A](kind: String, names: (A, String)*) {
    def apply(value: A): String = names.collectFirst { case (`value`, name) => name }.getOrElse(throw new IllegalStateException("store invariant: a value without a word"))
    def read(word: String): A = names.collectFirst { case (value, `word`) => value }.getOrElse(unreadable(kind))
  }
  private val Kinds = new Words[ParticipantKind](Participant, ParticipantKind.Agent -> "agent", ParticipantKind.Human -> "human")
  private val States = new Words[ParticipantState](Participant, ParticipantState.Active -> "active", ParticipantState.Left -> "left")
  private val Accepts = new Words[Accept](Participant, Accept.Room -> "room", Accept.Own -> "own")
  private val Activities = new Words[Activity](Seen, Activity.Unknown -> "unknown", Activity.Busy -> "busy", Activity.Idle -> "idle",
    Activity.IdleNoWake -> "idle-nowake", Activity.IdleBudgetSpent -> "idle-budget-spent", Activity.IdleHeld -> "idle-held",
    Activity.BlockedOnUser -> "blocked-on-user")
  private val Events = new Words[SystemEvent](Message, SystemEvent.Topic -> "topic", SystemEvent.Archived -> "archived", SystemEvent.Unarchived -> "unarchived")
  private val Outlooks = new Words[Outlook](Message, Outlook.Busy -> "busy", Outlook.Idle -> "idle", Outlook.IdleNoWake -> "idle-nowake",
    Outlook.BudgetSpent -> "budget-spent", Outlook.BudgetRestored -> "budget-restored", Outlook.Held -> "held", Outlook.BlockedOnUser -> "blocked-on-user",
    Outlook.Away -> "away", Outlook.NotAccepting -> "not-accepting", Outlook.Present -> "present", Outlook.Unknown -> "unknown")
  /** `s2` of a Chat message; a System message has the word of its event there. */
  val ChatWord = "chat"
  /** `s2` of a participant that is active. */
  val ActiveWord: String = States(ParticipantState.Active)

  private def agent(info: AgentInfo): Json = Json.obj("username" -> Json.fromString(info.username), "hostname" -> Json.fromString(info.hostname),
    "harness" -> Json.fromString(info.harness), "sessionId" -> Json.fromString(info.sessionId), "model" -> Json.fromString(info.model),
    "effort" -> Json.fromString(info.effort))
  private def agent(read: Fields): AgentInfo =
    AgentInfo(read.text("username"), read.text("hostname"), read.text("harness"), read.text("sessionId"), read.text("model"), read.text("effort"))

  // A room and its head.
  def room(room: Room): Row = Row(Room, room.id, Json.obj("topic" -> Json.fromString(room.topic), "retentionDays" -> Json.fromInt(room.retentionDays),
    "createdBy" -> Json.fromString(room.createdBy), "createdAt" -> text(room.createdAt), "archivedAt" -> nullable(room.archived)(archive => text(archive.at)),
    "archivedBy" -> nullable(room.archived)(archive => Json.fromString(archive.by))).noSpaces, Columns.empty)
  def head(room: String, head: Int): Row = Row(Head, room, "", Columns.empty.copy(n1 = head.toLong))
  def room(row: Row, head: Row): Room = {
    val read = fields(Room, row.body)
    val archived = (read.optional("archivedAt")(instant(Room, _)), read.optional("archivedBy")(read.string)) match {
      case (Some(at), Some(by)) => Some(Archive(at, by))
      case (None, None) => None
      case _ => unreadable(Room)
    }
    blabber.domain.Room(row.key, read.text("topic"), read.int("retentionDays"), sequence(Head, head.columns.n1), read.text("createdBy"), read.instant("createdAt"), archived)
  }
  private def sequence(kind: String, value: Long): Int = if (value < 0 || value > Int.MaxValue) unreadable(kind) else value.toInt

  val counter: Long => Row = next => Row(Counter, CounterKey, "", Columns.empty.copy(n1 = next))

  // A participant: its description, and what acknowledgements write of it.
  /** The description of `participant`, as its `writes`-th write that is no acknowledgement: the count is the store's
    * own mark of such a write, raised by every one of them, also by one that changes no value. */
  def participant(participant: Participant, writes: Long): Row = Row(Participant, Keys.participant(participant.room, participant.owner, participant.sessionKey),
    Json.obj("id" -> Json.fromLong(participant.id), "nick" -> Json.fromString(participant.nick), "kind" -> Json.fromString(Kinds(participant.kind)),
      "displayName" -> Json.fromString(participant.displayName), "agent" -> nullable(participant.agent)(agent), "about" -> Json.fromString(participant.about),
      "state" -> Json.fromString(States(participant.state)), "accept" -> Json.fromString(Accepts(participant.accept)),
      "activeSince" -> text(participant.activeSince), "leftAt" -> nullable(participant.leftAt)(text)).noSpaces,
    Columns.empty.copy(s1 = participant.nick, s2 = States(participant.state), n1 = participant.id, n2 = writes))
  /** The acknowledged state of `participant`: the acknowledged sequence (`n1`), the last sight (`t1`, and `a1` holds a
    * word exactly when there is one), the activity (`s1`) and the time of a person's report in milliseconds (`n2`, -1
    * for none). `s2` preserves any microseconds below that millisecond. Rows written before the transfer command
    * have no remainder, and retain their original meaning. */
  private val MicrosPerMillis = 1000L
  private val NanosPerMicro = 1000L
  private def reportRemainder(at: Instant): Long = (at.getNano / NanosPerMicro) % MicrosPerMillis
  private def report(seen: Row): Option[Instant] = {
    val remainder = seen.columns.s2 match {
      case "" => 0L
      case text => text.toLongOption.filter(n => n > 0L && n < MicrosPerMillis).getOrElse(unreadable(Seen))
    }
    if (remainder != 0L && seen.columns.n2 < 0L) unreadable(Seen)
    Option.when(seen.columns.n2 >= 0L)(Instant.ofEpochMilli(seen.columns.n2).plusNanos(remainder * NanosPerMicro))
  }
  def seen(participant: Participant): Row = Row(Seen, Keys.participant(participant.room, participant.owner, participant.sessionKey), "",
    Columns.empty.copy(s1 = Activities(participant.activity), s2 = participant.reportedAt.map(reportRemainder).filter(_ != 0L).fold("")(_.toString),
      n1 = participant.ackedSeq.toLong, n2 = participant.reportedAt.fold(-1L)(_.toEpochMilli),
      t1 = participant.lastSeenAt.fold(0L)(micros), a1 = participant.lastSeenAt.fold(Vector.empty[String])(_ => Vector("seen"))))
  def participant(description: Row, seen: Row): Participant = {
    if (description.key != seen.key) unreadable(Seen)
    val (room, owner, sessionKey) = Keys.participant(description.key)
    val read = fields(Participant, description.body)
    blabber.domain.Participant(read.whole("id"), room, owner, read.text("nick"), Kinds.read(read.text("kind")), read.text("displayName"),
      read.optional("agent")(json => agent(read.nested(json))), sessionKey, read.text("about"), States.read(read.text("state")), Accepts.read(read.text("accept")),
      sequence(Seen, seen.columns.n1), Option.when(seen.columns.a1.nonEmpty)(ofMicros(seen.columns.t1)), read.instant("activeSince"),
      Activities.read(seen.columns.s1), read.optional("leftAt")(instant(Participant, _)), report(seen))
  }
  /** How many writes that are no acknowledgement the description records. */
  def writes(description: Row): Long = description.columns.n2
  def participantId(id: Long, key: String): Row = Row(ParticipantId, Keys.participantId(id), key, Columns.empty)
  def member(owner: String, room: String, participants: Int): Row = Row(Member, Keys.member(owner, room), "", Columns.empty.copy(n1 = participants.toLong))
  def identity(account: String): Row = Row(Identity, Keys.identity(account), "", Columns.empty)

  // A message, the row of its request and the row retention finds it by.
  /** The message with its recipients, its request id and its outlooks. Typed: the actor (`s1`); `chat`, or the event of
    * a System message (`s2`); the sender's id, 0 for none (`n1`); the body's UTF-8 bytes (`n2`); the creation time
    * (`t1`); the recipients' ids (`a1`) and their owners (`a2`). */
  def message(stored: StoredMessage, bucket: Int): Row = {
    val message = stored.message
    Row(Message, Keys.message(message.room, message.seq.toLong, bucket), Json.obj(
      "actor" -> Json.fromString(message.actor),
      "sender" -> nullable(message.sender)(sender => Json.obj("id" -> Json.fromLong(sender.participantId), "handle" -> Json.fromString(sender.handle),
        "kind" -> Json.fromString(Kinds(sender.kind)))),
      "agent" -> nullable(message.agent)(agent), "event" -> nullable(message.event)(event => Json.fromString(Events(event))),
      "to" -> Json.fromValues(message.to.map(recipient => Json.obj("id" -> Json.fromLong(recipient.participantId), "owner" -> Json.fromString(recipient.owner),
        "handle" -> Json.fromString(recipient.handle)))),
      "body" -> Json.fromString(message.body), "replyTo" -> nullable(message.replyTo)(Json.fromInt), "createdAt" -> text(message.createdAt),
      "requestId" -> nullable(stored.requestId)(Json.fromString),
      "outlooks" -> Json.fromValues(stored.outlooks.map(outlook => Json.obj("handle" -> Json.fromString(outlook.handle),
        "outlook" -> Json.fromString(Outlooks(outlook.outlook)))))).noSpaces,
      Columns(s1 = message.actor, s2 = message.event.fold(ChatWord)(Events(_)), n1 = message.sender.fold(0L)(_.participantId),
        n2 = message.body.getBytes(UTF_8).length.toLong, t1 = micros(message.createdAt), a1 = message.to.map(_.participantId.toString), a2 = message.to.map(_.owner)))
  }
  def message(row: Row): StoredMessage = {
    val room = row.key.take(row.key.indexOf(Keys.Separator))
    val read = fields(Message, row.body)
    val event = read.optional("event")(json => Events.read(read.string(json)))
    val sender = read.optional("sender") { json => val inner = read.nested(json); Sender(inner.whole("id"), inner.text("handle"), Kinds.read(inner.text("kind"))) }
    val to = read.array("to") { json => val inner = read.nested(json); Recipient(inner.whole("id"), inner.text("owner"), inner.text("handle")) }
    val outlooks = read.array("outlooks") { json => val inner = read.nested(json); RecipientOutlook(inner.text("handle"), Outlooks.read(inner.text("outlook"))) }
    StoredMessage(blabber.domain.Message(room, Keys.sequence(row.key), if (event.isEmpty) MessageKind.Chat else MessageKind.System, read.text("actor"), sender,
      read.optional("agent")(json => agent(read.nested(json))), event, to, read.text("body"), read.optional("replyTo")(_.asNumber.flatMap(_.toInt).getOrElse(unreadable(Message))),
      read.instant("createdAt")), read.optional("requestId")(read.string), outlooks)
  }
  def request(sender: Long, requestId: String, room: String, seq: Int): Row = Row(Request, Keys.request(sender, requestId),
    Json.obj("room" -> Json.fromString(room), "seq" -> Json.fromInt(seq)).noSpaces, Columns.empty)
  /** The room and the sequence of the post a request row names. */
  def request(row: Row): (String, Int) = { val read = fields(Request, row.body); (read.text("room"), read.int("seq")) }
  /** What retention needs of a message to delete its rows without reading it: the sender's id, 0 for none (`n1`), and
    * the request id of its post (`s1`, and `s2` holds a word exactly when there is one). `n2`: the part of the
    * creation time below its millisecond, in nanoseconds, so that the row decides a cutoff as the message does. */
  def due(stored: StoredMessage): Row = Row(Due, Keys.due(stored.message.room, stored.message.createdAt, stored.message.seq), "",
    Columns.empty.copy(s1 = stored.requestId.getOrElse(""), s2 = stored.requestId.fold("")(_ => "request"), n1 = stored.message.sender.fold(0L)(_.participantId),
      n2 = (stored.message.createdAt.getNano % 1000000).toLong))
  /** Whether the message of a `due` row was created before `cutoff`. */
  def dueBefore(row: Row, cutoff: Instant): Boolean = {
    val (millis, _) = Keys.due(row.key)
    Instant.ofEpochMilli(millis).plusNanos(row.columns.n2).isBefore(cutoff)
  }
  /** The key of the request row of a `due` row's message, where its post had a request id. */
  def dueRequest(row: Row): Option[String] = Option.when(row.columns.s2.nonEmpty)(Keys.request(row.columns.n1, row.columns.s1))

  // The record of declared ids.
  /** A declared id: when it was first installed and, while it is recorded as removed (`n1` is 1 then), when it left
    * the configuration; both the stamp of the installing unit, in milliseconds, which nothing reads. */
  def declared(id: String, firstInstalledAt: Long, removedAt: Option[Long]): Row = Row(DeclaredId, id,
    Json.obj("firstInstalledAt" -> Json.fromLong(firstInstalledAt), "removedAt" -> nullable(removedAt)(Json.fromLong)).noSpaces,
    Columns.empty.copy(n1 = if (removedAt.isEmpty) 0L else 1L))
  def declaredRemoved(row: Row): Boolean = row.columns.n1 == 1L
  def declaredSince(row: Row): Long = fields(DeclaredId, row.body).whole("firstInstalledAt")
}
