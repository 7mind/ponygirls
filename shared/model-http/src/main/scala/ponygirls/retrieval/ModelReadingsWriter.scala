package ponygirls.retrieval

import cats.effect.{IO,Ref}
import cats.syntax.all.*
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import scala.concurrent.duration.*

/** What tells the state of a service's index for the four `index/` readings of a minute. */
trait IndexProbe {
  /** The index's state now, in whole sources; None for a service whose index has nothing to embed with. It is
    * bounded by its own store's bounds; the writer loop waits [[ModelReadingsWriter.ProbeDeadline]] for it and goes
    * on without it. The shared index's probes ([[IndexProbe.memory]], `PostgresRetrieval.probe`,
    * `ClickHouseRetrieval.probe`) answer numbers or fail, and the two SQL stores end the probe's one statement
    * when it has run for the deadline the probe is made with. */
  def state: IO[Option[IndexState]]
}
object IndexProbe {
  /** The probe of a service without an index to probe: no reading. */
  val none: IndexProbe = new IndexProbe {
    def state: IO[Option[IndexState]] = IO.pure(None)
  }
  /** The probe of the in-memory index: each `state` is [[MemoryRetrieval.indexState]] at the instant `clock` gives,
    * one unit of work that only reads: one pass over the index's rows under their monitor, which nothing bounds
    * and nothing interrupts, so `state` ends when the pass has. `config` for an index without a
    * profile, which has no state to tell: a service without an embedding block gives [[none]]. The probes of the
    * other stores of the shared index are `probe` of their classes (`PostgresRetrieval`, `ClickHouseRetrieval`),
    * which state the same numbers. */
  def memory(index: MemoryRetrieval,clock: IO[Instant]): IndexProbe = {
    RetrievalChecks(index.profile.nonEmpty,"config",IndexState.NoProfile)
    new IndexProbe {
      def state: IO[Option[IndexState]] = clock.flatMap(now => IO.blocking(Some(index.indexState(now))))
    }
  }
}

