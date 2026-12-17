package blabber.http

import blabber.api
import blabber.application.{ChatFailure, CommitListener, LiveReads, PersonPresence, StoreFailures, TimeSource}
import cats.effect.std.Mutex
import blabber.domain.{Caller, Fault, FaultCode, LiveLimits, Syntax}
import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import fs2.Stream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import org.http4s.websocket.WebSocketFrame
import ponygirls.losslessjson.LosslessJson
import ponygirls.runtime.CheckedIO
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
final class LiveCommits private (state: Ref[IO, LiveCommits.State]) extends CommitListener[CheckedIO] {
  import LiveCommits.*

  def committed(room: String, head: Int): CheckedIO[Nothing, Unit] =
    state.modify(s => (s.copy(rooms = s.rooms.updatedWith(room)(seen => Some(seen.fold(head)(_.max(head)))), waiting = None), s.waiting))
      .flatMap(_.traverse_(_.complete(()))).as(Right(()))
  /** Waits for announced rooms and takes all of them. */
  private[http] def take: IO[Map[String, Int]] = Deferred[IO, Unit].flatMap { wake =>
    state.modify { s =>
      if (s.rooms.nonEmpty) (State(Map.empty, None, taken = true, s.settling), IO.pure(s.rooms))
      else (s.copy(waiting = Some(wake), taken = false, settling = Nil), s.settling.traverse_(_.complete(())) *> wake.get *> take)
    }.flatten
  }
  /** Completes once nothing waits to be offered to the sockets and what was taken last has been offered: at once, or
    * when the hub next finds nothing to take. */
  def whenSettled: IO[Unit] = Deferred[IO, Unit].flatMap { done =>
    state.modify(s => if (s.settled) (s, IO.unit) else (s.copy(settling = done :: s.settling), done.get)).flatten
  }
}
object LiveCommits {
  private final case class State(rooms: Map[String, Int], waiting: Option[Deferred[IO, Unit]], taken: Boolean, settling: List[Deferred[IO, Unit]]) {
    def settled: Boolean = rooms.isEmpty && !taken
  }
  def create: IO[LiveCommits] = Ref.of[IO, State](State(Map.empty, None, taken = false, settling = Nil)).map(new LiveCommits(_))
}

/** The live sockets of this process (design 7.2; one replica). A commit is offered to the sockets that may be concerned
  * with it: those of the room's member accounts, those whose account acted as an administrator, and those that could
  * read the room when they last read; nothing is decided by that. Each socket holds what it owes as data and
  * authorises each hint when its writer takes it ([[LiveSocket]]). The hub also keeps which room each socket reports
  * as shown by a visible tab (ruling R31): a person is reported in a room while one of the account's sockets reports it.
  * Correctness never depends on the hub: a client that misses a frame catches up with `history` and `rooms`. */
