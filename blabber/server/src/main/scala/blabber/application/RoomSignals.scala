package blabber.application

import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*

/** Process-local "something was committed in this room" signals for waiting pulls. Correctness never depends on them:
  * a client that misses one (another replica, a restart) catches up from the store by its cursor. The map holds a room
  * only while a pull is subscribed to it. */
final class RoomSignals private (state: Ref[IO, Map[String, RoomSignals.Entry]]) {
  import RoomSignals.*

  /** Registered for the resource's lifetime, also when the subscriber is cancelled. */
  def subscribe(room: String): Resource[IO, Subscription] = {
    val register = Deferred[IO, Unit].flatMap { fresh =>
      state.update(rooms => rooms.updated(room, rooms.get(room).fold(Entry(fresh, 1))(entry => entry.copy(subscribers = entry.subscribers + 1))))
    }
    val unregister = state.update { rooms =>
      rooms.get(room).fold(rooms)(entry => if (entry.subscribers == 1) rooms - room else rooms.updated(room, entry.copy(subscribers = entry.subscribers - 1)))
    }
    Resource.make(register)(_ => unregister).as(new Subscription(state.get.map(_(room).signal.get)))
  }

  /** Completes every wait armed in the room before this call. Call it after the commit it announces. */
  def publish(room: String): IO[Unit] = Deferred[IO, Unit].flatMap { fresh =>
    state.modify { rooms =>
      rooms.get(room).fold((rooms, Option.empty[Deferred[IO, Unit]]))(entry => (rooms.updated(room, entry.copy(signal = fresh)), Some(entry.signal)))
    }.flatMap(_.traverse_(_.complete(())))
  }

  def subscribers(room: String): IO[Int] = state.get.map(_.get(room).fold(0)(_.subscribers))
  def rooms: IO[Int] = state.get.map(_.size)
}
object RoomSignals {
  private final case class Entry(signal: Deferred[IO, Unit], subscribers: Int)

  /** `arm` yields a wait that completes at the first publish after `arm` ran. Arm before reading the store: a commit
    * the read does not show publishes afterwards, so the armed wait sees it. */
  final class Subscription private[RoomSignals] (val arm: IO[IO[Unit]])

  def create: IO[RoomSignals] = Ref.of[IO, Map[String, Entry]](Map.empty).map(new RoomSignals(_))
}
