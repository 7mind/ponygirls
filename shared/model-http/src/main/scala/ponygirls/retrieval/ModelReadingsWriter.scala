package ponygirls.retrieval

import cats.effect.{IO,Ref}
import cats.syntax.all.*
import distage.ModuleDef
import ponygirls.runtime.{CheckedIO, CheckedModule}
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
  private val settings = ReadingsLoop.Settings(writer, adoption)
  private val loop = CheckedModule.wire[ReadingsLoop[CheckedIO]](new ModuleDef {
    include(ReadingsLoop.logic[CheckedIO])
    make[ReadingsLoop.Settings].fromValue(settings)
    make[ModelRecorder].fromValue(recorder)
    make[ModelReadingsStore].fromValue(store)
    make[IndexProbe].fromValue(probe)
    make[CheckedIO[Nothing, Instant]].fromValue(clock.map(Right(_)))
    make[FiniteDuration => IO[Unit]].fromValue(sleep)
    make[ModelLog[CheckedIO]].fromValue(ModelLog.callback(report))
    make[ReadingsLoop.Recorder[CheckedIO]].from[ModelReadingsWriter.Recording]
    make[ReadingsLoop.Store[CheckedIO]].from[ModelReadingsWriter.Units]
    make[ReadingsLoop.Probe[CheckedIO]].from[ModelReadingsWriter.Probing]
    make[ReadingsLoop.Schedule[CheckedIO]].from[ModelReadingsWriter.Fibers]
  })
  /** The loop. It never ends by itself and nothing a store or a probe does fails it. */
  def run: IO[Nothing] = loop.run.rethrow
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
  private val SecondsAMinute = ModelReadings.SecondsAMinute.toLong
  private[retrieval] val SecondsAnHour = SecondsAMinute*ModelReadings.MinutesAnHour
  private val HoursADay = 24L
  private val SecondsADay = SecondsAnHour*HoursADay
  private val WriterBytes = 16

  import ReadingsLoop.{Buffer, Failure, State}

  private def failure(store: ModelReadingsStore)(error: Throwable): Failure = error match {
    case refused: RetrievalError => Failure.Refused(refused.code)
    case other => Failure.Failed(store.failureCode(other).getOrElse("internal"))
  }
  private final class Units(store: ModelReadingsStore) extends ReadingsLoop.Store[CheckedIO] {
    def unit[A](work: ModelReadings => A): CheckedIO[Failure, A] = store.unit(work).attempt.map(_.left.map(failure(store)))
  }
  private final class Probing(probe: IndexProbe, store: ModelReadingsStore) extends ReadingsLoop.Probe[CheckedIO] {
    def state: CheckedIO[Failure, Option[IndexState]] = IO.defer(probe.state).attempt.map(_.left.map(failure(store)))
  }
  private final class Recording(recorder: ModelRecorder) extends ReadingsLoop.Recorder[CheckedIO] {
    def faults: CheckedIO[Nothing, Long] = IO(Right(recorder.faults))
    def fresh(initial: State): CheckedIO[Nothing, Buffer[CheckedIO]] = Ref.of[IO, State](initial).map { ref =>
      Right(new Buffer[CheckedIO] {
        def get: CheckedIO[Nothing, State] = ref.get.map(Right(_))
        def modify[A](f: State => (State, A)): CheckedIO[Nothing, A] = ref.modify(f).map(Right(_))
        def update(f: State => State): CheckedIO[Nothing, Unit] = ref.update(f).map(Right(_))
        def drain[A](save: (State, Drained) => (State, A)): CheckedIO[Nothing, A] =
          IO.uncancelable(_ => IO(recorder.drain()).flatMap(drained => modify(held => save(held, drained))))
      })
    }
  }
  private final class Fibers(waitFor: FiniteDuration => IO[Unit], store: ModelReadingsStore) extends ReadingsLoop.Schedule[CheckedIO] {
    def sleep(time: FiniteDuration): CheckedIO[Nothing, Unit] = waitFor(time).map(Right(_))
    def within[E, A](deadline: FiniteDuration)(effect: CheckedIO[E, A]): CheckedIO[Nothing, Option[Either[E, A]]] =
      effect.start.bracket(running => IO.race(running.joinWithNever, waitFor(deadline)).map(won => Right(won.left.toOption)))(running => running.cancel.start.void)
    def guard(step: CheckedIO[Nothing, Unit]): CheckedIO[Failure, Unit] = step.rethrow.attempt.map(_.left.map(failure(store)))
    def onCancel[A](action: CheckedIO[Nothing, A])(cleanup: CheckedIO[Nothing, Unit]): CheckedIO[Nothing, A] = action.onCancel(cleanup.rethrow)
  }

  private[retrieval] def minuteOf(now: Instant): Long = Math.floorDiv(now.getEpochSecond,SecondsAMinute)
  private[retrieval] def dayOf(now: Instant): Long = Math.floorDiv(now.getEpochSecond,SecondsADay)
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