final class LiveHub private (
  reads: LiveReads[CheckedIO],
  presence: PersonPresence[CheckedIO],
  commits: LiveCommits,
  limits: LiveLimits,
  timing: LiveTiming,
  time: TimeSource,
  log: String => IO[Unit],
  sockets: Ref[IO, Map[Long, LiveSocket]],
  ids: Ref[IO, Long],
  reports: Ref[IO, Map[Long, LiveHub.Report]],
  reporting: Mutex[IO]
) {
  import LiveHub.*

  /** A socket of `caller`'s browser session, open while the resource is; empty when the account or the session already
    * holds as many sockets as the limits allow. `standing`: the session's standing now, as the account system reads it
    * again for the credential the socket was opened with; empty once it no longer authenticates, a failure an outage. However the socket ends, its report ends with it: closed by the client
    * or by the server (with any close code: signed out, heartbeat missed, an invalid, unsupported or too large frame,
    * try again later), its session ended, its request cancelled; the hub's own end withdraws what is left. */
  def register(caller: Caller, standing: IO[Option[Standing]]): Resource[IO, Option[LiveSocket]] = Resource.make(
    ids.getAndUpdate(_ + 1).flatMap(id => LiveSocket.create(id, caller, reads, standing, report, limits, timing, time, log)).flatMap { socket =>
      sockets.modify { open =>
        val account = open.values.filter(_.caller.accountId == caller.accountId)
        if (account.size >= limits.socketsPerAccount || account.count(_.caller.credentialId == caller.credentialId) >= limits.socketsPerSession) (open, None)
        else (open.updated(socket.id, socket), Some(socket))
      }
    })(_.traverse_(socket => sockets.update(_ - socket.id) *> report(socket, None).handleErrorWith(failed("withdraw"))))

  /** The session ended (logout, a login that replaced it, revocation): its sockets close with [[SignedOut]] now. */
  def endSession(credentialId: String): IO[Unit] = each(_.credentialId == credentialId)(_.close(SignedOut))
  /** Something about the account changed (its role, its being enabled, its display name): its sockets check their
    * session and send `rooms` now, without waiting for a hint or the heartbeat. */
  def accountChanged(accountId: String): IO[Unit] = each(_.accountId == accountId)(_.recheck)
  def open: IO[Int] = sockets.get.map(_.size)

  private def each(selected: Caller => Boolean)(action: LiveSocket => IO[Unit]): IO[Unit] =
    sockets.get.flatMap(_.values.filter(socket => selected(socket.caller)).toVector.traverse_(action))
  private def failed(what: String)(error: Throwable): IO[Unit] = log(s"blabber live failure step=$what error=${StoreFailures.name(error)}")
  /** A write of a person's report. One that the store still refuses for another writer after the service made it
    * again is dropped: that is no fault and ends no socket. The next ping makes a report again; a withdrawal that was
    * dropped leaves the report to age out with the presence window. */
  private def written(write: CheckedIO[ChatFailure, Unit]): IO[Unit] = write.rethrow.recoverWith { case refused if StoreFailures.refusedForWriter(refused) => IO.unit }

  /** The room `socket` reports as shown by a visible tab now (none: it reports none). A room it stops reporting is
    * withdrawn when no other socket of the account reports it; one at a time, so that a withdrawal and another tab's
    * report of the same room are written in the order they were decided. */
  private def report(socket: LiveSocket, room: Option[String]): IO[Unit] = reporting.lock.surround {
    reports.modify { current =>
      val next = room.fold(current - socket.id)(shown => current.updated(socket.id, Report(socket.caller, shown)))
      (next, (current.get(socket.id).map(_.room), next))
    }.flatMap { (previous, next) =>
      val ended = previous.filterNot(room.contains).filterNot(old => next.values.exists(r => r.caller.accountId == socket.caller.accountId && r.room == old))
      ended.traverse_(old => written(presence.withdrawn(socket.caller, old))) *> room.traverse_(shown => written(presence.shows(socket.caller, shown)))
    }
  }
  /** At the hub's end: every report still standing is withdrawn. */
  private def withdrawAll: IO[Unit] = reporting.lock.surround(reports.getAndSet(Map.empty).flatMap { left =>
    left.values.toVector.distinctBy(r => (r.caller.accountId, r.room)).traverse_(r => written(presence.withdrawn(r.caller, r.room)).handleErrorWith(failed("withdraw")))
  })

  /** Offers each batch of commits. Without a socket nothing is read. When the members cannot be read, every socket is
    * offered the batch: the authorisation of each hint decides alone, as it always does. */
  private def dispatch: IO[Unit] = commits.take.flatMap { batch =>
    sockets.get.flatMap { open =>
      IO.whenA(open.nonEmpty)(reads.members(batch.keySet).rethrow.attempt.flatMap {
        case Right(members) => sockets.get.flatMap(_.values.toVector.traverse_(_.offer(batch, Some(members))))
        case Left(error) =>
          log(s"blabber live dispatch failure error=${StoreFailures.name(error)}") *> sockets.get.flatMap(_.values.toVector.traverse_(_.offer(batch, None)))
      })
    }
  }
}

object LiveHub {
  private final case class Report(caller: Caller, room: String)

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

