package blabber.application

import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import ponygirls.runtime.CheckedIO

/** Process-local "something was committed in this room" signals for waiting pulls. Correctness never depends on them:
  * a client that misses one (another replica, a restart) catches up from the store by its cursor. The map holds a room
  * only while a pull is subscribed to it. */
final class RoomSignals private (state: Ref[IO, Map[String, RoomSignals.Entry]]) extends PullSignals[CheckedIO] {
  import RoomSignals.*

  /** Registered for the resource's lifetime, also when the subscriber is cancelled. */
  private def subscribe(room: String): Resource[IO, Unit] = {
    val register = Deferred[IO, Unit].flatMap { fresh =>
      state.update(rooms => rooms.updated(room, rooms.get(room).fold(Entry(fresh, 1))(entry => entry.copy(subscribers = entry.subscribers + 1))))
    }
    val unregister = state.update { rooms =>
      rooms.get(room).fold(rooms)(entry => if (entry.subscribers == 1) rooms - room else rooms.updated(room, entry.copy(subscribers = entry.subscribers - 1)))
    }
    Resource.make(register)(_ => unregister)
  }

  def waiting[A](room: String, deadline: CheckedIO[Nothing, Unit])(use: PullSubscription[CheckedIO] => CheckedIO[ChatFailure, A]): CheckedIO[ChatFailure, A] =
    subscribe(room).use { _ =>
      Deferred[IO, Unit].flatMap { expired =>
        (deadline *> expired.complete(())).background.surround {
          use(new PullSubscription[CheckedIO] {
            def arm: CheckedIO[Nothing, CheckedIO[Nothing, Wake]] = state.get.map { rooms =>
              val signal = rooms(room).signal
              Right(IO.race(signal.get, expired.get).map(result => Right(result.fold(_ => Wake.Committed, _ => Wake.Expired))))
            }
          })
        }
      }
    }

  /** Completes every wait armed in the room before this call. Call it after the commit it announces. */
  def publish(room: String): CheckedIO[Nothing, Unit] = Deferred[IO, Unit].flatMap { fresh =>
    state.modify { rooms =>
      rooms.get(room).fold((rooms, Option.empty[Deferred[IO, Unit]]))(entry => (rooms.updated(room, entry.copy(signal = fresh)), Some(entry.signal)))
    }.flatMap(_.traverse_(_.complete(()))).as(Right(()))
  }

  def subscribers(room: String): IO[Int] = state.get.map(_.get(room).fold(0)(_.subscribers))
  def rooms: IO[Int] = state.get.map(_.size)
}
object RoomSignals {
  private final case class Entry(signal: Deferred[IO, Unit], subscribers: Int)

  def create: IO[RoomSignals] = Ref.of[IO, Map[String, Entry]](Map.empty).map(new RoomSignals(_))
}
