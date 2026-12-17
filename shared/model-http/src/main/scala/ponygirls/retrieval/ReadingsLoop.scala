package ponygirls.retrieval

import distage.{ModuleDef, TagKK}
import izumi.functional.bio.{Error2, F}
import java.time.Instant
import scala.concurrent.duration.FiniteDuration

/** Minute recording, settlement, expiry and shutdown, with one backlog per run. */
private[retrieval] trait ReadingsLoop[F[+_, +_]] {
  def run: F[Nothing, Nothing]
}
private[retrieval] object ReadingsLoop {
  import ModelReadingsWriter.*

  final case class Settings(writer: String, adoption: Option[AdoptionKey]) {
    RetrievalChecks(ModelReadings.isWriter(writer),"config","a writer of model readings is 22 characters of base64url")
    RetrievalChecks(adoption.forall(_.wellFormed),"config","the adoption of a writer of model readings is no key of a ledger's adoption")
  }
  /** Only a refusal of the readings port (not just a matching code from the store) can discard a minute. */
  enum Failure(val code: String) {
    case Refused(reason: String) extends Failure(reason)
    case Failed(reason: String) extends Failure(reason)
  }
  trait Store[F[+_, +_]] {
    def unit[A](work: ModelReadings => A): F[Failure, A]
  }
  trait Probe[F[+_, +_]] {
    def state: F[Failure, Option[IndexState]]
  }
  final case class Pending(minute: Long, readings: List[Reading], index: Option[IndexState], attempted: Boolean)
  final case class State(last: Option[Long], backlog: Vector[Pending], dropped: Long, settleNext: Option[Long], expiredDay: Option[Long], faults: Long)
  trait Recorder[F[+_, +_]] {
    def fresh(initial: State): F[Nothing, Buffer[F]]
    def faults: F[Nothing, Long]
  }
  trait Buffer[F[+_, +_]] {
    def get: F[Nothing, State]
    def modify[A](f: State => (State, A)): F[Nothing, A]
    def update(f: State => State): F[Nothing, Unit]
    /** Drain exactly once. Cancellation cannot intervene between the drain and saving it. */
    def drain[A](save: (State, Drained) => (State, A)): F[Nothing, A]
  }
  trait Schedule[F[+_, +_]] {
    def sleep(time: FiniteDuration): F[Nothing, Unit]
    /** On timeout start cancellation beside the caller; never wait for the late operation. */
    def within[E, A](deadline: FiniteDuration)(effect: F[E, A]): F[Nothing, Option[Either[E, A]]]
    /** A last-resort pass boundary: report a failure outside the individual steps by its safe code. */
    def guard(step: F[Nothing, Unit]): F[Failure, Unit]
    def onCancel[A](action: F[Nothing, A])(cleanup: F[Nothing, Unit]): F[Nothing, A]
  }

  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[ReadingsLoop[F]].from[Impl[F]]
  }

  private val Lines = "model readings:"
  private val Conflict = "conflict"
  private val Invalid = "invalid"
  private val OutOfBounds = "out-of-bounds"

  final class Impl[F[+_, +_]: Error2](recorder: Recorder[F], store: Store[F], settings: Settings, probe: Probe[F],
    clock: F[Nothing, Instant], schedule: Schedule[F], log: ModelLog[F]) extends ReadingsLoop[F] {
    private def told(line: String): F[Nothing, Unit] = log.report(line).catchAll(_ => F.unit)

    /** A failed, late or out-of-bounds probe leaves a gap, never a zero. */
    private def probed: F[Nothing, Option[IndexState]] = schedule.within(ProbeDeadline)(probe.state).flatMap {
      case Some(Right(Some(state))) if state.wellFormed => F.pure(Some(state))
      case Some(Right(Some(_))) => told(s"$Lines index probe failed code=$OutOfBounds").as(None)
      case Some(Right(None)) => F.pure(None)
      case Some(Left(error)) => told(s"$Lines index probe failed code=${error.code}").as(None)
      case None => told(s"$Lines index probe late").as(None)
    }

    /** Save the minute before asking the probe so cancellation cannot lose what the recorder held. */
    private def taken(state: Buffer[F], minute: Long, index: F[Nothing, Option[IndexState]]): F[Nothing, Unit] = state.get.flatMap { before =>
      if (minute < ModelReadings.FirstMinute || minute > ModelReadings.LastMinute) told(s"$Lines the clock is outside the minutes that are kept")
      else if (before.last.exists(_ >= minute)) F.unit
      else for {
        dropped <- state.drain { (held, drained) =>
          val waiting = held.backlog :+ Pending(minute, Reading.of(Series.RecorderMinute, drained.seconds) :: drained.readings, None, attempted = false)
          val over = (waiting.size - MaxBacklogMinutes).max(0)
          (held.copy(last = Some(minute), backlog = waiting.drop(over), dropped = held.dropped + over), Option.when(over > 0)(held.dropped + over))
        }
        _ <- F.traverse_(dropped)(total => told(s"$Lines minute dropped waiting=$MaxBacklogMinutes dropped=$total"))
        indexed <- index
        _ <- state.update(held => held.copy(backlog = held.backlog.map(waiting => if (waiting.minute == minute) waiting.copy(index = indexed) else waiting)))
      } yield ()
    }

    /** A minute and its adoption reading commit or roll back together. */
    private def unit(pending: Pending)(readings: ModelReadings): Unit = {
      readings.record(settings.writer, pending.minute, pending.readings ::: pending.index.toList.flatMap(_.readings))
      for (under <- settings.adoption; index <- pending.index) readings.recordIndex(under, pending.minute, index)
    }

    /** Oldest first, stopping at the first failed unit. On a repeated write a conflict confirms the first commit. */
    private def written(state: Buffer[F]): F[Nothing, Unit] = state.get.map(_.backlog.headOption).flatMap {
      case None => F.unit
      case Some(pending) =>
        def next: F[Nothing, Unit] = state.update(held => held.copy(backlog = held.backlog.filterNot(_.minute == pending.minute))) *> written(state)
        state.update(held => held.copy(backlog = held.backlog.map(waiting => if (waiting.minute == pending.minute) waiting.copy(attempted = true) else waiting))) *>
          store.unit(unit(pending)).attempt.flatMap {
            case Right(()) => next
            case Left(Failure.Refused(Conflict)) if pending.attempted => next
            case Left(Failure.Refused(Conflict)) => told(s"$Lines a minute of this writer was stored already") *> next
            case Left(Failure.Refused(Invalid)) => told(s"$Lines a minute was refused code=$Invalid") *> next
            case Left(error) => state.get.flatMap(held => told(s"$Lines write failed code=${error.code} waiting=${held.backlog.size}"))
          }
    }

    /** Never settle the hour of a waiting minute or a later hour. Resume at the first failed hour. */
    private def settled(state: Buffer[F], now: Instant): F[Nothing, Unit] = {
      val late = Math.floorDiv(now.minusNanos(SettleLateness.toNanos).getEpochSecond, SecondsAnHour) - 1
      val kept = minutesBound(now) / ModelReadings.MinutesAnHour
      def from(hour: Long, due: Long): F[Nothing, Unit] =
        if (hour > due || hour > ModelReadings.LastHour) F.unit
        else store.unit(_.settle(hour)).attempt.flatMap {
          case Right(()) => state.update(_.copy(settleNext = Some(hour + 1))) *> from(hour + 1, due)
          case Left(error) => told(s"$Lines settle failed code=${error.code}")
        }
      state.get.flatMap { held =>
        val waiting = held.backlog.headOption.map(oldest => Math.floorDiv(oldest.minute, ModelReadings.MinutesAnHour.toLong) - 1)
        from(held.settleNext.fold(kept)(_.max(kept)), waiting.fold(late)(_.min(late)))
      }
    }

    /** Expire once a day in bounded passes, until neither expiry has any work left. */
    private def expired(state: Buffer[F], now: Instant): F[Nothing, Unit] = {
      val day = dayOf(now)
      val (minutes, hours) = (minutesBound(now), hoursBound(now))
      def step(left: Int): F[Nothing, Unit] =
        if (left == 0) F.unit
        else store.unit(readings => (readings.expireMinutes(minutes), readings.expireHours(hours))).attempt.flatMap {
          case Right((false, false)) => state.update(_.copy(expiredDay = Some(day)))
          case Right(_) => step(left - 1)
          case Left(error) => told(s"$Lines expiry failed code=${error.code}")
        }
      state.get.flatMap(held => if (held.expiredDay.contains(day)) F.unit else step(ExpiryStepsAPass))
    }
    private def faults(state: Buffer[F]): F[Nothing, Unit] = recorder.faults.flatMap { counted =>
      state.modify(held => (held.copy(faults = counted), counted > held.faults)).flatMap(rose => F.when(rose)(told(s"model recorder: faults=$counted")))
    }
    private def upkeep(state: Buffer[F], now: Instant): F[Nothing, Unit] = settled(state, now) *> expired(state, now) *> faults(state)
    private def pass(state: Buffer[F], now: Instant): F[Nothing, Unit] = taken(state, minuteOf(now) - 1, probed) *> written(state) *> upkeep(state, now)
    private def guarded(step: F[Nothing, Unit]): F[Nothing, Unit] =
      schedule.guard(step).catchAll(error => told(s"$Lines pass failed code=${error.code}"))
    private def cycle(state: Buffer[F]): F[Nothing, Unit] = clock.flatMap { before =>
      schedule.sleep(untilBoundary(before)) *> clock.flatMap(after => if (minuteOf(after) > minuteOf(before)) guarded(pass(state, after)) else F.unit)
    }
    /** Flush what waits first, so that taking the unfinished minute drops none of it while the store works. */
    private def stopped(state: Buffer[F]): F[Nothing, Unit] = schedule.within(StopDeadline)(
      guarded(written(state) *> clock.flatMap(now => taken(state, minuteOf(now), F.pure(None))) *> written(state))
    ).void
    def run: F[Nothing, Nothing] = recorder.fresh(State(None, Vector.empty, 0L, None, None, 0L)).flatMap { state =>
      schedule.onCancel(guarded(clock.flatMap(upkeep(state, _))) *> cycle(state).forever)(stopped(state))
    }
  }
}