  /** The hub and its dispatcher, which runs while the resource is open; at its end the reports still standing end. */
  def resource(reads: LiveReads[CheckedIO], presence: PersonPresence[CheckedIO], commits: LiveCommits, limits: LiveLimits, timing: LiveTiming,
    time: TimeSource, log: String => IO[Unit]): Resource[IO, LiveHub] = for {
    sockets <- Resource.eval(Ref.of[IO, Map[Long, LiveSocket]](Map.empty))
    ids <- Resource.eval(Ref.of[IO, Long](0L))
    reports <- Resource.eval(Ref.of[IO, Map[Long, Report]](Map.empty))
    reporting <- Resource.eval(Mutex[IO])
    hub <- Resource.make(IO(new LiveHub(reads, presence, commits, limits, timing, time, log, sockets, ids, reports, reporting)))(_.withdrawAll)
    // A failed batch is logged and dropped: the clients catch up by their cursors.
    _ <- hub.dispatch.handleErrorWith(error => log(s"blabber live dispatch failure error=${StoreFailures.name(error)}")).foreverM.background
  } yield hub
}

/** One live socket of a browser session. It owes its client data, never rendered frames: a close when one is due, the
  * control frames (pongs and the heartbeat's pings, rendered, bounded by `queuedFrames` and `queuedBytes` together with
  * the frame being written), whether `rooms` is due, whether its account changed, and the rooms pending for it with the
  * highest head offered. Its writer takes one frame at a time ([[take]]): a close (which discards everything else),
  * else a control frame, else `rooms` when it is due, else one pending room. Before anything but a close it checks the
  * session; for `rooms` or a room it reads, with the standing it checked, every room the account may read now, and uses
  * that read only when the standing is the same afterwards. A pending room the account may not read is dropped and
  * makes `rooms` due, as does a change of what the account may read or of its administrator role since the last read. */
