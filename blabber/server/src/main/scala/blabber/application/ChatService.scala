package blabber.application

import blabber.domain.*
import blabber.retrieval.MessageIndexer
import blabber.storage.{ChatStore, ChatTransaction, Expired, HistoryPage, NewParticipant, RoomSummary, SessionPull}
import ponygirls.storage.StorageFailureClass
import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import java.time.{Duration, Instant}
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import scala.concurrent.duration.*

final case class Attach(room: String, sessionKey: String, agent: AgentInfo, nick: String, about: String, accept: Accept, topic: Option[String])
final case class Detach(room: String, sessionKey: Option[String], handle: Option[String])
final case class Post(room: String, sessionKey: String, to: Vector[String], body: String, replyTo: Option[Int], requestId: String)
final case class Pull(room: String, sessionKey: String, after: Int, limit: Int, waitMs: Int, activity: Activity)
final case class History(room: String, before: Option[Int], after: Option[Int], limit: Int, othersDirect: Boolean)
final case class Join(room: String, about: String, topic: Option[String])
final case class Say(room: String, to: Vector[String], body: String, replyTo: Option[Int], requestId: String)
final case class MarkRead(room: String, seq: Int)
final case class ArchiveRoom(room: String, archived: Boolean)

final case class ParticipantView(participant: Participant, presence: Presence)
final case class Attached(room: Room, participant: ParticipantView, cursor: Int, roster: Vector[ParticipantView])
final case class Joined(room: Room, participant: ParticipantView, readSeq: Int, roster: Vector[ParticipantView])
final case class Posted(seq: Int, createdAt: Instant, recipients: Vector[RecipientOutlook], replayed: Boolean)
final case class Pulled(messages: Vector[Message], omitted: Int, next: Int)
/** `next`: the cursor of the following forward read (the cursor rule of history). */
final case class HistoryResult(messages: Vector[Message], head: Int, next: Int)
final case class Roster(room: Room, participants: Vector[ParticipantView])
/** One retention pass: what it deleted and marked, and the rooms it left to the next pass because the store refused
  * their unit of work, each with the class of the refusal. */
final case class Swept(expired: Expired, left: Vector[(String, StorageFailureClass)])

/** Every rule of the service, over a [[ChatStore]]. Every write (attach, join, detach, leave, post, say, archive) takes
  * the exclusion of its room ([[ChatTransaction.lockRoom]]), so writes are serial per room; a pull, a read mark and a
  * person's report acknowledge without it, a pull through the store's own operation for it ([[ChatStore.pull]]), and
  * history, the roster, the room list and the live hints' reads are units of work that only read ([[ChatStore.read]]). A failure of the store itself is raised as the store gave it
  * ([[StoreFailures]]): what a route answers for it is the transport's. A write is not cancelable
  * from its admission to the store until its commit has been announced: to the room's waiting pulls (when it stored a
  * message or ended a participant) and to the commit listener (whenever it changed the room). A caller that goes away
  * therefore cannot leave a committed change unannounced. `background` is the same store through the admission reserved
  * for work no request waits for, where the store has one: connections of its own on PostgreSQL; on ClickHouse an
  * admission of its units that only read (the live hints' reads, retention's read of the room ids), while its units
  * that may write wait in the one queue with the requests'; the in-memory store has none. `othersDirectAllowed`: whether an administrator on a browser session may ask for
  * direct messages between other accounts. `indexer` projects every Chat message it stores into the search index in the
  * transaction that stores it. `moderationLog` receives one line per moderation call: the administrator's
  * account, the room and the target handle, nothing else. */
