package blabber.domain

import java.time.Instant
import ponygirls.auth.{Captured, Identified}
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
  case VersionMismatch extends FaultCode("version-mismatch")
}

/** The stable reasons of the wire contract (ruling R27): what a client must tell apart among refusals of one code. A
  * reason is set only where the caller may learn the fact behind it. `actor-mismatch`: a browser session's request whose
  * `X-Account-Actor` names another account (the callers of the account layer). */
enum FaultReason(val wire: String) {
  case DuplicateBody extends FaultReason("duplicate-body")
  case RoomArchived extends FaultReason("room-archived")
  case RoomFull extends FaultReason("room-full")
  case NickTaken extends FaultReason("nick-taken")
  case SequenceExhausted extends FaultReason("sequence-exhausted")
  case ReplyAudience extends FaultReason("reply-audience")
  case RecipientNotActive extends FaultReason("recipient-not-active")
  case ActorMismatch extends FaultReason("actor-mismatch")
}

/** A refusal the caller is told about. `message` is a fixed text, possibly with validated domain values (handles,
  * bounds): never a secret, a message body, SQL or exception text. Every conflict has a reason. */
final case class Fault(code: FaultCode, message: String, retryAfterSeconds: Option[Long], reason: Option[FaultReason])
  extends RuntimeException(code.wire) with NoStackTrace
object Fault {
  def unauthorized: Fault = Fault(FaultCode.Unauthorized, "invalid credentials", None, None)
  def forbidden(message: String): Fault = Fault(FaultCode.Forbidden, message, None, None)
  def notFound(message: String): Fault = Fault(FaultCode.NotFound, message, None, None)
  def invalid(message: String): Fault = Fault(FaultCode.Invalid, message, None, None)
  def invalid(message: String, reason: FaultReason): Fault = Fault(FaultCode.Invalid, message, None, Some(reason))
  def conflict(message: String, reason: FaultReason): Fault = Fault(FaultCode.Conflict, message, None, Some(reason))
  def tooLarge(message: String): Fault = Fault(FaultCode.TooLarge, message, None, None)
  def rateLimited(retryAfterSeconds: Long): Fault = Fault(FaultCode.RateLimited, "too many posts", Some(retryAfterSeconds), None)
}

/** A configuration the service refuses to start with. `message` is fixed text and key names, never a value. */
final case class ConfigFault(message: String) extends RuntimeException("config") with NoStackTrace

/** The type of an account (`auth.users[].type`): a person's or a service account. `whoami` reports it; it decides
  * nothing, and in particular not the kind of the participants the account's sessions create. */
enum AccountType(val wire: String) {
  case Agent extends AccountType("agent")
  case Human extends AccountType("human")
}
/** What a participant is: `attach` (a bearer token) creates agent sessions, `join` (a browser session) the one person
  * of an account in a room. The kind follows the credential, never the account's type. */
enum ParticipantKind { case Agent, Human }
enum ParticipantState { case Active, Left }
/** Whose messages a participant admits: every room member, or only sessions of its own owner. */
enum Accept { case Room, Own }
/** What an agent's client reports with each pull (ruling R24); a person's is Unknown, as is a session's before its
  * first pull. */
