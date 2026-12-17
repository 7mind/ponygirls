package reins

import reins.api.*
import scala.concurrent.duration.*

// One account. The only copy of a command is in the queue until its one dispatch.
private[reins] final case class Room(
  bridges: Map[String, Option[Presence]],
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
      case Side.Browser if browsers.size < MaxBrowsers => Right(copy(browsers = browsers.updated(id, Browser(0, true, Vector.empty))))
      case Side.Bridge if bridges.size < MaxBridges => Right(copy(bridges = bridges.updated(id, None)))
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
    val previous = bridges(id)
    if (!valid(p) || previous.exists(old => old.sessionId != p.sessionId || old.projectKey != p.projectKey || old.host != p.host)) Left(Failure.Invalid)
    else if (previous.contains(p)) Right(this)
    else Right(copy(bridges = bridges.updated(id, Some(p))).cancel(t => t.bridge == id && t.queued.exists {
      case _: Command.Prompt => !p.prompts
      case _ => !p.inbox
    }).refresh)
  }

  private def target(call: ClientFrame.Call): Option[String] = (call.target, call.command) match {
    case (Target.Session(id), _: Command.Prompt) => bridges.get(id).flatten.filter(_.prompts).map(_ => id)
    case (Target.Project(key), _: Command.Prompt) => None
    case (Target.Project(key), _) => bridges.collectFirst { case (id, Some(p)) if p.inbox && p.projectKey == key => id }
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
    case call: ClientFrame.Call if browsers.contains(id) => dispatch(id, browsers(id), call, now)
    case ClientFrame.Finish(ticket, result) if bridges.contains(id) => pending.find(_.ticket == ticket) match {
      case None => Right(this) // A late reply cannot be reassigned to a newer request.
      case Some(p) if p.bridge == id && p.queued.isEmpty =>
        Right(copy(pending = pending.filterNot(_.ticket == ticket)).reply(p.caller, p.request, result))
      case _ => Left(Failure.Invalid)
    }
    case _ => Left(Failure.Invalid)
  }

  def ready(id: String): Boolean = !contains(id) || browsers.get(id).exists(b => b.dirty || b.replies.nonEmpty) ||
    pending.exists(p => p.bridge == id && p.queued.isDefined)

  def take(id: String): (Option[ServerFrame], Room) = browsers.get(id) match {
    case Some(b) if b.replies.nonEmpty =>
      (b.replies.headOption, copy(browsers = browsers.updated(id, b.copy(replies = b.replies.tail))))
    case Some(b) if b.dirty =>
      val sessions = bridges.iterator.collect { case (route, Some(p)) => Session(route, p) }.toList.sortBy(_.route)
      (Some(Roster(sessions)), copy(browsers = browsers.updated(id, b.copy(dirty = false))))
    case _ => pending.indexWhere(p => p.bridge == id && p.queued.isDefined) match {
      case -1 => (None, this)
      case index =>
        val p = pending(index)
        (p.queued.map(Dispatch(p.ticket, _)), copy(pending = pending.updated(index, p.copy(queued = None))))
    }
  }
}

private[reins] object Room {
  final case class Browser(last: Int, dirty: Boolean, replies: Vector[ServerFrame.Reply])
  final case class Pending(ticket: String, caller: String, request: Int, bridge: String, started: Long, queued: Option[Command])
  val Empty: Room = Room(Map.empty, Map.empty, Vector.empty, 0L)
  val ReplyDeadline: FiniteDuration = 30.seconds
  private val MaxBrowsers = 16
  private val MaxBridges = 64
  private val MaxReplies = 32
  private val MaxPending = 16

  private def valid(p: Presence): Boolean =
    (p.inbox || p.prompts) && p.projectKey.matches("[a-f0-9]{64}") &&
      p.host.nonEmpty && p.host.length <= 255 && p.sessionId.nonEmpty && p.sessionId.length <= 256 &&
      p.name.length <= 256 && p.project.length <= 256 && p.inboxVersion.length <= 128 && p.busySince.forall(_.length <= 64)
}