/** The loop that writes a process's model readings: once a minute what `recorder` held, with the index's state and
  * the process's presence, as the readings of `writer` for the minute that ended, in one unit of work of `store`.
  * It also settles the hours and keeps the retention, so that no service wires either. A process starts [[run]]
  * once, beside its other loops.
  *
  * `writer`: this process's id among the writers of the store (`config` unless it is one,
  * [[ModelReadings.isWriter]]; [[ModelReadingsWriter.drawWriter]] draws one). `adoption`: the adoption of the manifest
  * this process is bound to, as its ledger gave it at the start (`config` unless it is such a key,
  * [[AdoptionKey.wellFormed]]); None for a service without an embedding block. `probe`: the index's state. `clock`:
  * the wall clock, which names the minutes. `sleep`: how the loop waits (in production `IO.sleep`). `report`: the
  * service's log, told one line for each thing that went wrong: fixed texts, numbers and codes. A code is the
  * store's own for a failure of the store ([[ModelReadingsStore.failureCode]]), the code of a [[RetrievalError]],
  * which that type's contract keeps safe for a log ("Safe codes/messages only: never include provider bodies,
  * credentials or indexed content"), or `internal`; never a text of a failure.
  *
  * '''A pass''' begins at each minute boundary of `clock`, and not before: a loop that is woken early waits
  * again. It drains the recorder, asks the probe, writes; then settles and expires what is due.
  *
  *  - '''The minute.''' The readings are those of the minute that ended, and a writer never writes a minute at or
  *    before the last one it wrote: after a step back of the clock a pass takes nothing, the recorder goes on
  *    adding, and the first later minute holds it all; its presence says how many seconds it covers. After a step
  *    forwards the minutes passed over have no row: a gap.
  *  - '''The probe.''' One that fails, answers numbers outside their bounds or takes longer than
  *    [[ModelReadingsWriter.ProbeDeadline]] gives the minute no `index/` reading, never a zero, and a line.
  *  - '''The adoption.''' A minute that has a reading of the index keeps it, in the same unit of work, as the last
  *    reading of the index under `adoption` ([[ModelReadings.recordIndex]]): what the index held under that model
  *    stays when the model is replaced. A process whose binding is unverified, or holds because its service reports
  *    another manifest, writes under the adoption of its bound manifest all the same: the index it reads is the one
  *    built with it. Without an adoption nothing is kept so.
  *  - '''The write.''' A minute that the store could not take waits, at most
  *    [[ModelReadingsWriter.MaxBacklogMinutes]] of them, and is written again in the passes that follow, the oldest
  *    first; a newer one beyond the bound drops the oldest, which is counted and told, and is a gap. `conflict` for
  *    a minute that was tried before says that it is stored. Nothing the store does fails the loop.
  *  - '''The hours.''' An hour is settled ([[ModelReadings.settle]]) once
  *    [[ModelReadingsWriter.SettleLateness]] has passed after its end: by then every process whose clock went
  *    steadily has written its minutes of it or dropped them. Of its own minutes the loop knows it exactly: it
  *    settles no hour while a minute of that hour, or of an earlier one, waits in it, however far its clock
  *    stepped. The first pass settles the hours of the kept minutes, from the day the minutes' retention begins
  *    at: those another process settled are left as they are.
  *  - '''The retention.''' Minutes are kept [[ModelReadingsWriter.MinutesKeptDays]] days and hours
  *    [[ModelReadingsWriter.HoursKeptDays]]; each bound is the start of the UTC day that many days back. The loop
  *    expires when it starts and when the day has changed, at most [[ModelReadingsWriter.ExpiryStepsAPass]] calls a
  *    pass, and goes on in the passes that follow while the store says that more is left.
  *
  * '''At its start''', before the first minute boundary, the loop settles and expires as a pass does. '''When it is
  * cancelled''' the unit of work it has in hand ends first, under the store's own bounds, as it does for every
  * loop of a service. Then the loop writes what waits, takes what the recorder holds as the minute in progress
  * and writes that: a minute that waits is never dropped for the minute in progress while the store takes it.
  * [[ModelReadingsWriter.StopDeadline]] bounds what the stop writes so, and what is not written by then is lost;
  * a process that is killed loses what its memory held. */