final class LiveSocket private (
  val id: Long,
  val caller: Caller,
  reads: LiveReads[CheckedIO],
  standing: IO[Option[Standing]],
  report: (LiveSocket, Option[String]) => IO[Unit],
  limits: LiveLimits,
  timing: LiveTiming,
  time: TimeSource,
  log: String => IO[Unit],
  state: Ref[IO, LiveSocket.State]
) {
  import LiveHub.*
  import LiveSocket.*

  /** Changes the state and wakes the writer. */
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
  /** The first close wins and discards everything else the socket owes; but an ended session's close ([[SignedOut]])
    * replaces any other close not yet written, and no other close replaces it. */
  def close(code: Int): IO[Unit] = update { s =>
    val replaces = s.closing.isEmpty || (code == SignedOut && !s.closing.contains(SignedOut))
    if (s.closed || !replaces) s
    else s.copy(closing = Some(code), control = Vector.empty, pending = Map.empty, changed = false, roomsDue = false)
  }
  /** A control frame for the writer. Beyond the bounds, counted with the frame being written, the socket closes with
    * [[TryLater]]. */
  private def enqueue(frame: WebSocketFrame): IO[Unit] = update { s =>
    val (frames, bytes) = rendered(s.copy(control = s.control :+ frame))
    if (ending(s)) s
    else if (frames > limits.queuedFrames || bytes > limits.queuedBytes)
      s.copy(closing = Some(TryLater), control = Vector.empty, pending = Map.empty, changed = false, roomsDue = false)
    else s.copy(control = s.control :+ frame)
  }
  /** The frames rendered and not yet written, and their bytes: the control frames and the frame being written. */
  def unsent: IO[(Int, Long)] = state.get.map(rendered)
  private def rendered(s: State): (Int, Long) = {
    val frames = s.control ++ s.writing.toVector
    (frames.size, frames.map(_.length.toLong).sum)
  }

  /** The writer is ready: the frame it was writing is written, and it takes the next one; empty when nothing is owed now.
    * A close frame is the socket's last. */
  def take: IO[Option[WebSocketFrame]] = state.modify { s0 =>
    val s = s0.copy(writing = None)
    if (s.closed) (s, Taken.Idle)
    else s.closing match {
      case Some(code) => (s.copy(closed = true), Taken.Frame(closeFrame(code)))
      case None if s.control.nonEmpty => (s.copy(control = s.control.tail, writing = Some(s.control.head)), Taken.Checked(s.control.head))
      case None if s.pending.nonEmpty || s.changed || s.roomsDue || s.known.isEmpty => (s, Taken.Authorise)
      case None => (s, Taken.Idle)
    }
  }.flatMap {
    case Taken.Idle => IO.pure(None)
    case Taken.Frame(frame) => IO.pure(Some(frame))
    case Taken.Checked(frame) => standing.flatMap {
      case Some(_) => IO.pure(Some(frame))
      case None => close(SignedOut) *> take
    }.handleErrorWith(error => failed("send", error) *> take)
    case Taken.Authorise => authorise.handleErrorWith(error => failed("send", error) *> take)
  }

  /** One authorised `rooms` or room, or nothing when the read only learned what the account may read. */
  private def authorise: IO[Option[WebSocketFrame]] = standing.flatMap {
    case None => close(SignedOut) *> take
    // The read judges the session again in its own transaction: a session that ended since the check is signed out.
    case Some(checked) => reads.readableRooms(caller.copy(accountAdministrator = checked.administrator)).rethrow.attempt.flatMap {
      case Left(fault: Fault) if fault.code == FaultCode.Unauthorized => close(SignedOut) *> take
      case Left(error) => IO.raiseError(error)
      case Right(readable) =>
        standing.flatMap { after =>
          // A standing that changed during the read makes the read useless: nothing of it is sent, and the take starts again.
          if (!after.contains(checked)) take
          else state.modify { s =>
            if (ending(s)) (s, None)
            else {
              val rejected = s.pending.keySet -- readable.keySet
              val listChanged = s.known.exists(known => known != readable.keySet || s.administrator != checked.administrator)
              val read = s.copy(known = Some(readable.keySet), administrator = checked.administrator, pending = s.pending -- rejected)
              if (s.changed || s.roomsDue || rejected.nonEmpty || listChanged)
                (read.copy(changed = false, roomsDue = false, writing = Some(RoomsFrame)), Some(Some(RoomsFrame)))
              else read.pending.keys.minOption match {
                case Some(room) =>
                  val frame = roomFrame(room, readable(room))
                  (read.copy(pending = read.pending - room, writing = Some(frame)), Some(Some(frame)))
                case None => (read, Some(None))
              }
            }
          }.flatMap(_.fold(take)(IO.pure))
        }
    }
  }

  /** Waits until [[take]] has a frame. */
  def next: IO[WebSocketFrame] = Deferred[IO, Unit].flatMap { wake =>
    state.update(_.copy(waiting = Some(wake))) *> take.flatMap(_.fold(wake.get *> next)(IO.pure))
  }
  /** The socket's outgoing frames, up to and including its close frame. */
  def frames: Stream[IO, WebSocketFrame] = Stream.repeatEval(next).takeThrough(!_.isInstanceOf[WebSocketFrame.Close])

  /** An outage (of the store or of the account system; any failure of the store itself that reaches the socket,
    * whatever its class): the socket closes with [[TryLater]], and its client connects again and catches up. */
  private def failed(what: String, error: Throwable): IO[Unit] =
    log(s"blabber live failure step=$what error=${StoreFailures.name(error)}") *> close(TryLater)

  /** A frame from the browser, as it arrived (the listener joins no fragments). Its session is checked first; then only
    * an unfragmented text frame of at most `frameBytes` holding a valid ping is accepted. A fragment closes the socket
    * as too large at once, and anything else closes it too. */
  def receive(frame: WebSocketFrame): IO[Unit] = checked("receive") {
    frame match {
      case text: WebSocketFrame.Text => if (!text.last || text.length > limits.frameBytes) close(TooLarge) else ping(text.str)
      case _: WebSocketFrame.Continuation => close(TooLarge)
      case WebSocketFrame.Pong(data) => update(s => if (s.awaiting.contains(data)) s.copy(awaiting = None) else s)
      // The listener answers a control ping, and answers a close itself; neither is the socket's to answer.
      case _: WebSocketFrame.Ping => IO.unit
      case _: WebSocketFrame.Close => close(PeerClosed)
      case _ => close(Unsupported)
    }
  }
  private def ping(text: String): IO[Unit] = parsePing(text, limits.frameBytes) match {
    case Some(ping) =>
      // A ping names the room a visible tab of the person shows, or none: the socket's report (ruling R31).
      report(this, ping.room) *>
        time.now.flatMap(now => enqueue(textFrame(api.LiveFrame(Pong, Some(ping.nonce), Some(ping.clientTs), Some(now.toEpochMilli.toDouble), None, None))))
    case None => close(Invalid)
  }

  /** Every heartbeat: the session is checked, then a control ping is sent unless the previous one is unanswered. */
  def heartbeat: IO[Nothing] = (time.sleep(timing.heartbeat) *> checked("heartbeat") {
    IO(nonce()).flatMap(fresh => state.modify(s =>
      if (s.awaiting.nonEmpty) (s, close(HeartbeatMissed)) else (s.copy(awaiting = Some(fresh)), enqueue(WebSocketFrame.Ping(fresh)))).flatten)
  }).foreverM

  /** `work` when the session still authenticates; otherwise the socket closes with [[SignedOut]]. */
  private def checked(what: String)(work: => IO[Unit]): IO[Unit] =
    standing.flatMap(_.fold(close(SignedOut))(_ => work)).handleErrorWith(failed(what, _))
}

