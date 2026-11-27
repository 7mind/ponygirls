package blabber.http

import blabber.api
import blabber.application.{CommitListener, LiveReads, PersonPresence, TimeSource}
import blabber.domain.{Caller, LiveLimits, Syntax}
import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import fs2.Stream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import org.http4s.websocket.WebSocketFrame
import scala.concurrent.duration.*
import scodec.bits.ByteVector

/** The server's heartbeat (design 7.2): a control ping every `heartbeat`; a socket that has not answered the previous
  * one with a matching pong by the next is closed with [[LiveHub.HeartbeatMissed]]. */
final case class LiveTiming(heartbeat: FiniteDuration)
object LiveTiming {
  val Production: LiveTiming = LiveTiming(30.seconds)
}

/** The commit listener of the live hints: the rooms announced since the hub last took them, each with the highest head
  * announced. Bounded by the number of rooms; `committed` only records and never fails. */
final class LiveCommits private (state: Ref[IO, LiveCommits.State]) extends CommitListener {
  import LiveCommits.*

  def committed(room: String, head: Int): IO[Unit] =
    state.modify(s => (s.copy(rooms = s.rooms.updatedWith(room)(seen => Some(seen.fold(head)(_.max(head)))), waiting = None), s.waiting))
      .flatMap(_.traverse_(_.complete(())))
  /** Waits for announced rooms and takes all of them. */
  private[http] def take: IO[Map[String, Int]] = Deferred[IO, Unit].flatMap { wake =>
    state.modify { s =>
      if (s.rooms.nonEmpty) (State(Map.empty, None, taken = true), IO.pure(s.rooms))
      else (s.copy(waiting = Some(wake), taken = false), wake.get *> take)
    }.flatten
  }
  /** Nothing waits to be offered to the sockets, and what was taken last has been offered. */
  def settled: IO[Boolean] = state.get.map(s => s.rooms.isEmpty && !s.taken)
}
object LiveCommits {
  private final case class State(rooms: Map[String, Int], waiting: Option[Deferred[IO, Unit]], taken: Boolean)
  def create: IO[LiveCommits] = Ref.of[IO, State](State(Map.empty, None, taken = false)).map(new LiveCommits(_))
}

/** The live sockets of this process (design 7.2; one replica). A commit is offered to the sockets that may be concerned
  * with it: those of the room's member accounts, those whose account acted as an administrator, and those that could
  * read the room when they last sent; nothing is decided by that. Each socket holds the set of rooms pending for it and
  * checks, when its sender takes them, the session, the administrator role and what the account may read now.
  * Correctness never depends on the hub: a client that misses a frame catches up with `history` and `rooms`. */
final class LiveHub private (
  reads: LiveReads,
  sessions: LiveSessions,
  presence: PersonPresence,
  commits: LiveCommits,
  limits: LiveLimits,
  timing: LiveTiming,
  time: TimeSource,
  log: String => IO[Unit],
  sockets: Ref[IO, Map[Long, LiveSocket]],
  ids: Ref[IO, Long]
) {
  import LiveHub.*

  /** A socket of `caller`'s browser session, open while the resource is; empty when the account or the session already
    * holds as many sockets as the limits allow. */
  def register(caller: Caller): Resource[IO, Option[LiveSocket]] = Resource.make(
    ids.getAndUpdate(_ + 1).flatMap(id => LiveSocket.create(id, caller, reads, sessions, presence, limits, timing, time, log)).flatMap { socket =>
      sockets.modify { open =>
        val account = open.values.filter(_.caller.accountId == caller.accountId)
        if (account.size >= limits.socketsPerAccount || account.count(_.caller.credentialId == caller.credentialId) >= limits.socketsPerSession) (open, None)
        else (open.updated(socket.id, socket), Some(socket))
      }
    })(_.traverse_(socket => sockets.update(_ - socket.id)))

  /** The session ended (logout, a login that replaced it, revocation): its sockets close with [[SignedOut]] now. */
  def endSession(credentialId: String): IO[Unit] = each(_.credentialId == credentialId)(_.close(SignedOut))
  /** Something about the account changed (its role, its being enabled): its sockets check their session and send
    * `rooms` now, without waiting for a hint or the heartbeat. */
  def accountChanged(accountId: String): IO[Unit] = each(_.accountId == accountId)(_.recheck)
  def open: IO[Int] = sockets.get.map(_.size)

  private def each(selected: Caller => Boolean)(action: LiveSocket => IO[Unit]): IO[Unit] =
    sockets.get.flatMap(_.values.filter(socket => selected(socket.caller)).toVector.traverse_(action))

  /** Offers each batch of commits. When the members cannot be read, every socket is offered the batch: the check at
    * send time decides alone, as it always does. */
  private def dispatch: IO[Unit] = commits.take.flatMap { batch =>
    reads.members(batch.keySet).attempt.flatMap {
      case Right(members) => sockets.get.flatMap(_.values.toVector.traverse_(_.offer(batch, Some(members))))
      case Left(error) =>
        log(s"blabber live dispatch failure error=${error.getClass.getSimpleName}") *> sockets.get.flatMap(_.values.toVector.traverse_(_.offer(batch, None)))
    }
  }
}