enum Activity { case Unknown, Busy, Idle, IdleNoWake, IdleBudgetSpent, IdleHeld, BlockedOnUser }
enum MessageKind { case Chat, System }
/** What a System message records. */
enum SystemEvent { case Topic, Archived, Unarchived }
enum Presence { case Online, Away, Left }
object Presence {
  /** Online: active and, for an agent session, seen within `window` of `now`; for a person, while a live tab's report
    * stands (ruling R31), within `window` of its latest report: a withdrawn report is Away at once, whatever the last
    * sight. Away: active and not Online; Left: not active. */
  def of(participant: Participant, now: Instant, window: FiniteDuration): Presence = {
    val sight = if (participant.kind == ParticipantKind.Human) participant.reportedAt else participant.lastSeenAt
    if (!participant.active) Presence.Left
    else if (sight.exists(seen => !seen.isBefore(now.minusMillis(window.toMillis)))) Presence.Online
    else Presence.Away
  }
}
enum Outlook { case Busy, Idle, IdleNoWake, BudgetSpent, BudgetRestored, Held, BlockedOnUser, Away, NotAccepting, Present, Unknown }
object Outlook {
  /** Rule R25: what the sender of a message (`senderKind`, `senderAccount`) can expect of one recipient when it is posted
    * at `now`; `addressee`: the message is direct and names the recipient. A person is Present while it is Online by
    * [[Presence.of]] (a live tab's report stands, R31), otherwise Away. For an agent session the first that applies: NotAccepting (it admits only its own
    * account and the sender's is another), Away (not seen within the window), then by the activity it last reported;
    * a spent wake budget is restored only by a direct message to it from its own account's person. */
  def of(recipient: Participant, now: Instant, presenceWindow: FiniteDuration, senderKind: ParticipantKind, senderAccount: String, addressee: Boolean): Outlook = {
    val online = Presence.of(recipient, now, presenceWindow) == Presence.Online
    recipient.kind match {
      case ParticipantKind.Human => if (online) Outlook.Present else Outlook.Away
      case ParticipantKind.Agent =>
        if (!recipient.admits(senderAccount)) Outlook.NotAccepting
        else if (!online) Outlook.Away
        else recipient.activity match {
          case Activity.Busy => Outlook.Busy
          case Activity.BlockedOnUser => Outlook.BlockedOnUser
          case Activity.IdleHeld => Outlook.Held
          case Activity.IdleNoWake => Outlook.IdleNoWake
          case Activity.Idle => Outlook.Idle
          case Activity.Unknown => Outlook.Unknown
          case Activity.IdleBudgetSpent =>
            if (addressee && senderKind == ParticipantKind.Human && senderAccount == recipient.owner) Outlook.BudgetRestored else Outlook.BudgetSpent
        }
    }
  }
}

/** How a request was authenticated. A bearer token acts for agent sessions; a browser session for the person. */
enum CredentialKind { case Bearer, BrowserSession }

/** The caller of the service, as the account layer establishes it for one request. `accountId` is the owner part of
  * every handle the account holds; `credentialId` names the credential (a configured token id, `issued-<uuid>` or
  * `session-<uuid>`). `accountAdministrator` is the account's flag; administrator power exists only on a browser
  * session: [[administrator]]. `check` reads the caller again in the transaction that performs a protected effect or
  * read ([[CallerCheck]]). */
final case class Caller(
  accountId: String,
  accountType: AccountType,
  displayName: String,
  credential: CredentialKind,
  credentialId: String,
  accountAdministrator: Boolean,
  check: CallerCheck
) {
  def administrator: Boolean = accountAdministrator && credential == CredentialKind.BrowserSession
  /** The caller as the account system has it now, judged by `standing`, which the store's transaction offers for the
    * state it reads and writes; `unauthorized` once the credential no longer authenticates the account. */
  def current(standing: CallerStanding): Caller = check.current(this, standing)
}

/** How a caller is read again inside the chat store's transaction that performs a protected effect or read, after its
  * waits (a room lock, the embedding wait, a retry of a read): its credential still authenticates the same account and
  * credential, and its role is the account's now. Raises `unauthorized` otherwise. */
trait CallerCheck {
  def current(caller: Caller, standing: CallerStanding): Caller
}
object CallerCheck {
  /** The caller as it was admitted: for a service without an account system (the application's own tests). */
  val Admitted: CallerCheck = (caller, _) => caller
}

/** The account system as one transaction of the chat store sees it: its judgement of a credential in the state of the
  * store that the transaction reads and writes. A store's transaction offers it; a [[CallerCheck]] asks it. */
trait CallerStanding {
  /** The credential the account layer captured for a caller, as the account system has it in that state: empty once it
    * no longer authenticates the same account and credential, otherwise with the display name and the effective role
    * now. */
  def of(captured: Captured): Option[Identified]
}

/** Who reads a room through the account-level reads (history, roster, the room list): the account; whether it may
  * read rooms of which it is no member (an administrator); whether direct messages between other accounts are
  * included (only an administrator who asked, where the service allows it). */
final case class Reader(account: String, anyRoom: Boolean, othersDirect: Boolean)

