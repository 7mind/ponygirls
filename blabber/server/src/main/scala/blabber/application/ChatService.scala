package blabber.application

import blabber.domain.*
import blabber.storage.{ChatStore, ChatTransaction, Expired, NewParticipant}
import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import java.time.{Duration, Instant}
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*

final case class Attach(room: String, sessionKey: String, agent: AgentInfo, nick: String, about: String, accept: Accept, topic: Option[String])
final case class Detach(room: String, sessionKey: Option[String], handle: Option[String])
final case class Post(room: String, sessionKey: String, to: Vector[String], body: String, replyTo: Option[Int], requestId: String)
final case class Pull(room: String, sessionKey: String, after: Int, limit: Int, waitMs: Int, activity: Activity)
final case class History(room: String, before: Option[Int], limit: Int)

final case class ParticipantView(participant: Participant, presence: Presence)
final case class Attached(room: Room, participant: ParticipantView, cursor: Int, roster: Vector[ParticipantView])
final case class Posted(seq: Int, createdAt: Instant, recipients: Vector[RecipientOutlook], replayed: Boolean)
final case class Pulled(messages: Vector[Message], omitted: Int, next: Int)
final case class Roster(room: Room, participants: Vector[ParticipantView])

/** Every rule of the service, over a [[ChatStore]]. Attach, detach and post lock their room, so they are serial per
  * room; a pull and a history read lock nothing. A write is not cancelable from its admission to the store until its
  * commit has been announced to the room's waiting pulls: a caller that goes away cannot leave a committed message
  * unannounced. `background` is the same store through the admission reserved for work no request waits for. */