final class ModelReadingsWriter(recorder: ModelRecorder,store: ModelReadingsStore,writer: String,adoption: Option[AdoptionKey],probe: IndexProbe,
  clock: IO[Instant],sleep: FiniteDuration => IO[Unit],report: String => IO[Unit]) {
  import ModelReadingsWriter.*
  RetrievalChecks(ModelReadings.isWriter(writer),"config","a writer of model readings is 22 characters of base64url")
  RetrievalChecks(adoption.forall(_.wellFormed),"config","the adoption of a writer of model readings is no key of a ledger's adoption")

  /** A line of the log, which cannot fail the loop. */
  private def told(line: String): IO[Unit] = IO.defer(report(line)).handleError(_ => ())
  /** A retrieval error's own code, the store's code for a failure of the store, otherwise `internal`. */
  private def code(error: Throwable): String = error match {
    case refused: RetrievalError => refused.code
    case other => store.failureCode(other).getOrElse(Internal)
  }
  /** `effect` for at most `deadline`: its outcome, or None when the deadline passed first. The loop does not wait
    * for an effect that is late: it is cancelled beside it. */
  private def within[A](deadline: FiniteDuration)(effect: IO[A]): IO[Option[Either[Throwable,A]]] =
    effect.attempt.start.bracket(running => IO.race(running.joinWithNever,sleep(deadline)).map(_.left.toOption))(running => running.cancel.start.void)

  /** The index's state of a minute: none where the probe gives none, failed, or was late. */
  private def probed: IO[Option[IndexState]] = within(ProbeDeadline)(IO.defer(probe.state)).flatMap {
    case Some(Right(Some(state))) if state.wellFormed => IO.pure(Some(state))
    case Some(Right(Some(_))) => told(s"$Lines index probe failed code=$OutOfBounds").as(None)
    case Some(Right(None)) => IO.pure(None)
    case Some(Left(error)) => told(s"$Lines index probe failed code=${code(error)}").as(None)
    case None => told(s"$Lines index probe late").as(None)
  }
  /** Takes what the recorder holds as the readings of `minute`, unless the writer wrote that minute or a later one:
    * then nothing is taken. A minute beyond the backlog's bound drops the oldest that waits. What was taken waits
    * from that moment on, so a loop that is cancelled while it asks `index` has lost nothing; the index's state
    * joins the minute when it is there. */
  private def taken(state: Ref[IO,State],minute: Long,index: IO[Option[IndexState]]): IO[Unit] = state.get.flatMap { before =>
    if(minute<ModelReadings.FirstMinute || minute>ModelReadings.LastMinute) told(s"$Lines the clock is outside the minutes that are kept")
    else if(before.last.exists(_>=minute)) IO.unit
    else for {
      dropped <- IO.uncancelable(_ => IO(recorder.drain()).flatMap { drained =>
        state.modify { held =>
          val waiting=held.backlog:+Pending(minute,Reading.of(Series.RecorderMinute,drained.seconds)::drained.readings,None,attempted=false)
          val over=(waiting.size-MaxBacklogMinutes).max(0)
          (held.copy(last=Some(minute),backlog=waiting.drop(over),dropped=held.dropped+over),if(over>0) Some(held.dropped+over) else None)
        }
      })
      _ <- dropped.traverse_(total => told(s"$Lines minute dropped waiting=$MaxBacklogMinutes dropped=$total"))
      indexed <- index
      _ <- state.update(held => held.copy(backlog=held.backlog.map(waiting => if(waiting.minute==minute) waiting.copy(index=indexed) else waiting)))
    } yield ()
  }
  /** A minute's unit of work: its readings, those of the index among them, and the index's state under the adoption. */
  private def unit(pending: Pending)(readings: ModelReadings): Unit = {
    readings.record(writer,pending.minute,pending.readings:::pending.index.toList.flatMap(_.readings))
    for(under <- adoption; index <- pending.index) readings.recordIndex(under,pending.minute,index)
  }
  /** Writes the minutes that wait, the oldest first, each in one unit of work, until one fails by the store. */
  private def written(state: Ref[IO,State]): IO[Unit] = state.get.map(_.backlog.headOption).flatMap {
    case None => IO.unit
    case Some(pending) =>
      val gone=state.update(held => held.copy(backlog=held.backlog.filterNot(_.minute==pending.minute)))
      state.update(held => held.copy(backlog=held.backlog.map(waiting => if(waiting.minute==pending.minute) waiting.copy(attempted=true) else waiting))) *>
        store.unit(unit(pending)).attempt.flatMap {
          case Right(()) => gone *> written(state)
          // A unit whose outcome the store did not tell was made again: the minute is stored.
          case Left(RetrievalError(Conflict,_,_)) if pending.attempted => gone *> written(state)
          case Left(RetrievalError(Conflict,_,_)) => told(s"$Lines a minute of this writer was stored already") *> gone *> written(state)
          case Left(RetrievalError(Invalid,_,_)) => told(s"$Lines a minute was refused code=$Invalid") *> gone *> written(state)
          case Left(error) => state.get.flatMap(held => told(s"$Lines write failed code=${code(error)} waiting=${held.backlog.size}"))
        }
  }
  /** Settles the hours that are due and not yet settled by this loop, from the first hour of the kept minutes on;
    * stops at a failure, and the next pass goes on from the hour that failed. An hour is due when
    * [[SettleLateness]] has passed after its end and no minute of it, or of an hour before it, waits in this loop:
    * such a minute is stored or dropped first. */
  private def settled(state: Ref[IO,State],now: Instant): IO[Unit] = {
    val late=Math.floorDiv(now.minusNanos(SettleLateness.toNanos).getEpochSecond,SecondsAnHour)-1
    val kept=minutesBound(now)/ModelReadings.MinutesAnHour
    def from(hour: Long,due: Long): IO[Unit] =
      if(hour>due || hour>ModelReadings.LastHour) IO.unit
      else store.unit(_.settle(hour)).attempt.flatMap {
        case Right(()) => state.update(_.copy(settleNext=Some(hour+1))) *> from(hour+1,due)
        case Left(error) => told(s"$Lines settle failed code=${code(error)}")
      }
    state.get.flatMap { held =>
      // The backlog is in the order of its minutes: its first is its oldest.
      val waiting=held.backlog.headOption.map(oldest => Math.floorDiv(oldest.minute,ModelReadings.MinutesAnHour.toLong)-1)
      from(held.settleNext.fold(kept)(_.max(kept)),waiting.fold(late)(_.min(late)))
    }
  }
  /** Expires the minutes and the hours before their bounds when the loop has not done so for the day of `now`:
    * bounded calls, and the rest in the passes that follow. */
  private def expired(state: Ref[IO,State],now: Instant): IO[Unit] = {
    val day=dayOf(now)
    val (minutes,hours)=(minutesBound(now),hoursBound(now))
    def step(left: Int): IO[Unit] =
      if(left==0) IO.unit
      else store.unit(readings => (readings.expireMinutes(minutes),readings.expireHours(hours))).attempt.flatMap {
        case Right((false,false)) => state.update(_.copy(expiredDay=Some(day)))
        case Right(_) => step(left-1)
        case Left(error) => told(s"$Lines expiry failed code=${code(error)}")
      }
    state.get.flatMap(held => if(held.expiredDay.contains(day)) IO.unit else step(ExpiryStepsAPass))
  }
  /** Tells the recorder's faults when their number rose. */
  private def faults(state: Ref[IO,State]): IO[Unit] = IO(recorder.faults).flatMap { counted =>
    state.modify(held => (held.copy(faults=counted),counted>held.faults)).flatMap(rose => IO.whenA(rose)(told(s"model recorder: faults=$counted")))
  }
  /** What every pass does after its write. */
  private def upkeep(state: Ref[IO,State],now: Instant): IO[Unit] = settled(state,now) *> expired(state,now) *> faults(state)
  private def pass(state: Ref[IO,State],now: Instant): IO[Unit] = taken(state,minuteOf(now)-1,probed) *> written(state) *> upkeep(state,now)
  /** Sleeps to the next minute boundary and makes a pass there. A loop that was woken before its boundary, or whose
    * clock stepped back while it slept, makes none: nothing is due before the boundary. */
  private def cycle(state: Ref[IO,State]): IO[Unit] = clock.flatMap { before =>
    sleep(untilBoundary(before)) *> clock.flatMap(after => if(minuteOf(after)>minuteOf(before)) guarded(pass(state,after)) else IO.unit)
  }
  /** A pass that went wrong in a way no step foresaw is told and ends; the loop goes on. */
  private def guarded(step: IO[Unit]): IO[Unit] = step.handleErrorWith(error => told(s"$Lines pass failed code=${code(error)}"))
  /** The end of a process that stops in order, within [[StopDeadline]]: what waits is written first, so that the
    * minute in progress drops none of it while the store takes it; then the minute in progress is taken and
    * written. */
  private def stopped(state: Ref[IO,State]): IO[Unit] =
    within(StopDeadline)(guarded(written(state) *> clock.flatMap(now => taken(state,minuteOf(now),IO.pure(None))) *> written(state))).void

  /** The loop. It never ends by itself and nothing a store or a probe does fails it. */
  def run: IO[Nothing] = Ref.of[IO,State](State(None,Vector.empty,0L,None,None,0L)).flatMap { state =>
    (guarded(clock.flatMap(upkeep(state,_))) *> cycle(state).foreverM).onCancel(stopped(state))
  }
}
object ModelReadingsWriter {
  /** The loop writes once a minute: a reading is of a minute, by the name of its row. */
  val Interval: FiniteDuration = 1.minute
  /** The most minutes that wait for a store that could not take them. */
  val MaxBacklogMinutes = 10
  /** How long after its end an hour is settled: every minute of it has been written by then, or dropped. */
  val SettleLateness: FiniteDuration = Interval*(MaxBacklogMinutes+1).toLong
  /** How long the loop waits for the index's probe. */
  val ProbeDeadline: FiniteDuration = 5.seconds
  /** How long a loop that is cancelled goes on writing. */
  val StopDeadline: FiniteDuration = 5.seconds
  /** The days minutes are kept: the 24-hour range reads them, and every longer one reads hours. */
  val MinutesKeptDays = 2
  /** The days hours are kept. */
  val HoursKeptDays = 30
  /** The most calls of an expiry in one pass. */
  val ExpiryStepsAPass = 20
  private val Lines = "model readings:"
  private val Internal = "internal"
  private val Conflict = "conflict"
  private val Invalid = "invalid"
  private val OutOfBounds = "out-of-bounds"
  private val SecondsAMinute = ModelReadings.SecondsAMinute.toLong
  private val SecondsAnHour = SecondsAMinute*ModelReadings.MinutesAnHour
  private val HoursADay = 24L
  private val SecondsADay = SecondsAnHour*HoursADay
  private val WriterBytes = 16

