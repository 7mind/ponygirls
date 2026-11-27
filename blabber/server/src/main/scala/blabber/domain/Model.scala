package blabber.domain

import java.time.Instant
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NoStackTrace

/** The stable failure codes of the wire contract. */
enum FaultCode(val wire: String) {
  case Unauthorized extends FaultCode("unauthorized")
  case Forbidden extends FaultCode("forbidden")
  case NotFound extends FaultCode("not-found")
  case Invalid extends FaultCode("invalid")
  case Conflict extends FaultCode("conflict")
  case RateLimited extends FaultCode("rate-limited")
  case TooLarge extends FaultCode("too-large")
  case Unavailable extends FaultCode("unavailable")
}

/** A refusal the caller is told about. `message` is a fixed text, possibly with validated domain values (handles,
  * bounds): never a secret, a message body, SQL or exception text. */
final case class Fault(code: FaultCode, message: String, retryAfterSeconds: Option[Long]) extends RuntimeException(code.wire) with NoStackTrace
object Fault {
  def unauthorized: Fault = Fault(FaultCode.Unauthorized, "invalid credentials", None)
  def forbidden(message: String): Fault = Fault(FaultCode.Forbidden, message, None)
  def notFound(message: String): Fault = Fault(FaultCode.NotFound, message, None)
  def invalid(message: String): Fault = Fault(FaultCode.Invalid, message, None)
  def conflict(message: String): Fault = Fault(FaultCode.Conflict, message, None)
  def tooLarge(message: String): Fault = Fault(FaultCode.TooLarge, message, None)
  def rateLimited(retryAfterSeconds: Long): Fault = Fault(FaultCode.RateLimited, "too many posts", Some(retryAfterSeconds))
}

/** A configuration the service refuses to start with. `message` is fixed text and key names, never a value. */
final case class ConfigFault(message: String) extends RuntimeException("config") with NoStackTrace

/** The type of an account (`auth.users[].type`): a person's or a service account. `whoami` reports it; it decides
  * nothing, and in particular not the kind of the participants the account's sessions create. */
enum AccountType(val wire: String) {
  case Agent extends AccountType("agent")
  case Human extends AccountType("human")
}
/** What a participant is: `attach` creates agent sessions; `Human` is reserved for people posting from a dashboard. */
enum ParticipantKind { case Agent, Human }
enum ParticipantState { case Active, Left }
/** Whose messages a participant admits: every room member, or only sessions of its own owner. */
enum Accept { case Room, Own }
enum Activity { case Unknown, Busy, Idle, IdleNoWake, BlockedOnUser }
enum MessageKind { case Chat, System }
enum Presence { case Online, Away, Left }
enum Outlook { case Busy, Idle, IdleNoWake, BlockedOnUser, Away, NotAccepting }

/** The authenticated account of a request. `userId` is the owner part of every handle the account holds. */
final case class Principal(userId: String, accountType: AccountType, displayName: String, admin: Boolean, tokenId: String)

/** `owner/nick`. The owner is assigned by the server; a handle addresses the active participant holding it. */
final case class Handle(owner: String, nick: String) {
  def text: String = owner + Handle.Separator + nick
}
object Handle {
  val Separator = "/"
  def parse(text: String): Option[Handle] = text.split(Separator, -1) match {
    case Array(owner, nick) if owner.matches(Syntax.UserId) && nick.matches(Syntax.Nick) => Some(Handle(owner, nick))
    case _ => None
  }
}

/** What a client says about its agent session at attach. Self-reported and unverified: shown to room members, never
  * used to decide who may do or see what. `username`, `hostname`, `model` and `effort` are empty when unknown. */
final case class AgentInfo(username: String, hostname: String, harness: String, sessionId: String, model: String, effort: String) {
  /** The session key a participant of this agent attaches with. */
  def sessionKey: String = harness + AgentInfo.KeySeparator + sessionId
}
object AgentInfo {
  val KeySeparator = ":"
}