final class ChatService(
  store: ChatStore,
  background: ChatStore,
  signals: RoomSignals,
  limiter: PostLimiter,
  time: TimeSource,
  limits: Limits,
  presenceWindow: FiniteDuration,
  defaultRetentionDays: Int
) {
  import ChatService.*

  /** Stored timestamps keep milliseconds, which PostgreSQL and the wire format both hold exactly. */
  private val clock: IO[Instant] = time.now.map(_.truncatedTo(ChronoUnit.MILLIS))

  private def presence(participant: Participant, now: Instant): Presence =
    if (!participant.active) Presence.Left
    else if (participant.lastSeenAt.exists(seen => !seen.isBefore(now.minusMillis(presenceWindow.toMillis)))) Presence.Online
    else Presence.Away
  private def view(now: Instant)(participant: Participant): ParticipantView = ParticipantView(participant, presence(participant, now))
  /** Active participants first, then by handle; participants that left by the same order. */
  private def rosterOf(transaction: ChatTransaction, room: String, now: Instant): Vector[ParticipantView] =
    transaction.participants(room).sortBy(p => (!p.active, p.owner, p.nick, p.id)).map(view(now))
  private def outlook(sender: Participant, recipient: Participant, now: Instant): Outlook =
    if (!recipient.admits(sender.owner)) Outlook.NotAccepting
    else if (presence(recipient, now) != Presence.Online) Outlook.Away
    else recipient.activity match {
      case Activity.Busy => Outlook.Busy
      case Activity.Idle => Outlook.Idle
      case Activity.BlockedOnUser => Outlook.BlockedOnUser
      case Activity.IdleNoWake | Activity.Unknown => Outlook.IdleNoWake
    }

  def attach(caller: Principal, command: Attach): IO[Attached] = IO.defer {
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    check(command.agent.harness.matches(Syntax.Harness), "invalid agent harness")
    check(command.agent.sessionId.matches(Syntax.SessionId), "invalid agent sessionId")
    check(command.agent.username.matches(Syntax.Username), "invalid agent username")
    check(command.agent.hostname.matches(Syntax.Hostname), "invalid agent hostname")
    check(command.agent.model.matches(Syntax.Model), "invalid agent model")
    check(command.agent.effort.matches(Syntax.Effort), "invalid agent effort")
    check(command.sessionKey == command.agent.sessionKey, "sessionKey must be agent.harness, a colon and agent.sessionId")
    check(command.nick.matches(Syntax.Nick), "invalid nick")
    check(Syntax.plainText(command.about, Syntax.MaxAboutChars), s"about must be at most ${Syntax.MaxAboutChars} characters without control characters")
    check(command.topic.forall(Syntax.plainText(_, Syntax.MaxTopicChars)), s"topic must be at most ${Syntax.MaxTopicChars} characters without control characters")
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val found = transaction.lockOrCreateRoom(command.room, defaultRetentionDays, caller.userId, now)
        val present = transaction.participants(found.id)
        val own = present.find(p => p.owner == caller.userId && p.sessionKey == command.sessionKey)
        val active = present.filter(_.active)
        if (active.exists(p => p.owner == caller.userId && p.nick == command.nick && !own.exists(_.id == p.id)))
          throw Fault.conflict("nick is held by another active session of this account")
        if (!own.exists(_.active) && active.size >= limits.participantsPerRoom)
          throw Fault.conflict(s"room has ${limits.participantsPerRoom} active participants")
        val topic = command.topic.filter(_ != found.topic)
        if (topic.nonEmpty && found.lastSeq == Int.MaxValue) throw SequenceExhausted
        val head = if (topic.nonEmpty) found.lastSeq + 1 else found.lastSeq
        val participant = own match {
          case None =>
            transaction.insertParticipant(NewParticipant(found.id, caller.userId, command.nick, caller.kind, command.agent, command.sessionKey,
              command.about, command.accept, head, now))
          case Some(returning) =>
            val activity = if (returning.active) returning.activity else Activity.Unknown
            transaction.reattach(returning.id, command.nick, command.agent, command.about, command.accept, activity, now)
            returning.copy(nick = command.nick, agent = command.agent, about = command.about, accept = command.accept, activity = activity,
              lastSeenAt = Some(now), state = ParticipantState.Active, leftAt = None)
        }
        topic.foreach { text =>
          transaction.setTopic(found.id, text)
          transaction.appendMessage(Message(found.id, head, MessageKind.System, participant.id, participant.owner, participant.handle.text,
            participant.agent, Vector.empty, TopicPrefix + text, None, now), None, Vector.empty)
        }
        val room = found.copy(topic = topic.getOrElse(found.topic), lastSeq = head)
        (Attached(room, view(now)(participant), if (own.isEmpty) head else participant.ackedSeq, rosterOf(transaction, room.id, now)), topic.nonEmpty)
      }
    }.flatMap { case (attached, posted) => IO.whenA(posted)(signals.publish(command.room)).as(attached) })
  }

  def detach(caller: Principal, command: Detach): IO[Unit] = IO.defer {
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    val target: Participant => Boolean = (command.sessionKey, command.handle) match {
      case (Some(sessionKey), None) =>
        check(sessionKey.matches(Syntax.SessionKey), "invalid session key")
        p => p.owner == caller.userId && p.sessionKey == sessionKey
      case (None, Some(text)) =>
        val handle = Handle.parse(text).getOrElse(throw Fault.invalid("invalid handle"))
        if (!caller.admin && handle.owner != caller.userId) throw Fault.forbidden("handle of another account")
        // A handle addresses its active holder; one that left under it is addressed only when nobody holds it now.
        p => p.handle == handle
      case _ => throw Fault.invalid("exactly one of sessionKey and handle is required")
    }
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val matching = transaction.lockRoom(command.room).toVector.flatMap(room => transaction.participants(room.id)).filter(target)
        if (matching.isEmpty) throw Fault.notFound("no such participant")
        val leaving = matching.find(_.active)
        leaving.foreach { participant =>
          transaction.leave(participant.id, now)
          // Under the room's lock, as every post of this participant is counted: a later attach and post of the same
          // session cannot have its count dropped by this detach.
          limiter.forget(participant.id)
        }
        leaving.nonEmpty
      }
    }.flatMap(left => IO.whenA(left)(signals.publish(command.room))))
  }

  def post(caller: Principal, command: Post): IO[Posted] = IO.defer {
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    check(command.sessionKey.matches(Syntax.SessionKey), "invalid session key")
    check(command.requestId.matches(Syntax.RequestId), "requestId must be 1 to 128 printable ASCII characters")
    val bytes = command.body.getBytes(StandardCharsets.UTF_8).length
    check(bytes >= 1 && command.body.indexOf(0) < 0, "body must not be empty or contain NUL")
    if (bytes > limits.bodyBytes) throw Fault.tooLarge(s"body exceeds ${limits.bodyBytes} bytes")
    val addressed = command.to.map(text => Handle.parse(text).getOrElse(throw Fault.invalid("invalid recipient handle"))).distinct
    check(addressed.size <= limits.recipients, s"at most ${limits.recipients} recipients")
    check(command.replyTo.forall(_ >= 1), "invalid replyTo")
    val charged = new AtomicReference(Option.empty[PostLimiter.Charge])
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val room = transaction.lockRoom(command.room).getOrElse(throw NotParticipating)
        val present = transaction.participants(room.id)
        val sender = present.find(p => p.active && p.owner == caller.userId && p.sessionKey == command.sessionKey).getOrElse(throw NotParticipating)
        val others = present.filter(p => p.active && p.id != sender.id)
        def outlooks(recipients: Vector[Participant]): Vector[RecipientOutlook] = recipients.map(r => RecipientOutlook(r.handle.text, outlook(sender, r, now)))
        transaction.postByRequest(sender.id, command.requestId) match {
          case Some(original) => (Posted(original.message.seq, original.message.createdAt, original.outlooks, replayed = true), false)
          case None =>
            if (addressed.contains(sender.handle)) throw Fault.invalid("a participant cannot address itself")
            val recipients = addressed.map(handle => others.find(_.handle == handle).getOrElse(throw unknownRecipient(handle, others)))
            command.replyTo.foreach { seq =>
              if (!transaction.message(room.id, seq).exists(_.visibleToAccount(sender.owner))) throw Fault.invalid("replyTo names no message visible to the sender")
            }
            if (room.lastSeq == Int.MaxValue) throw SequenceExhausted
            limiter.admit(sender.id, command.body, now) match {
              case PostLimiter.Admission.Admitted(charge) => charged.set(Some(charge))
              case PostLimiter.Admission.RateLimited(retryAfter) => throw Fault.rateLimited(wholeSeconds(retryAfter))
              case PostLimiter.Admission.Saturated(retryAfter) => throw Fault.rateLimited(wholeSeconds(retryAfter))
              case PostLimiter.Admission.Duplicate => throw Fault.conflict("identical message sent within the duplicate window")
            }
            val message = Message(room.id, room.lastSeq + 1, MessageKind.Chat, sender.id, sender.owner, sender.handle.text, sender.agent,
              recipients.map(r => Recipient(r.id, r.owner, r.handle.text)), command.body, command.replyTo, now)
            val reported = outlooks(if (message.direct) recipients else others)
            transaction.appendMessage(message, Some(command.requestId), reported)
            (Posted(message.seq, message.createdAt, reported, replayed = false), true)
        }
      }
    }.onError { case _ => IO(charged.get.foreach(limiter.refund)) }
      .flatMap { case (posted, stored) => IO.whenA(stored)(signals.publish(command.room)).as(posted) })
  }

  def pull(caller: Principal, command: Pull): IO[Pulled] = IO.defer {
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    check(command.sessionKey.matches(Syntax.SessionKey), "invalid session key")
    check(command.after >= 0, "invalid after")
    check(command.limit >= 1 && command.limit <= limits.pullMaxLimit, s"limit must be 1 to ${limits.pullMaxLimit}")
    check(command.waitMs >= 0 && command.waitMs <= limits.pullMaxWait.toMillis, s"waitMs must be 0 to ${limits.pullMaxWait.toMillis}")
    // `next` is the head of the state the messages were read in: what commits later is neither returned nor passed.
    val read = clock.flatMap { now =>
      store.transaction { transaction =>
        val participant = transaction.participantBySession(command.room, caller.userId, command.sessionKey).filter(_.active).getOrElse(throw NotParticipating)
        if (!transaction.seen(participant.id, command.after, now, command.activity)) throw NotParticipating
        val pending = transaction.pending(participant, command.after, command.limit).getOrElse(throw NotParticipating)
        Pulled(pending.messages, pending.omitted, pending.head)
      }
    }
    if (command.waitMs == 0) read
    else signals.subscribe(command.room).use { subscription =>
      Deferred[IO, Unit].flatMap { expired =>
        // One timer for the whole request: a wake that shows nothing visible waits for the rest of it. At its end the
        // store is read once more: a post that committed in time is returned even when its announcement is late.
        (time.sleep(command.waitMs.millis) *> expired.complete(())).background.surround {
          def attempt: IO[Pulled] = subscription.arm.flatMap { committed =>
            read.flatMap { pulled =>
              if (pulled.messages.nonEmpty) IO.pure(pulled)
              else IO.race(committed, expired.get).flatMap {
                case Left(_) => attempt
                case Right(_) => read
              }
            }
          }
          attempt
        }
      }
    }
  }

  /** The room for a reader of it: a member account (a participant, active or left) or an administrator. A caller that
    * is neither learns nothing about the room's existence. */
  private def readable(transaction: ChatTransaction, caller: Principal, id: String): Room =
    transaction.room(id).filter(room => caller.admin || transaction.participants(room.id).exists(_.owner == caller.userId)).getOrElse(throw Fault.notFound("no such room"))

  def history(caller: Principal, command: History): IO[Vector[Message]] = IO.defer {
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    check(command.before.forall(_ >= 1), "invalid before")
    check(command.limit >= 1 && command.limit <= limits.historyMaxLimit, s"limit must be 1 to ${limits.historyMaxLimit}")
    store.transaction { transaction =>
      val room = readable(transaction, caller, command.room)
      transaction.history(room.id, Option.unless(caller.admin)(caller.userId), command.before, command.limit)
    }
  }

  def roster(caller: Principal, room: String): IO[Roster] = IO.defer {
    check(room.matches(Syntax.RoomId), "invalid room id")
    clock.flatMap(now => store.transaction { transaction =>
      val found = readable(transaction, caller, room)
      Roster(found, rosterOf(transaction, found.id, now))
    })
  }

  def rooms(caller: Principal): IO[Vector[Room]] = store.transaction(_.rooms(Option.unless(caller.admin)(caller.userId)))

  /** One retention pass through the background admission: each room in a transaction of its own, under the room's
    * lock. */
  def sweep: IO[Expired] = clock.flatMap { now =>
    IO(limiter.prune(now)) *> background.transaction(_.rooms(None).map(_.id)).flatMap(_.traverse { id =>
      background.transaction(transaction => transaction.lockRoom(id).fold(Expired(0, 0))(room => transaction.expire(room.id, now.minus(Duration.ofDays(room.retentionDays.toLong)))))
    }).map(_.foldLeft(Expired(0, 0))((sum, next) => Expired(sum.messages + next.messages, sum.participants + next.participants)))
  }
}

object ChatService {
  /** The body of the System message that records a topic change is this prefix and the topic. */
  val TopicPrefix = "topic: "
  /** How many active handles the refusal of an unknown recipient lists. */
  val RosterHint = 16

  private val NotParticipating = Fault.forbidden("no active participant of this account and session in the room")
  private val SequenceExhausted = Fault.conflict("room sequence is exhausted")

  private def check(condition: Boolean, message: => String): Unit = if (!condition) throw Fault.invalid(message)
  private def wholeSeconds(wait: Duration): Long = ((wait.toMillis + 999) / 1000).max(1)
  private def unknownRecipient(handle: Handle, others: Vector[Participant]): Fault = {
    val handles = others.map(_.handle.text).sorted
    val listed = if (handles.isEmpty) "none" else handles.take(RosterHint).mkString(", ") + (if (handles.size > RosterHint) s" and ${handles.size - RosterHint} more" else "")
    Fault.invalid(s"no active participant ${handle.text}; active: $listed")
  }
}