final class ChatService(
  store: ChatStore,
  background: ChatStore,
  signals: RoomSignals,
  limiter: PostLimiter,
  time: TimeSource,
  val limits: Limits,
  presenceWindow: FiniteDuration,
  defaultRetentionDays: Int,
  othersDirectAllowed: Boolean,
  listener: CommitListener,
  indexer: MessageIndexer,
  moderationLog: String => IO[Unit]
) extends PersonPresence with LiveReads {
  import ChatService.*

  /** Stored timestamps keep milliseconds, which the store and the wire format both hold exactly. */
  private val clock: IO[Instant] = time.now.map(_.truncatedTo(ChronoUnit.MILLIS))

  /** Ruling R31 for a person (its live tabs' report), the presence window for an agent session ([[Presence.of]]). */
  private def presence(participant: Participant, now: Instant): Presence = Presence.of(participant, now, presenceWindow)
  private def view(now: Instant)(participant: Participant): ParticipantView = ParticipantView(participant, presence(participant, now))
  /** Active participants first, then by handle; participants that left by the same order. */
  private def ordered(participants: Vector[Participant]): Vector[Participant] = participants.sortBy(p => (!p.active, p.owner, p.nick, p.id))
  private def rosterOf(transaction: ChatTransaction, room: String, now: Instant): Vector[ParticipantView] =
    ordered(transaction.participants(room)).map(view(now))

  /** After a commit that changed `room`: wakes its waiting pulls when the change can matter to them (a message, a
    * participant that ended), then tells the listener. */
  private def committed(room: String, head: Int, wake: Boolean): IO[Unit] = IO.whenA(wake)(signals.publish(room)) *> listener.committed(room, head)

  private def bearer(caller: Caller): Unit = if (caller.credential != CredentialKind.Bearer) throw NeedsBearer
  private def browser(caller: Caller): Unit = if (caller.credential != CredentialKind.BrowserSession) throw NeedsBrowser

  /** The topic change of an attach or a join: the System message, recorded by the participant that caused it. */
  private def topicMessage(room: String, seq: Int, participant: Participant, topic: String, now: Instant): Message =
    Message(room, seq, MessageKind.System, participant.owner, Some(Sender(participant.id, participant.handle.text, participant.kind)), participant.agent,
      Some(SystemEvent.Topic), Vector.empty, topic, None, now)

  def attach(caller: Caller, command: Attach): IO[Attached] = IO.defer {
    bearer(caller)
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    check(command.agent.harness.matches(Syntax.Harness), "invalid agent harness")
    check(command.agent.sessionId.matches(Syntax.SessionId), "invalid agent sessionId")
    check(command.agent.username.matches(Syntax.Username), "invalid agent username")
    check(command.agent.hostname.matches(Syntax.Hostname), "invalid agent hostname")
    check(command.agent.model.matches(Syntax.Model), "invalid agent model")
    check(command.agent.effort.matches(Syntax.Effort), "invalid agent effort")
    check(command.sessionKey.matches(Syntax.SessionKey), "invalid session key")
    check(command.sessionKey == command.agent.sessionKey, "sessionKey must be agent.harness, a colon and agent.sessionId")
    check(command.nick.matches(Syntax.Nick), "invalid nick")
    check(command.nick != Syntax.PersonNick, s"the nick ${Syntax.PersonNick} is reserved for people")
    check(Syntax.plainText(command.about, Syntax.MaxAboutChars), s"about must be at most ${Syntax.MaxAboutChars} characters without control characters")
    check(command.topic.forall(Syntax.plainText(_, Syntax.MaxTopicChars)), s"topic must be at most ${Syntax.MaxTopicChars} characters without control characters")
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val found = transaction.lockOrCreateRoom(command.room, defaultRetentionDays, caller.accountId, now)
        val present = transaction.participants(found.id)
        val own = present.find(p => p.owner == caller.accountId && p.sessionKey.contains(command.sessionKey))
        // After every lock the attach waits for (the room's, then its participant's row): the credential still
        // authenticates the account, before anything is written.
        transaction.lockParticipants(own.map(_.id).toVector)
        caller.current(transaction.standing)
        if (found.archived.nonEmpty) throw RoomArchived
        val active = present.filter(_.active)
        if (active.exists(p => p.owner == caller.accountId && p.nick == command.nick && !own.exists(_.id == p.id)))
          throw Fault.conflict("nick is held by another active session of this account", FaultReason.NickTaken)
        if (!own.exists(_.active) && active.size >= limits.participantsPerRoom) throw roomFull(limits.participantsPerRoom)
        val topic = command.topic.filter(_ != found.topic)
        if (topic.nonEmpty && found.lastSeq == Int.MaxValue) throw SequenceExhausted
        val head = if (topic.nonEmpty) found.lastSeq + 1 else found.lastSeq
        val participant = own match {
          case None =>
            transaction.insertParticipant(NewParticipant(found.id, caller.accountId, command.nick, ParticipantKind.Agent, "", Some(command.agent),
              Some(command.sessionKey), command.about, command.accept, head, Some(now), now))
          case Some(returning) =>
            // A participant that left starts without a reported activity. An active one keeps what its pulls report:
            // a pull holds no room lock, so the row may be newer than `returning`, and the result is the row.
            transaction.reattach(returning.id, command.nick, command.agent, command.about, command.accept, Option.unless(returning.active)(Activity.Unknown), now)
        }
        topic.foreach { text =>
          transaction.setTopic(found.id, text)
          transaction.appendMessage(topicMessage(found.id, head, participant, text, now), None, Vector.empty)
        }
        val room = found.copy(topic = topic.getOrElse(found.topic), lastSeq = head)
        (Attached(room, view(now)(participant), if (own.isEmpty) head else participant.ackedSeq, rosterOf(transaction, room.id, now)), topic.nonEmpty)
      }
    }.flatTap { case (attached, posted) => committed(command.room, attached.room.lastSeq, wake = posted) }.map(_._1))
  }

  def join(caller: Caller, command: Join): IO[Joined] = IO.defer {
    browser(caller)
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    check(Syntax.plainText(command.about, Syntax.MaxAboutChars), s"about must be at most ${Syntax.MaxAboutChars} characters without control characters")
    check(command.topic.forall(Syntax.plainText(_, Syntax.MaxTopicChars)), s"topic must be at most ${Syntax.MaxTopicChars} characters without control characters")
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val found = transaction.lockOrCreateRoom(command.room, defaultRetentionDays, caller.accountId, now)
        val present = transaction.participants(found.id)
        val own = present.find(p => p.kind == ParticipantKind.Human && p.owner == caller.accountId)
        // After the room's lock and the person's row: the session still authenticates the account; its display name is
        // the one now.
        transaction.lockParticipants(own.map(_.id).toVector)
        val person = caller.current(transaction.standing)
        if (found.archived.nonEmpty) throw RoomArchived
        if (!own.exists(_.active) && present.count(_.active) >= limits.participantsPerRoom) throw roomFull(limits.participantsPerRoom)
        val topic = command.topic.filter(_ != found.topic)
        if (topic.nonEmpty && found.lastSeq == Int.MaxValue) throw SequenceExhausted
        val head = if (topic.nonEmpty) found.lastSeq + 1 else found.lastSeq
        val joined = own match {
          case None =>
            // A join is not a sight of the person: only the live socket's report is (PersonPresence).
            transaction.insertParticipant(NewParticipant(found.id, caller.accountId, Syntax.PersonNick, ParticipantKind.Human, person.displayName, None, None,
              command.about, Accept.Room, head, None, now))
          case Some(returning) => transaction.rejoin(returning.id, person.displayName, command.about, now)
        }
        topic.foreach { text =>
          transaction.setTopic(found.id, text)
          transaction.appendMessage(topicMessage(found.id, head, joined, text, now), None, Vector.empty)
        }
        val room = found.copy(topic = topic.getOrElse(found.topic), lastSeq = head)
        (Joined(room, view(now)(joined), joined.ackedSeq, rosterOf(transaction, room.id, now)), topic.nonEmpty)
      }
    }.flatTap { case (joined, posted) => committed(command.room, joined.room.lastSeq, wake = posted) }.map(_._1))
  }

  /** Ends `target`'s participation if it is active, under the room's lock already held: its count is taken with it. */
  private def end(transaction: ChatTransaction, target: Participant, now: Instant): Option[PostLimiter.Held] =
    Option.when(target.active) {
      transaction.leave(target.id, now)
      // Taken under the room's lock, as every post of this participant is counted: what the participant posts after
      // returning is not part of it.
      limiter.held(target.id)
    }
  /** After a commit that ended participants: only a commit that is known drops their counts. */
  private def ended(room: Room, held: Vector[PostLimiter.Held]): IO[Unit] =
    IO.whenA(held.nonEmpty)(IO(held.foreach(limiter.forget)) *> committed(room.id, room.lastSeq, wake = true))

  def detach(caller: Caller, command: Detach): IO[Unit] = IO.defer {
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    val (target, moderated): (Participant => Boolean, Option[Handle]) = (command.sessionKey, command.handle) match {
      case (Some(sessionKey), None) =>
        bearer(caller)
        check(sessionKey.matches(Syntax.SessionKey), "invalid session key")
        ((p: Participant) => p.owner == caller.accountId && p.sessionKey.contains(sessionKey), None)
      case (None, Some(text)) =>
        val handle = Handle.parse(text).getOrElse(throw Fault.invalid("invalid handle"))
        val own = handle.owner == caller.accountId
        if (!own && !caller.administrator) throw OtherAccountsHandle
        // A handle addresses its active holder; one that left under it is addressed only when nobody holds it now.
        ((p: Participant) => p.handle == handle, Option.unless(own)(handle))
      case _ => throw Fault.invalid("exactly one of sessionKey and handle is required")
    }
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val locked = transaction.lockRoom(command.room)
        val matching = locked.toVector.flatMap(room => transaction.participants(room.id).filter(target))
        // After the room's lock and the row it ends: the credential still authenticates, and a moderation still has the
        // role now, judged before the room's existence is (one that lost the role learns nothing of the room).
        transaction.lockParticipants(matching.filter(_.active).map(_.id))
        val checked = caller.current(transaction.standing)
        if (moderated.nonEmpty && !checked.administrator) throw OtherAccountsHandle
        val room = locked.getOrElse(throw NoSuchParticipant)
        if (matching.isEmpty) throw NoSuchParticipant
        (room, matching.find(_.active).flatMap(end(transaction, _, now)).toVector)
      }
      // Only a detach that is known to be committed drops the count: after a rollback the participant is still active.
    }.flatMap { case (room, held) =>
      ended(room, held) *> moderated.traverse_(handle => moderationLog(s"moderation action=detach account=${caller.accountId} room=${room.id} target=${handle.text}"))
    })
  }

  def leave(caller: Caller, room: String): IO[Unit] = IO.defer {
    browser(caller)
    check(room.matches(Syntax.RoomId), "invalid room id")
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val locked = transaction.lockRoom(room)
        val person = locked.flatMap(found => transaction.person(found.id, caller.accountId))
        // After the room's lock and the person's row.
        transaction.lockParticipants(person.map(_.id).toVector)
        caller.current(transaction.standing)
        val found = locked.getOrElse(throw NoSuchParticipant)
        (found, end(transaction, person.getOrElse(throw NoSuchParticipant), now).toVector)
      }
    }.flatMap((found, held) => ended(found, held)))
  }

  /** One message of a participant (`post`) or a person (`say`). The request id is looked up first, under the room's
    * lock, for the caller's participant whether it is active or has left: a stored message is replayed with its
    * original result. Only a message that is not stored needs a room that is not archived and an active sender. */
  private def write(caller: Caller, roomId: String, requestId: String, to: Vector[String], body: String, replyTo: Option[Int],
    sender: ChatTransaction => Option[Participant], notParticipating: Fault): IO[Posted] = IO.defer {
    check(roomId.matches(Syntax.RoomId), "invalid room id")
    check(requestId.matches(Syntax.RequestId), "requestId must be 1 to 128 printable ASCII characters")
    val bytes = body.getBytes(StandardCharsets.UTF_8).length
    check(bytes >= 1 && body.indexOf(0) < 0, "body must not be empty or contain NUL")
    if (bytes > limits.bodyBytes) throw Fault.tooLarge(s"body exceeds ${limits.bodyBytes} bytes")
    val addressed = to.map(text => Handle.parse(text).getOrElse(throw Fault.invalid("invalid recipient handle"))).distinct
    check(addressed.size <= limits.recipients, s"at most ${limits.recipients} recipients")
    check(replyTo.forall(_ >= 1), "invalid replyTo")
    val charged = new AtomicReference(Option.empty[PostLimiter.Charge])
    // Set when the transaction's work has ended: a failure after that is a failed commit, whose outcome is unknown.
    val worked = new AtomicBoolean(false)
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val room = transaction.lockRoom(roomId).getOrElse(throw notParticipating)
        // After the room's lock, the last wait of a post: it writes no row another transaction can hold (the room's row
        // is locked, the message's rows are new; no participant's row is written).
        caller.current(transaction.standing)
        val own = sender(transaction).filter(_.room == room.id).getOrElse(throw notParticipating)
        transaction.postByRequest(own.id, requestId) match {
          case Some(original) => (Posted(original.message.seq, original.message.createdAt, original.outlooks, replayed = true), None)
          case None =>
            if (room.archived.nonEmpty) throw RoomArchived
            if (!own.active) throw notParticipating
            val present = transaction.participants(room.id)
            val others = present.filter(p => p.active && p.id != own.id)
            if (addressed.contains(own.handle)) throw Fault.invalid("a participant cannot address itself")
            val recipients = addressed.map(handle => others.find(_.handle == handle).getOrElse(throw unknownRecipient(handle, present.filter(_.active))))
            replyTo.foreach { seq =>
              val target = transaction.message(room.id, seq).filter(_.visibleTo(Reader(own.owner, anyRoom = false, othersDirect = false)))
                .getOrElse(throw Fault.invalid("replyTo names no message visible to the sender"))
              // Every reader of a reply learns its target: a reply to a direct message reaches only that message's parties.
              if (target.direct) {
                val parties = target.to.map(_.owner).toSet + target.actor
                if (recipients.isEmpty || !recipients.forall(r => parties(r.owner))) throw ReplyBeyondParties
              }
            }
            if (room.lastSeq == Int.MaxValue) throw SequenceExhausted
            limiter.admit(own.id, requestId, body, now) match {
              case PostLimiter.Admission.Admitted(charge) => charged.set(Some(charge))
              case PostLimiter.Admission.RateLimited(retryAfter) => throw Fault.rateLimited(wholeSeconds(retryAfter))
              case PostLimiter.Admission.Saturated(retryAfter) => throw Fault.rateLimited(wholeSeconds(retryAfter))
              case PostLimiter.Admission.Duplicate => throw Fault.conflict("identical message sent within the duplicate window", FaultReason.DuplicateBody)
            }
            val message = Message(room.id, room.lastSeq + 1, MessageKind.Chat, own.owner, Some(Sender(own.id, own.handle.text, own.kind)), own.agent, None,
              recipients.map(r => Recipient(r.id, r.owner, r.handle.text)), body, replyTo, now)
            // A direct message reports its recipients in the order of `to`; a room message every other active participant
            // by handle.
            val reported = (if (message.direct) recipients else others.sortBy(_.handle.text))
              .map(r => RecipientOutlook(r.handle.text, Outlook.of(r, now, presenceWindow, own.kind, own.owner, addressee = message.direct)))
            transaction.appendMessage(message, Some(requestId), reported)
            // Searchable from the commit that stores it, and not before; a post that rolls back leaves no index row.
            indexer.stored(transaction, room, message)
            worked.set(true)
            (Posted(message.seq, message.createdAt, reported, replayed = false), Some(message.seq))
        }
      }
      // A post that certainly was not stored is not counted: one whose work failed, and one whose unit the store
      // refused (another writer committed first, or a bound of the store), of which nothing exists. One whose commit
      // failed in any other way may be stored: it stays counted, and its retry (the same request id) is admitted on
      // that count.
    }.onError { case error => IO.whenA(!worked.get || StoreFailures.nothingExists(error))(IO(charged.get.foreach(limiter.refund))) }
      .flatTap { case (_, stored) => stored.traverse_(head => committed(roomId, head, wake = true)) }.map(_._1))
  }

  def post(caller: Caller, command: Post): IO[Posted] = IO.defer {
    bearer(caller)
    check(command.sessionKey.matches(Syntax.SessionKey), "invalid session key")
    write(caller, command.room, command.requestId, command.to, command.body, command.replyTo,
      _.participantBySession(command.room, caller.accountId, command.sessionKey), NotParticipating)
  }

  def say(caller: Caller, command: Say): IO[Posted] = IO.defer {
    browser(caller)
    write(caller, command.room, command.requestId, command.to, command.body, command.replyTo, _.person(command.room, caller.accountId), NotJoined)
  }

  /** `standing`: the caller's credential checked again (the `Callers` port's recheck), after every wake and at the deadline,
    * before the store is read again: a credential that ended while the pull waited gets `unauthorized` and no message. */
  def pull(caller: Caller, command: Pull): IO[Pulled] = IO.defer {
    bearer(caller)
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    check(command.sessionKey.matches(Syntax.SessionKey), "invalid session key")
    check(command.after >= 0, "invalid after")
    check(command.limit >= 1 && command.limit <= limits.pullMaxLimit, s"limit must be 1 to ${limits.pullMaxLimit}")
    check(command.waitMs >= 0 && command.waitMs <= limits.pullMaxWait.toMillis, s"waitMs must be 0 to ${limits.pullMaxWait.toMillis}")
    // One operation of the store, whose rule is the store's port's ([[blabber.storage.PullRule]]): in every read, after
    // every wake and at the deadline, the credential is judged again before anything is decided or written (where a
    // store waits for the participant, after that wait); the acknowledgement is decided against the answer's head, and
    // it is recorded when the store answers. Without an active participant the store answers nothing and wrote nothing.
    // `next` is the answer's head: what is stored after the answer's state is neither returned nor passed.
    // The activity is recorded by the first read only, at admission (R34): a later read of a waiting pull must not
    // replace what a newer pull of the session reported meanwhile.
    def read(report: Option[Activity]): IO[Pulled] = clock.flatMap { now =>
      store.pull(SessionPull(command.room, caller.accountId, command.sessionKey, command.after, command.limit, now, report), standing => { caller.current(standing); () })
        .flatMap(_.fold(IO.raiseError[Pulled](NotParticipating))(pending => IO.pure(Pulled(pending.messages, pending.omitted, pending.head))))
    }
    if (command.waitMs == 0) read(Some(command.activity))
    else signals.subscribe(command.room).use { subscription =>
      Deferred[IO, Unit].flatMap { expired =>
        // One timer for the whole request: a wake that shows nothing visible waits for the rest of it. At its end the
        // store is read once more: a post that committed in time is returned even when its announcement is late.
        (time.sleep(command.waitMs.millis) *> expired.complete(())).background.surround {
          def attempt(report: Option[Activity]): IO[Pulled] = subscription.arm.flatMap { committed =>
            read(report).flatMap { pulled =>
              if (pulled.messages.nonEmpty) IO.pure(pulled)
              else IO.race(committed, expired.get).flatMap {
                case Left(_) => attempt(None)
                case Right(_) => read(None)
              }
            }
          }
          attempt(Some(command.activity))
        }
      }
    }
  }

  /** Moves the read mark of the caller's active person forward; one statement, no room lock. */
  def markRead(caller: Caller, command: MarkRead): IO[Int] = IO.defer {
    browser(caller)
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    check(command.seq >= 0, "invalid seq")
    store.transaction { transaction =>
      val found = transaction.person(command.room, caller.accountId)
      // After the person's row is locked.
      transaction.lockParticipants(found.map(_.id).toVector)
      caller.current(transaction.standing)
      val person = found.filter(_.active).getOrElse(throw NotJoined)
      transaction.markRead(person.id, command.seq).getOrElse(throw NotJoined)
    }
  }

  /** For a reader of the room: a member account (a participant, active or left) or an administrator on a browser
    * session. A caller that is neither learns nothing about the room's existence. Membership is read with what it
    * protects, as one state of the store. */
  private def reader(caller: Caller, othersDirect: Boolean): Reader = Reader(caller.accountId, caller.administrator, othersDirect)

  /** After the room id's syntax, the room's readability is judged first (an absent and an unreadable room alike
    * `not-found`), then the page's members and `othersDirect`, in the transaction that reads the page. */
  def history(caller: Caller, command: History): IO[HistoryResult] = IO.defer {
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    val page = (command.before, command.after) match {
      case (Some(before), _) => HistoryPage.Before(before)
      case (_, Some(after)) => HistoryPage.After(after)
      case _ => HistoryPage.Newest
    }
    store.read { transaction =>
      val checked = caller.current(transaction.standing)
      if (transaction.readable(command.room, reader(checked, othersDirect = false)).isEmpty) throw NoSuchRoom
      check(command.before.forall(_ >= 1), "invalid before")
      check(command.after.forall(_ >= 0), "invalid after")
      check(command.before.isEmpty || command.after.isEmpty, "at most one of before and after")
      check(command.limit >= 1 && command.limit <= limits.historyMaxLimit, s"limit must be 1 to ${limits.historyMaxLimit}")
      // A refused request for others' direct messages reads no message at all.
      if (command.othersDirect && !(checked.administrator && othersDirectAllowed)) throw OthersDirectRefused
      transaction.history(command.room, reader(checked, command.othersDirect), page, command.limit).getOrElse(throw NoSuchRoom)
    }.map { read =>
      // Forward: when more visible messages follow, the cursor stops at the last one returned and skips nothing visible;
      // otherwise it is the head, which also passes what the reader may not see.
      val next = if (read.more) read.messages.last.seq else read.head
      HistoryResult(read.messages, read.head, next)
    }
  }

  def roster(caller: Caller, room: String): IO[Roster] = IO.defer {
    check(room.matches(Syntax.RoomId), "invalid room id")
    clock.flatMap(now => store.read { transaction =>
      val (found, participants) = transaction.roster(room, reader(caller.current(transaction.standing), othersDirect = false)).getOrElse(throw NoSuchRoom)
      Roster(found, ordered(participants).map(view(now)))
    })
  }

  /** The rooms of which the caller's account is a member; every room for an administrator on a browser session. Its
    * counts never include direct messages between other accounts. */
  def rooms(caller: Caller): IO[Vector[RoomSummary]] =
    clock.flatMap(now => store.read(transaction =>
      transaction.rooms(reader(caller.current(transaction.standing), othersDirect = false), now.minusMillis(presenceWindow.toMillis), UnreadCap)))

  // The live hints' reads go through the admission for work no request waits for. No client makes them again: one
  // the store refuses for another writer is made again at once ([[StoreFailures.repeated]]).
  def members(rooms: Set[String]): IO[Map[String, Set[String]]] =
    StoreFailures.repeated(background.read(transaction => rooms.iterator.map(room => room -> transaction.participants(room).map(_.owner).toSet).toMap))
  /** What the account may read now, with its standing read in the same transaction (the live socket's authorisation of
    * a hint): its role is the one that read gives, whatever the caller was admitted with. */
  def readableRooms(caller: Caller): IO[Map[String, Int]] =
    StoreFailures.repeated(background.read(transaction => transaction.readableRooms(reader(caller.current(transaction.standing), othersDirect = false))))

  /** A visible tab of the caller's person shows `room`: the person's report stands and it is seen now. Written at most
    * once per [[PresenceRefreshDivisor]]-th of the presence window while a report stands, at once after a withdrawal; a
    * report for a room in which the caller has no active person changes nothing. */
  def shows(caller: Caller, room: String): IO[Unit] = IO.defer {
    browser(caller)
    check(room.matches(Syntax.RoomId), "invalid room id")
    // No client makes a report again: a unit the store refuses for another writer is made again at once.
    StoreFailures.repeated(clock.flatMap { now =>
      val recently = now.minusMillis(presenceWindow.toMillis / PresenceRefreshDivisor)
      store.transaction { transaction =>
        val found = transaction.person(room, caller.accountId)
        // After the person's row is locked.
        transaction.lockParticipants(found.map(_.id).toVector)
        caller.current(transaction.standing)
        found.filter(_.active).flatMap(person => transaction.touch(person.id, now, recently))
      }
    }).flatMap(_.traverse_(head => committed(room, head, wake = false)))
  }

  /** The last report of a live tab of the caller's person for `room` ended: one statement, no room lock. A person
    * without a recorded report changes nothing. The unit names no participant before `withdraw`, so the head it
    * answers, which the listener is told, is one the room had no later than this commit and may be older than one
    * told before (`ChatStore`, "Acknowledgements"; [[CommitListener]]). */
  def withdrawn(caller: Caller, room: String): IO[Unit] = IO.defer {
    browser(caller)
    check(room.matches(Syntax.RoomId), "invalid room id")
    // The end of a report is written whatever the session's standing: a socket whose session ended withdraws it too.
    StoreFailures.repeated(store.transaction(transaction => transaction.person(room, caller.accountId).flatMap(person => transaction.withdraw(person.id))))
      .flatMap(_.traverse_(head => committed(room, head, wake = false)))
  }

  /** Archives or reopens a room, as an administrator on a browser session. Archiving detaches every active participant
    * and records a System message without a sender; reopening records one and attaches nobody. A room that is already
    * in the requested state is returned unchanged, and nothing is recorded. */
  def archive(caller: Caller, command: ArchiveRoom): IO[Room] = IO.defer {
    if (!caller.administrator) throw NeedsAdministrator
    check(command.room.matches(Syntax.RoomId), "invalid room id")
    IO.uncancelable(_ => clock.flatMap { now =>
      store.transaction { transaction =>
        val locked = transaction.lockRoom(command.room)
        // After the room's lock and the rows an archive ends: still an administrator on a live session, judged before
        // the room's existence is (one that lost the role learns nothing of the room).
        transaction.lockParticipants(locked.toVector.flatMap(room => transaction.participants(room.id).filter(_.active).map(_.id)))
        if (!caller.current(transaction.standing).administrator) throw NeedsAdministrator
        val found = locked.getOrElse(throw NoSuchRoom)
        if (found.archived.nonEmpty == command.archived) (found, None)
        else {
          if (found.lastSeq == Int.MaxValue) throw SequenceExhausted
          val archived = Option.when(command.archived)(Archive(now, caller.accountId))
          val event = if (command.archived) SystemEvent.Archived else SystemEvent.Unarchived
          transaction.setArchived(found.id, archived)
          val room = found.copy(lastSeq = found.lastSeq + 1, archived = archived)
          transaction.appendMessage(Message(room.id, room.lastSeq, MessageKind.System, caller.accountId, None, None, Some(event), Vector.empty, "", None, now),
            None, Vector.empty)
          val held = if (command.archived) transaction.participants(room.id).flatMap(end(transaction, _, now)) else Vector.empty
          (room, Some(held))
        }
      }
    }.flatTap {
      case (room, Some(held)) => IO(held.foreach(limiter.forget)) *> committed(room.id, room.lastSeq, wake = true)
      case (_, None) => IO.unit
      // Every successful call is moderation, also one that found the room as requested.
    }.flatTap((room, _) => moderationLog(s"moderation action=${if (command.archived) "archive" else "unarchive"} account=${caller.accountId} room=${room.id}"))
      .map(_._1))
  }

  /** One retention pass through the background admission: each room in units of work of its own, under the room's
    * exclusion. Active participants not seen within the room's retention are marked as left; then messages older than
    * the retention and participants that left before it are deleted, in as many units as the store needs
    * ([[blabber.storage.ChatTransaction.expire]]). A unit the store refuses for another writer, the read of the room
    * ids too, is made again at once ([[StoreFailures.repeated]]); a room whose unit the store still refuses, or refuses
    * as too long or too large, is left to the next pass, and the pass goes on with the next room. Any other failure of
    * the store ends the pass. */
  def sweepRooms: IO[Swept] = clock.flatMap { now =>
    IO(limiter.prune(now)) *> StoreFailures.repeated(background.read(_.roomIds)).flatMap(_.traverse(sweepRoom(_, now)))
      .map(rooms => Swept(rooms.map(_.expired).foldLeft(Expired.none)(_ + _), rooms.flatMap(_.left)))
  }
  /** What a pass deleted and marked. */
  def sweep: IO[Expired] = sweepRooms.map(_.expired)

  private def sweepRoom(id: String, now: Instant): IO[Swept] = {
    // One unit: the absences, then what the store deletes of the room in one unit, and whether more is left.
    val part: IO[(Expired, Boolean)] = StoreFailures.repeated(background.transaction { transaction =>
      transaction.lockRoom(id).fold((Expired.none, Option.empty[Room], false)) { room =>
        val cutoff = now.minus(Duration.ofDays(room.retentionDays.toLong))
        val absent = transaction.absent(room.id, cutoff, now)
        val deleted = transaction.expire(room.id, cutoff)
        (Expired(deleted.messages, deleted.participants, absent), Some(room), deleted.more)
      }
    }).flatTap {
      case (expired, Some(room), _) if expired.changed => committed(room.id, room.lastSeq, wake = expired.absent > 0)
      case _ => IO.unit
    }.map((expired, _, more) => (expired, more))
    def parts(done: Expired): IO[Swept] = part.attempt.flatMap {
      // A part that deleted nothing ends the room's pass, whatever the store says is left: the next pass goes on.
      case Right((expired, more)) if more && (expired.messages > 0 || expired.participants > 0) => parts(done + expired)
      case Right((expired, _)) => IO.pure(Swept(done + expired, Vector.empty))
      case Left(error: ponygirls.storage.StorageFailure) if StoreFailures.nothingExists(error) => IO.pure(Swept(done, Vector(id -> error.failureClass)))
      case Left(error) => IO.raiseError(error)
    }
    parts(Expired.none)
  }
}

