package reins

import reins.api.*
import scala.concurrent.duration.*

// One account. The only copy of a command is in the queue until its one dispatch.
// A bridge's tail lives here and nowhere else: it leaves with the bridge.
private[reins] final case class Room(
  bridges: Map[String, Room.Bridge],
  browsers: Map[String, Room.Browser],
  pending: Vector[Room.Pending],
  serial: Long,
) {
  import Room.*
  import ServerFrame.*

  def empty: Boolean = bridges.isEmpty && browsers.isEmpty
  def contains(id: String): Boolean = browsers.contains(id) || bridges.contains(id)

  def open(id: String, side: Side): Either[Failure, Room] =
    if (contains(id)) Left(Failure.Invalid)
    else side match {
      case Side.Browser if browsers.size < MaxBrowsers => Right(copy(browsers = browsers.updated(id, Browser(0, true, Vector.empty, None))))
      case Side.Bridge if bridges.size < MaxBridges => Right(copy(bridges = bridges.updated(id, Bridge(None, Tail.Empty))))
      case _ => Left(Failure.Busy)
    }

  private def refresh: Room = copy(browsers = browsers.map { (id, b) => id -> b.copy(dirty = true) })

  def close(id: String): Room =
    if (browsers.contains(id)) copy(browsers = browsers - id, pending = pending.filterNot(_.caller == id))
    else if (bridges.contains(id)) copy(bridges = bridges - id).cancel(_.bridge == id).refresh
    else this

  private def cancel(test: Pending => Boolean): Room = {
    val (lost, keep) = pending.partition(test)
    lost.foldLeft(copy(pending = keep)) { (room, p) =>
      room.reply(p.caller, p.request, Result.Refused(if (p.queued.isDefined) Failure.Offline else Failure.Uncertain))
    }
  }

  def expire(now: Long): Room = cancel(p => now - p.started >= ReplyDeadline.toNanos)

  private def reply(id: String, request: Int, result: Result): Room = {
    val b = browsers(id)
    copy(browsers = browsers.updated(id, b.copy(replies = b.replies :+ Reply(request, result))))
  }

  private def publish(id: String, p: Presence): Either[Failure, Room] = {
    val bridge = bridges(id)
    val previous = bridge.presence
    if (!valid(p) || previous.exists(old => old.sessionId != p.sessionId || old.projectKey != p.projectKey || old.host != p.host)) Left(Failure.Invalid)
    else if (previous.contains(p)) Right(this)
    else Right(copy(bridges = bridges.updated(id, bridge.copy(presence = Some(p)))).cancel(t => t.bridge == id && t.queued.exists {
      case _: Command.Prompt => !p.prompts
      case _: Command.Rename => false
      case _ => !p.inbox
    }).refresh)
  }

  // Only a session that is listed has a tail to read.
  private def transcript(id: String, frame: ClientFrame.Transcript): Either[Failure, Room] = {
    val bridge = bridges(id)
    if (bridge.presence.isEmpty || !frame.entries.forall(valid)) Left(Failure.Invalid)
    else {
      val base = if (frame.reset) Tail(Vector.empty, 0, 0L, bridge.tail.epoch + 1) else bridge.tail
      Right(copy(bridges = bridges.updated(id, bridge.copy(tail = base.extended(frame.entries)))))
    }
  }

  // A watch is a route and how far its reader got: it is sent the tail that route has and what is added to it.
  private def watch(id: String, route: Option[String]): Either[Failure, Room] =
    if (route.exists(_.length > MaxRoute)) Left(Failure.Invalid)
    else Right(copy(browsers = browsers.updated(id, browsers(id).copy(watch = route.map(Watch(_, Unseen, 0L))))))

  // A prompt needs a session that takes prompts. A name is for one session and is not a prompt: every listed
  // session takes one, whatever it shares. Neither goes to a project, where any of its bridges would answer.
  private def target(call: ClientFrame.Call): Option[String] = (call.target, call.command) match {
    case (Target.Session(id), _: Command.Prompt) => bridges.get(id).flatMap(_.presence).filter(_.prompts).map(_ => id)
    case (Target.Session(id), _: Command.Rename) => bridges.get(id).flatMap(_.presence).map(_ => id)
    case (Target.Project(_), _: Command.Prompt | _: Command.Rename) => None
    case (Target.Project(key), _) => bridges.collectFirst { case (id, Bridge(Some(p), _)) if p.inbox && p.projectKey == key => id }
    case _ => None
  }

  private def dispatch(id: String, b: Browser, call: ClientFrame.Call, now: Long): Either[Failure, Room] = {
    if (call.id <= b.last) Left(Failure.Invalid)
    // Reserve room for every in-flight reply, including failures on disconnect.
    else if (b.replies.size + pending.count(_.caller == id) >= MaxReplies) Left(Failure.Busy)
    else {
      val next = copy(browsers = browsers.updated(id, b.copy(last = call.id)))
      val result = target(call) match {
        case None => next.reply(id, call.id, Result.Refused(Failure.Offline))
        case Some(bridge) if pending.count(_.bridge == bridge) >= MaxPending => next.reply(id, call.id, Result.Refused(Failure.Busy))
        case Some(bridge) =>
          val ticket = Pending((serial + 1).toString, id, call.id, bridge, now, Some(call.command))
          next.copy(serial = serial + 1, pending = pending :+ ticket)
      }
      Right(result)
    }
  }

  def receive(id: String, input: ClientFrame, now: Long): Either[Failure, Room] = input match {
    case ClientFrame.Publish(p) if bridges.contains(id) => publish(id, p)
    case frame: ClientFrame.Transcript if bridges.contains(id) => transcript(id, frame)
    case ClientFrame.Watch(route) if browsers.contains(id) => watch(id, route)
    case call: ClientFrame.Call if browsers.contains(id) => dispatch(id, browsers(id), call, now)
    case ClientFrame.Finish(ticket, result) if bridges.contains(id) => pending.find(_.ticket == ticket) match {
      case None => Right(this) // A late reply cannot be reassigned to a newer request.
      case Some(p) if p.bridge == id && p.queued.isEmpty =>
        Right(copy(pending = pending.filterNot(_.ticket == ticket)).reply(p.caller, p.request, result))
      case _ => Left(Failure.Invalid)
    }
    case _ => Left(Failure.Invalid)
  }

  // What a watching browser has not been sent: nothing yet, the tail was replaced since, or it grew.
  private def unsent(b: Browser): Option[(Watch, Tail)] = for {
    w <- b.watch
    tail <- bridges.get(w.route).map(_.tail)
    if w.epoch != tail.epoch || w.next < tail.end
  } yield (w, tail)

  def ready(id: String): Boolean = !contains(id) || browsers.get(id).exists(b => b.dirty || b.replies.nonEmpty || unsent(b).isDefined) ||
    pending.exists(p => p.bridge == id && p.queued.isDefined)

  def take(id: String): (Option[ServerFrame], Room) = browsers.get(id) match {
    case Some(b) if b.replies.nonEmpty =>
      (b.replies.headOption, copy(browsers = browsers.updated(id, b.copy(replies = b.replies.tail))))
    case Some(b) if b.dirty =>
      val sessions = bridges.iterator.collect { case (route, Bridge(Some(p), _)) => Session(route, p) }.toList.sortBy(_.route)
      (Some(Roster(sessions)), copy(browsers = browsers.updated(id, b.copy(dirty = false))))
    case Some(b) if unsent(b).isDefined =>
      val (w, tail) = unsent(b).get
      // Entries dropped before this reader got them leave a hole: then it starts over with what is kept.
      val restart = w.epoch != tail.epoch || w.next < tail.first
      val from = if (restart) tail.first else w.next
      val entries = tail.from(from)
      (Some(Transcript(w.route, restart, entries)), copy(browsers = browsers.updated(id, b.copy(watch = Some(Watch(w.route, tail.epoch, from + entries.size))))))
    case _ => pending.indexWhere(p => p.bridge == id && p.queued.isDefined) match {
      case -1 => (None, this)
      case index =>
        val p = pending(index)
        (p.queued.map(Dispatch(p.ticket, _)), copy(pending = pending.updated(index, p.copy(queued = None))))
    }
  }
}

