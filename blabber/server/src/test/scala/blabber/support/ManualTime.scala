package blabber.support

import blabber.application.TimeSource
import cats.effect.{Deferred, IO, Ref}
import cats.syntax.all.*
import java.time.Instant
import scala.concurrent.duration.FiniteDuration

/** A clock that moves only when a test moves it. A sleeper wakes when the clock reaches its time, never earlier; a
  * cancelled sleeper is forgotten. [[sleeping]] signals when sleepers have registered, so that a test advances the clock
  * after them without polling. */
final class ManualTime private (state: Ref[IO, ManualTime.State]) extends TimeSource {
  import ManualTime.*

  def now: IO[Instant] = state.get.map(_.now)
  def sleep(duration: FiniteDuration): IO[Unit] =
    if (duration.toNanos <= 0) IO.unit
    else Deferred[IO, Unit].flatMap { wake =>
      IO.uncancelable { poll =>
        state.modify { s =>
          val sleeper = Sleeper(s.nextId, s.now.plusNanos(duration.toNanos), wake)
          val sleepers = s.sleepers :+ sleeper
          val (reached, waiting) = s.watchers.partition(_.count <= sleepers.size)
          (s.copy(nextId = s.nextId + 1, sleepers = sleepers, watchers = waiting), (sleeper.id, reached))
        }.flatMap { case (id, reached) => reached.traverse_(_.signal.complete(())).as(id) }
          .flatMap(id => poll(wake.get).onCancel(state.update(s => s.copy(sleepers = s.sleepers.filterNot(_.id == id)))))
      }
    }
  def advance(duration: FiniteDuration): IO[Unit] = state.modify { s =>
    val now = s.now.plusNanos(duration.toNanos)
    val (due, waiting) = s.sleepers.partition(sleeper => !sleeper.at.isAfter(now))
    (s.copy(now = now, sleepers = waiting), due)
  }.flatMap(_.traverse_(_.wake.complete(())))
  /** The wake times of the sleepers that are still waiting. */
  def sleepers: IO[Vector[Instant]] = state.get.map(_.sleepers.map(_.at))
  /** Completes once at least `count` sleepers wait. */
  def sleeping(count: Int): IO[Unit] = Deferred[IO, Unit].flatMap { signal =>
    state.modify { s =>
      if (s.sleepers.size >= count) (s, true) else (s.copy(watchers = s.watchers :+ Watcher(count, signal)), false)
    }.flatMap(ready => if (ready) IO.unit else signal.get)
  }
}
object ManualTime {
  private final case class Sleeper(id: Long, at: Instant, wake: Deferred[IO, Unit])
  private final case class Watcher(count: Int, signal: Deferred[IO, Unit])
  private final case class State(now: Instant, nextId: Long, sleepers: Vector[Sleeper], watchers: Vector[Watcher])
  def create(start: Instant): IO[ManualTime] = Ref.of[IO, State](State(start, 0L, Vector.empty, Vector.empty)).map(new ManualTime(_))
}