/** `owner/nick`. The owner is assigned by the server; a handle addresses the active participant holding it. */
final case class Handle(owner: String, nick: String) {
  def text: String = owner + Handle.Separator + nick
}
object Handle {
  val Separator = "/"
  /** The owner of a handle as it is written ([[Handle.text]]): what precedes the separator, which no owner holds. */
  def ownerOf(text: String): String = text.split(Separator, 2).head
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

/** An administrator's archive of a room: when and by which account. */
final case class Archive(at: Instant, by: String)

final case class Room(id: String, topic: String, retentionDays: Int, lastSeq: Int, createdBy: String, createdAt: Instant, archived: Option[Archive])

/** `agent` and `sessionKey` are present exactly for kind Agent; `displayName` is the account's display name for kind
  * Human (as it was at the person's last join) and empty for an agent. For a person, `ackedSeq` is the read mark, and
  * `reportedAt` the time of the latest report of a live tab that shows the room while one reports (ruling R31): empty
  * once the last report ended, and always for an agent. `lastSeenAt` is the last sight, which a report's end leaves. */
final case class Participant(
  id: Long,
  room: String,
  owner: String,
  nick: String,
  kind: ParticipantKind,
  displayName: String,
  agent: Option[AgentInfo],
  sessionKey: Option[String],
  about: String,
  state: ParticipantState,
  accept: Accept,
  ackedSeq: Int,
  lastSeenAt: Option[Instant],
  activeSince: Instant,
  activity: Activity,
  leftAt: Option[Instant],
  reportedAt: Option[Instant]
) {
  def handle: Handle = Handle(owner, nick)
  def active: Boolean = state == ParticipantState.Active
  /** Whether this participant admits what `senderOwner` sends (rule "accept"). */
  def admits(senderOwner: String): Boolean = accept == Accept.Room || senderOwner == owner
}

/** An addressee of a direct message, with the handle it held when the message was posted. */
final case class Recipient(participantId: Long, owner: String, handle: String)

/** The participant that posted a message or caused a System message, with the handle and kind it had then. */
final case class Sender(participantId: Long, handle: String, kind: ParticipantKind)

/** `actor` is the account that posted the message or caused the event. `sender` is absent only for a System message
  * that no participant of the room caused (archive, unarchive); `event` is present exactly for a System message.
  * `to` is empty for a room message (and for a System message), otherwise the addressees of a direct message.
  * `agent` is the sender's self-description as it was when the message was posted, present exactly when the sender is
  * an agent session. */
final case class Message(
  room: String,
  seq: Int,
  kind: MessageKind,
  actor: String,
  sender: Option[Sender],
  agent: Option[AgentInfo],
  event: Option[SystemEvent],
  to: Vector[Recipient],
  body: String,
  replyTo: Option[Int],
  createdAt: Instant
) {
  def direct: Boolean = to.nonEmpty
  /** `pull`: what others sent or caused in the room or sent to this participant, from accounts it admits; never what it
    * caused itself. */
  def deliverableTo(participant: Participant): Boolean =
    !sender.exists(_.participantId == participant.id) && (!direct || to.exists(_.participantId == participant.id)) && participant.admits(actor)
  /** The account-level reads (history, the room list's counts): room messages, direct messages to which the reader's
    * account is a party (the account of the sender or of a recipient), and the others only when it reads them. */
  def visibleTo(reader: Reader): Boolean = !direct || reader.othersDirect || actor == reader.account || to.exists(_.owner == reader.account)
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

object Limits {
  /** The largest `bodyBytes` a configuration permits. */
  val MaxBodyBytes: Int = 1024 * 1024
  /** The largest `recipients` a configuration permits. */
  val MaxRecipients: Int = 256
  /** The largest `participantsPerRoom` a configuration permits. */
  val MaxParticipantsPerRoom: Int = 1024
}

/** The limits of the live socket (`live`). Per account and per browser session: how many sockets may be open at once.
  * Per socket: the largest text frame the browser may send, and how many frames and bytes may wait to be written
  * (the server's pongs and control pings; hints are not queued but taken from the socket's pending set when sent). */
final case class LiveLimits(socketsPerAccount: Int, socketsPerSession: Int, frameBytes: Int, queuedFrames: Int, queuedBytes: Int)

/** The shapes of identifiers and free text. Each pattern matches a whole string. */
object Syntax {
  /** User ids are the owner part of handles. */
  val UserId = "[a-z0-9][a-z0-9._-]{0,31}"
  val RoomId = "[a-z0-9][a-z0-9._-]{0,62}"
  val Nick = "[a-z0-9][a-z0-9._-]{0,31}"
  /** The nick of every person's participant; `attach` refuses it. */
  val PersonNick = "human"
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