object LiveSocket {
  private final case class State(
    control: Vector[WebSocketFrame],
    writing: Option[WebSocketFrame],
    pending: Map[String, Int],
    changed: Boolean,
    roomsDue: Boolean,
    known: Option[Set[String]],
    administrator: Boolean,
    awaiting: Option[ByteVector],
    closing: Option[Int],
    closed: Boolean,
    waiting: Option[Deferred[IO, Unit]]
  )
  private enum Taken {
    case Idle
    case Frame(frame: WebSocketFrame)
    case Checked(frame: WebSocketFrame)
    case Authorise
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

  private final case class Pinged(nonce: String, clientTs: Double, room: Option[String])
  private val PingMembers = Vector("kind", "nonce", "clientTs", "serverTs", "room", "head")
  /** A ping: exactly the members of [[api.LiveFrame]], each once; `clientTs` any JSON number whose value is finite. */
  private def parsePing(text: String, maxBytes: Int): Option[Pinged] =
    LosslessJson.parseUtf8(text.getBytes(StandardCharsets.UTF_8), LosslessJson.Limits(maxBytes, 1, maxBytes, LosslessJson.StandardLimits.maxExponentAbs))
      .toOption.collect { case frame: LosslessJson.Obj if frame.fields.map(_._1).sorted == PingMembers.sorted => frame.fields.toMap }.flatMap { m =>
        (m("kind"), m("nonce"), m("clientTs"), m("serverTs"), m("room"), m("head")) match {
          case (kind: LosslessJson.Str, nonce: LosslessJson.Str, clientTs: LosslessJson.Number, LosslessJson.Null, room, LosslessJson.Null)
              if kind.value == Ping && nonce.value.nonEmpty && Syntax.plainText(nonce.value, MaxNonceChars) && clientTs.lexeme.toDouble.isFinite =>
            room match {
              case LosslessJson.Null => Some(Pinged(nonce.value, clientTs.lexeme.toDouble, None))
              case shown: LosslessJson.Str if shown.value.matches(Syntax.RoomId) => Some(Pinged(nonce.value, clientTs.lexeme.toDouble, Some(shown.value)))
              case _ => None
            }
          case _ => None
        }
      }
  def textFrame(frame: api.LiveFrame): WebSocketFrame = WebSocketFrame.Text(Wire.encode(api.LiveFrame.codecJson, frame).noSpaces)
  private def roomFrame(room: String, head: Int): WebSocketFrame = textFrame(api.LiveFrame(Room, None, None, None, Some(room), Some(head)))
  private val RoomsFrame: WebSocketFrame = textFrame(api.LiveFrame(Rooms, None, None, None, None, None))

  private[http] def create(id: Long, caller: Caller, reads: LiveReads[CheckedIO], standing: IO[Option[Standing]], report: (LiveSocket, Option[String]) => IO[Unit],
    limits: LiveLimits, timing: LiveTiming, time: TimeSource, log: String => IO[Unit]): IO[LiveSocket] =
    Ref.of[IO, State](State(Vector.empty, None, Map.empty, changed = false, roomsDue = false, None, caller.administrator, None, None, closed = false, None))
      .map(new LiveSocket(id, caller, reads, standing, report, limits, timing, time, log, _))
}