private[reins] object Room {
  final case class Bridge(presence: Option[Presence], tail: Tail)
  /** The route a browser reads and how far it got: `epoch` of the tail it was sent from, `next` entry to send. */
  final case class Watch(route: String, epoch: Long, next: Long)
  final case class Browser(last: Int, dirty: Boolean, replies: Vector[ServerFrame.Reply], watch: Option[Watch])
  final case class Pending(ticket: String, caller: String, request: Int, bridge: String, started: Long, queued: Option[Command])

  /** The newest entries a bridge sent of its session's conversation, bounded in number and in size. `first`
    * numbers the oldest one kept. The numbers of a tail never repeat; a tail that replaces it has the next
    * `epoch`. A bridge that has sent nothing has the empty tail. */
  final case class Tail(entries: Vector[Entry], size: Int, first: Long, epoch: Long) {
    def end: Long = first + entries.size
    def extended(more: Seq[Entry]): Tail = {
      val all = entries ++ more
      var total = size + more.iterator.map(weight).sum
      var dropped = 0
      while (all.size - dropped > MaxTailEntries || total > MaxTailSize) { total -= weight(all(dropped)); dropped += 1 }
      Tail(all.drop(dropped), total, first + dropped, epoch)
    }
    /** The entries from number `from` on. A tail, and so any part of it, is small enough for one frame. */
    def from(from: Long): List[Entry] = entries.drop((from - first).toInt).toList
  }
  object Tail { val Empty: Tail = Tail(Vector.empty, 0, 0L, 0L) }

  val Empty: Room = Room(Map.empty, Map.empty, Vector.empty, 0L)
  val ReplyDeadline: FiniteDuration = 30.seconds
  // A whole tail travels in one frame, so that a reader never holds half of one. Plain text takes at most three
  // bytes a unit on the way in and two characters a unit on the way out, which keeps this many units with their
  // entries below Wire.FrameBytes, as a bridge's frame is measured and as a browser measures the server's.
  val MaxTailEntries = 200
  val MaxTailSize: Int = 256 * 1024
  val MaxEntryText = 8000
  private val MaxEntryLabel = 128
  private val MaxEntryTime = 64
  // No tail has this epoch.
  private val Unseen = -1L
  private val MaxRoute = 64
  private val MaxLabel = 256
  private val MaxPath = 1024
  private val MaxTime = 64
  private val MaxBrowsers = 16
  private val MaxBridges = 64
  private val MaxReplies = 32
  private val MaxPending = 16

  // UTF-16 units, as the bridge counts them.
  private def weight(e: Entry): Int = e.text.length + e.label.length + e.at.length
  // Text as a bridge cleans it. An escaped control character takes six times its length on the wire, and a tail
  // of them would not fit the one frame it travels in.
  private def plain(text: String): Boolean = text.forall(c => !Character.isISOControl(c) || c == '\n' || c == '\t')
  private def valid(e: Entry): Boolean =
    e.text.length <= MaxEntryText && e.label.length <= MaxEntryLabel && e.at.length <= MaxEntryTime && plain(e.text) && plain(e.label) && plain(e.at)

  // What a list shows of a session is one line: a bridge sends it as such.
  private def line(text: String, limit: Int): Boolean =
    text.length <= limit && !text.exists(c => Character.isISOControl(c) || c == '\u2028' || c == '\u2029')
  private def valid(p: Presence): Boolean =
    (p.inbox || p.prompts) && p.projectKey.matches("[a-f0-9]{64}") &&
      p.host.nonEmpty && line(p.host, 255) && p.sessionId.nonEmpty && p.sessionId.length <= 256 &&
      line(p.user, MaxLabel) && line(p.cwd, MaxPath) && line(p.name, MaxLabel) && line(p.firstMessage, MaxLabel) && line(p.project, MaxLabel) &&
      p.inboxVersion.length <= 128 && p.startedAt.forall(line(_, MaxTime)) && p.since.forall(line(_, MaxTime))
}