object LiveHub {
  /** Close codes (design 7.2). */
  val SignedOut = 4401
  val PeerClosed = 1000
  val HeartbeatMissed = 1001
  val Unsupported = 1003
  val Invalid = 1007
  val TooLarge = 1009
  val TryLater = 1013
  private val Reasons = Map(SignedOut -> "signed out", PeerClosed -> "closed", HeartbeatMissed -> "heartbeat missed", Unsupported -> "unsupported frame",
    Invalid -> "invalid frame", TooLarge -> "frame too large", TryLater -> "try again later")
  def closeFrame(code: Int): WebSocketFrame = WebSocketFrame.Close(code, Reasons(code)).fold(throw _, identity)

  /** The hub and its dispatcher, which runs while the resource is open. */
  def resource(reads: LiveReads, sessions: LiveSessions, presence: PersonPresence, commits: LiveCommits, limits: LiveLimits, timing: LiveTiming,
    time: TimeSource, log: String => IO[Unit]): Resource[IO, LiveHub] = for {
    sockets <- Resource.eval(Ref.of[IO, Map[Long, LiveSocket]](Map.empty))
    ids <- Resource.eval(Ref.of[IO, Long](0L))
    hub = new LiveHub(reads, sessions, presence, commits, limits, timing, time, log, sockets, ids)
    // A failed batch is logged and dropped: the clients catch up by their cursors.
    _ <- hub.dispatch.handleErrorWith(error => log(s"blabber live dispatch failure error=${error.getClass.getSimpleName}")).foreverM.background
  } yield hub
}

/** One live socket of a browser session. Frames to send are taken by one sender ([[poll]], [[frames]]): first the
  * control frames waiting (pongs and the heartbeat's pings, bounded by `queuedFrames` and `queuedBytes`), then the hints.
  * Hints are not queued: the socket holds the rooms pending for it, each with the highest head offered, and whether
  * its account changed. Each take checks the session's standing and, when there is anything to decide, reads the rooms
  * the account may read now; it sends `room` only for a pending room in that set (with its head now), and `rooms` when
  * that set or the administrator role differs from what the socket last acted on. */
