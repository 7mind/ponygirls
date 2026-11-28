package blabber.support

import blabber.application.TimeSource
import cats.effect.{Deferred, IO, Ref}
import cats.syntax.all.*
import java.time.Instant
import scala.concurrent.duration.FiniteDuration

/** A clock that moves only when a test moves it. A sleeper wakes when the clock reaches its time, never earlier; a
  * cancelled sleeper is forgotten. */
final class ManualTime private (state: Ref[IO, ManualTime.State]) extends TimeSource {
  import ManualTime.*

  def now: IO[Instant] = state.get.map(_.now)
  def sleep(duration: FiniteDuration): IO[Unit] =
    if (duration.toNanos <= 0) IO.unit
    else Deferred[IO, Unit].flatMap { wake =>
      IO.uncancelable { poll =>
        state.modify { s =>
          val sleeper = Sleeper(s.nextId, s.now.plusNanos(duration.toNanos), wake)
          val (met, waiting) = s.watchers.partition(_.wanted(sleeper.at))
          (s.copy(nextId = s.nextId + 1, sleepers = s.sleepers :+ sleeper, watchers = waiting), (sleeper.id, met))
        }.flatMap((id, met) => met.traverse_(_.met.complete(())) *> poll(wake.get).onCancel(state.update(s => s.copy(sleepers = s.sleepers.filterNot(_.id == id)))))
      }
    }
  def advance(duration: FiniteDuration): IO[Unit] = state.modify { s =>
    val now = s.now.plusNanos(duration.toNanos)
    val (due, waiting) = s.sleepers.partition(sleeper => !sleeper.at.isAfter(now))
    (s.copy(now = now, sleepers = waiting), due)
  }.flatMap(_.traverse_(_.wake.complete(())))
  /** The wake times of the sleepers that are still waiting. */
  def sleepers: IO[Vector[Instant]] = state.get.map(_.sleepers.map(_.at))
  /** Completes once a sleeper whose wake time satisfies `wanted` waits (one already waiting included): a barrier, not a
    * poll. */
  def sleeping(wanted: Instant => Boolean): IO[Unit] = Deferred[IO, Unit].flatMap { met =>
    state.modify { s =>
      if (s.sleepers.exists(sleeper => wanted(sleeper.at))) (s, IO.unit)
      else (s.copy(watchers = s.watchers :+ Watcher(wanted, met)), met.get)
    }.flatten
  }
}
object ManualTime {
  private final case class Sleeper(id: Long, at: Instant, wake: Deferred[IO, Unit])
  private final case class Watcher(wanted: Instant => Boolean, met: Deferred[IO, Unit])
  private final case class State(now: Instant, nextId: Long, sleepers: Vector[Sleeper], watchers: Vector[Watcher])
  def create(start: Instant): IO[ManualTime] = Ref.of[IO, State](State(start, 0L, Vector.empty, Vector.empty)).map(new ManualTime(_))
}