  /** A minute that waits for the store. `readings`: those of the calls and the presence. `index`: the index's state
    * of the minute, where the probe gave one. `attempted`: a unit that records it was begun. */
  private final case class Pending(minute: Long,readings: List[Reading],index: Option[IndexState],attempted: Boolean)
  /** What the loop keeps between its passes. `last`: the last minute it took readings for. `backlog`: the minutes
    * that wait, the oldest first. `dropped`: the minutes it dropped. `settleNext`: the hour it settles next.
    * `expiredDay`: the day whose expiry it finished. `faults`: the recorder's faults it has told. */
  private final case class State(last: Option[Long],backlog: Vector[Pending],dropped: Long,settleNext: Option[Long],expiredDay: Option[Long],faults: Long)

  private def minuteOf(now: Instant): Long = Math.floorDiv(now.getEpochSecond,SecondsAMinute)
  private def dayOf(now: Instant): Long = Math.floorDiv(now.getEpochSecond,SecondsADay)
  /** The time from `now` to the next minute boundary: a whole interval at a boundary. */
  private[retrieval] def untilBoundary(now: Instant): FiniteDuration =
    Interval-(Math.floorMod(now.getEpochSecond,SecondsAMinute).seconds+now.getNano.toLong.nanos)
  /** The first minute that is kept at `now`: the start of the UTC day [[MinutesKeptDays]] days back, within the
    * minutes a store keeps. */
  private[retrieval] def minutesBound(now: Instant): Long =
    ((dayOf(now)-MinutesKeptDays)*HoursADay*ModelReadings.MinutesAnHour).max(ModelReadings.FirstMinute).min(ModelReadings.LastMinute+1)
  /** The first hour that is kept at `now`: the start of the UTC day [[HoursKeptDays]] days back. */
  private[retrieval] def hoursBound(now: Instant): Long =
    ((dayOf(now)-HoursKeptDays)*HoursADay).max(ModelReadings.FirstHour).min(ModelReadings.LastHour+1)
  /** The id of a process that begins to write: 128 random bits as 22 characters of base64url. A process draws one
    * where it wires its recorder and passes it on. */
  def drawWriter: IO[String] = IO {
    val bytes=new Array[Byte](WriterBytes)
    new SecureRandom().nextBytes(bytes)
    Base64.getUrlEncoder.withoutPadding.encodeToString(bytes)
  }
}