final case class Room(id: String, topic: String, retentionDays: Int, lastSeq: Int, createdBy: String, createdAt: Instant)

final case class Participant(
  id: Long,
  room: String,
  owner: String,
  nick: String,
  kind: ParticipantKind,
  agent: AgentInfo,
  sessionKey: String,
  about: String,
  state: ParticipantState,
  accept: Accept,
  ackedSeq: Int,
  lastSeenAt: Option[Instant],
  activity: Activity,
  leftAt: Option[Instant]
) {
  def handle: Handle = Handle(owner, nick)
  def active: Boolean = state == ParticipantState.Active
  /** Whether this participant admits what `senderOwner` sends (rule "accept"). */
  def admits(senderOwner: String): Boolean = accept == Accept.Room || senderOwner == owner
}

/** An addressee of a direct message, with the handle it held when the message was posted. */
final case class Recipient(participantId: Long, owner: String, handle: String)

/** `to` is empty for a room message (and for a System message), otherwise the addressees of a direct message.
  * `agent` is the sender's self-description as it was when the message was posted. */
final case class Message(
  room: String,
  seq: Int,
  kind: MessageKind,
  senderId: Long,
  senderOwner: String,
  senderHandle: String,
  agent: AgentInfo,
  to: Vector[Recipient],
  body: String,
  replyTo: Option[Int],
  createdAt: Instant
) {
  def direct: Boolean = to.nonEmpty
  /** `pull`: what others sent to the room or to this participant, from senders it admits; never its own. */
  def deliverableTo(participant: Participant): Boolean =
    senderId != participant.id && (!direct || to.exists(_.participantId == participant.id)) && participant.admits(senderOwner)
  /** `history`: room messages, and direct messages whose sender or a recipient is a participant of that account. */
  def visibleToAccount(owner: String): Boolean = !direct || senderOwner == owner || to.exists(_.owner == owner)
}

/** What a post tells its sender to expect of one recipient, as it was when the message was posted. */
final case class RecipientOutlook(handle: String, outlook: Outlook)

/** The request limits of the configuration (`limits`). */
final case class Limits(
  bodyBytes: Int,
  recipients: Int,
  participantsPerRoom: Int,
  postsPerMinute: Int,
  duplicateWindow: FiniteDuration,
  pullMaxWait: FiniteDuration,
  pullMaxLimit: Int,
  historyMaxLimit: Int
)

/** The shapes of identifiers and free text. Each pattern matches a whole string. */
object Syntax {
  /** User ids are the owner part of handles. */
  val UserId = "[a-z0-9][a-z0-9._-]{0,31}"
  val RoomId = "[a-z0-9][a-z0-9._-]{0,62}"
  val Nick = "[a-z0-9][a-z0-9._-]{0,31}"
  val Harness = "[a-z0-9-]{1,16}"
  val SessionId = "[A-Za-z0-9._-]{1,128}"
  /** A session key is its agent's harness, a colon and that harness's session id, and has this shape of its own:
    * the harness of a session that attaches has letters only. */
  val SessionKey = "[a-z]{1,16}:[A-Za-z0-9._-]{1,128}"
  /** Empty, or the given shape: what a client cannot tell is empty. */
  val Username = "[A-Za-z0-9._@-]{0,64}"
  val Hostname = "[A-Za-z0-9.-]{0,253}"
  val Model = "[A-Za-z0-9._:/@+-]{0,200}"
  val Effort = "[a-z0-9-]{0,16}"
  /** 1..128 printable ASCII characters. */
  val RequestId = "[\\x20-\\x7E]{1,128}"
  val MaxAboutChars = 200
  val MaxTopicChars = 200

  /** At most `maxChars` code points, none of them a control character. */
  def plainText(text: String, maxChars: Int): Boolean =
    text.codePointCount(0, text.length) <= maxChars && text.codePoints().noneMatch(point => Character.isISOControl(point))
}