final class LiveSocket private (
  val id: Long,
  val caller: Caller,
  reads: LiveReads,
  sessions: LiveSessions,
  presence: PersonPresence,
  limits: LiveLimits,
  timing: LiveTiming,
  time: TimeSource,
  log: String => IO[Unit],
  state: Ref[IO, LiveSocket.State]
) {
  import LiveHub.*
  import LiveSocket.*

  /** Changes the state and wakes the sender. */
  private def update(change: State => State): IO[Unit] =
    state.modify(s => (change(s).copy(waiting = None), s.waiting)).flatMap(_.traverse_(_.complete(())))
  private def ending(s: State): Boolean = s.closing.nonEmpty || s.closed

  /** The rooms of `batch` this socket may be concerned with become pending: a room of whose members its account is one
    * (every room when `members` is unknown), every room when it acted as an administrator, and a room it could read. */
  private[http] def offer(batch: Map[String, Int], members: Option[Map[String, Set[String]]]): IO[Unit] = update { s =>
    if (ending(s)) s
    else {
      val concerned = batch.filter { (room, _) =>
        members.forall(_.get(room).exists(_.contains(caller.accountId))) || s.administrator || s.known.exists(_.contains(room))
      }
      s.copy(pending = concerned.foldLeft(s.pending) { case (pending, (room, head)) => pending.updatedWith(room)(seen => Some(seen.fold(head)(_.max(head)))) })
    }
  }
  private[http] def recheck: IO[Unit] = update(s => if (ending(s)) s else s.copy(changed = true))
  /** The first close wins; what waited to be sent is dropped. */
  def close(code: Int): IO[Unit] =
    update(s => if (ending(s)) s else s.copy(closing = Some(code), control = Vector.empty, controlBytes = 0L, pending = Map.empty, changed = false))
  /** A control frame for the sender; beyond the bounds the socket closes with [[TryLater]]. */
  private def enqueue(frame: WebSocketFrame): IO[Unit] = update { s =>
    if (ending(s)) s
    else if (s.control.size + 1 > limits.queuedFrames || s.controlBytes + frame.length > limits.queuedBytes)
      s.copy(closing = Some(TryLater), control = Vector.empty, controlBytes = 0L, pending = Map.empty, changed = false)
    else s.copy(control = s.control :+ frame, controlBytes = s.controlBytes + frame.length)
  }

  /** What the sender sends now; empty when nothing waits. A close frame is the last frame of the socket. */
  def poll: IO[Vector[WebSocketFrame]] = state.modify { s =>
    if (s.closed) (s, Taken.Idle)
    else s.closing match {
      case Some(code) => (s.copy(closed = true), Taken.Closing(code))
      case None if s.control.nonEmpty || s.pending.nonEmpty || s.changed || s.known.isEmpty =>
        (s.copy(control = Vector.empty, controlBytes = 0L, pending = Map.empty, changed = false), Taken.Work(s.control, s.pending, s.changed))
      case None => (s, Taken.Idle)
    }
  }.flatMap {
    case Taken.Idle => IO.pure(Vector.empty)
    case Taken.Closing(code) => IO.pure(Vector(closeFrame(code)))
    case Taken.Work(control, pending, changed) => send(control, pending, changed).handleErrorWith(error => failed("send", error) *> poll)
  }
  /** Waits until [[poll]] has something. */
  def next: IO[Vector[WebSocketFrame]] = Deferred[IO, Unit].flatMap { wake =>
    state.update(_.copy(waiting = Some(wake))) *> poll.flatMap(frames => if (frames.nonEmpty) IO.pure(frames) else wake.get *> next)
  }
  /** The socket's outgoing frames, up to and including its close frame. */
  def frames: Stream[IO, WebSocketFrame] = Stream.repeatEval(next).flatMap(Stream.emits).takeThrough(!_.isInstanceOf[WebSocketFrame.Close])

  /** An outage (of the store or of the account system): the socket closes with [[TryLater]]. */
  private def failed(what: String, error: Throwable): IO[Unit] =
    log(s"blabber live failure step=$what error=${error.getClass.getSimpleName}") *> close(TryLater)

  private def send(control: Vector[WebSocketFrame], pending: Map[String, Int], changed: Boolean): IO[Vector[WebSocketFrame]] =
    sessions.standing(caller).flatMap {
      case None => close(SignedOut) *> poll
      case Some(standing) => state.get.flatMap { before =>
        val decide = pending.nonEmpty || changed || before.known.isEmpty || standing.administrator != before.administrator
        if (!decide) IO.pure(control)
        else reads.readableRooms(caller.copy(accountAdministrator = standing.administrator)).flatMap { readable =>
          state.modify { s =>
            // The first take only learns what the account may read: nothing was acted on before it.
            val listChanged = changed || s.known.exists(known => known != readable.keySet || s.administrator != standing.administrator)
            val hints = pending.keys.toVector.sorted.flatMap(room => readable.get(room).map(head => roomFrame(room, head))) ++ Option.when(listChanged)(RoomsFrame)
            // A close requested meanwhile (the session ended) wins over what this take decided.
            (s.copy(known = Some(readable.keySet), administrator = standing.administrator), if (ending(s)) Vector.empty else control ++ hints)
          }
        }
      }
    }

  /** A frame from the browser (the listener has joined a fragmented message). Its session is checked first; then only a
    * text frame of at most `frameBytes` holding a valid ping is accepted, and anything else closes the socket. */
  def receive(frame: WebSocketFrame): IO[Unit] = checked("receive") {
    frame match {
      case text: WebSocketFrame.Text if text.last => if (text.length > limits.frameBytes) close(TooLarge) else ping(text.str)
      case WebSocketFrame.Pong(data) => update(s => if (s.awaiting.contains(data)) s.copy(awaiting = None) else s)
      // The listener answers a control ping, and answers a close itself; neither is the socket's to answer.
      case _: WebSocketFrame.Ping => IO.unit
      case _: WebSocketFrame.Close => close(PeerClosed)
      case _ => close(Unsupported)
    }
  }
  private def ping(text: String): IO[Unit] =
    IO(Wire.decode(api.LiveFrame.codecJson, Wire.parse(text.getBytes(StandardCharsets.UTF_8), limits.frameBytes))).attempt.flatMap {
      case Right(frame) if valid(frame) =>
        // A visible tab of the person shows the room: the person is seen (design 5.1).
        frame.room.traverse_(room => presence.shows(caller, room)) *>
          time.now.flatMap(now => enqueue(textFrame(api.LiveFrame(Pong, frame.nonce, frame.clientTs, Some(now.toEpochMilli.toDouble), None, None))))
      case _ => close(Invalid)
    }

  /** Every heartbeat: the session is checked, then a control ping is sent unless the previous one is unanswered. */
  def heartbeat: IO[Nothing] = (time.sleep(timing.heartbeat) *> checked("heartbeat") {
    IO(nonce()).flatMap(fresh => state.modify(s =>
      if (s.awaiting.nonEmpty) (s, close(HeartbeatMissed)) else (s.copy(awaiting = Some(fresh)), enqueue(WebSocketFrame.Ping(fresh)))).flatten)
  }).foreverM

  /** `work` when the session still authenticates; otherwise the socket closes with [[SignedOut]]. */
  private def checked(what: String)(work: => IO[Unit]): IO[Unit] =
    sessions.standing(caller).flatMap(_.fold(close(SignedOut))(_ => work)).handleErrorWith(failed(what, _))
}