object ChatService {
  /** A person's last-seen time is written at most once per this fraction of the presence window. */
  val PresenceRefreshDivisor = 3
  /** Where the unread counts of the room list stop counting. */
  val UnreadCap = 1000
  /** How many active handles the refusal of an unknown recipient lists. */
  val RosterHint = 16

  private val NotParticipating = Fault.forbidden("no active participant of this account and session in the room")
  private val NotJoined = Fault.forbidden("no active person of this account in the room")
  private val NeedsBearer = Fault.forbidden("this operation needs a bearer token")
  private val NeedsBrowser = Fault.forbidden("this operation needs a browser session")
  private val NeedsAdministrator = Fault.forbidden("this operation needs an administrator on a browser session")
  private val OthersDirectRefused = Fault.forbidden("direct messages between other accounts are not available to this caller")
  private val OtherAccountsHandle = Fault.forbidden("handle of another account")
  private val RoomArchived = Fault.conflict("room is archived", FaultReason.RoomArchived)
  private val ReplyBeyondParties = Fault.invalid("a reply to a direct message can only be addressed to its participants", FaultReason.ReplyAudience)
  private val SequenceExhausted = Fault.conflict("room sequence is exhausted", FaultReason.SequenceExhausted)
  private val NoSuchRoom = Fault.notFound("no such room")
  private val NoSuchParticipant = Fault.notFound("no such participant")
  private def roomFull(limit: Int): Fault = Fault.conflict(s"room has $limit active participants", FaultReason.RoomFull)

  private def check(condition: Boolean, message: => String): Unit = if (!condition) throw Fault.invalid(message)
  private def wholeSeconds(wait: Duration): Long = ((wait.toMillis + 999) / 1000).max(1)
  /** `active`: the active participants of the room, the sender among them. */
  private def unknownRecipient(handle: Handle, active: Vector[Participant]): Fault = {
    val handles = active.map(_.handle.text).sorted
    val listed = handles.take(RosterHint).mkString(", ") + (if (handles.size > RosterHint) s" and ${handles.size - RosterHint} more" else "")
    Fault.invalid(s"no active participant ${handle.text}; active: $listed", FaultReason.RecipientNotActive)
  }
}