object LiveSocket {
  private final case class State(
    control: Vector[WebSocketFrame],
    controlBytes: Long,
    pending: Map[String, Int],
    changed: Boolean,
    known: Option[Set[String]],
    administrator: Boolean,
    awaiting: Option[ByteVector],
    closing: Option[Int],
    closed: Boolean,
    waiting: Option[Deferred[IO, Unit]]
  )
  private enum Taken {
    case Idle
    case Closing(code: Int)
    case Work(control: Vector[WebSocketFrame], pending: Map[String, Int], changed: Boolean)
  }

  /** The kinds of [[api.LiveFrame]]. */
  val Ping = "ping"
  val Pong = "pong"
  val Room = "room"
  val Rooms = "rooms"
  /** A client's nonce: 1 to this many characters without control characters. */
  val MaxNonceChars = 64
  private val HeartbeatNonceBytes = 8
  private val random = new SecureRandom()
  private def nonce(): ByteVector = {
    val bytes = new Array[Byte](HeartbeatNonceBytes)
    random.nextBytes(bytes)
    ByteVector(bytes)
  }

  private def valid(frame: api.LiveFrame): Boolean =
    frame.kind == Ping && frame.nonce.exists(n => n.nonEmpty && Syntax.plainText(n, MaxNonceChars)) && frame.clientTs.exists(_.isFinite) &&
      frame.serverTs.isEmpty && frame.head.isEmpty && frame.room.forall(_.matches(Syntax.RoomId))
  def textFrame(frame: api.LiveFrame): WebSocketFrame = WebSocketFrame.Text(Wire.encode(api.LiveFrame.codecJson, frame).noSpaces)
  private def roomFrame(room: String, head: Int): WebSocketFrame = textFrame(api.LiveFrame(Room, None, None, None, Some(room), Some(head)))
  private val RoomsFrame: WebSocketFrame = textFrame(api.LiveFrame(Rooms, None, None, None, None, None))

  private[http] def create(id: Long, caller: Caller, reads: LiveReads, sessions: LiveSessions, presence: PersonPresence, limits: LiveLimits, timing: LiveTiming,
    time: TimeSource, log: String => IO[Unit]): IO[LiveSocket] =
    Ref.of[IO, State](State(Vector.empty, 0L, Map.empty, changed = false, None, caller.administrator, None, None, closed = false, None))
      .map(new LiveSocket(id, caller, reads, sessions, presence, limits, timing, time, log, _))
}
