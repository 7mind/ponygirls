package blabber.storage.clickhouse

import blabber.domain.CallerStanding
import blabber.storage.{ChatTransaction, Pending, PullRule, SessionPull}
import cats.effect.{Deferred, IO}
import cats.effect.kernel.Outcome.{Canceled, Errored, Succeeded}
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.ReadLimits
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.collection.immutable.TreeMap
import scala.collection.mutable
import scala.util.control.{NoStackTrace, NonFatal}

/** What a suite puts into the steps in which a storage writes the acknowledgements of its pulls ([[PullSteps]]): a
  * constructor value of the storage, and no part of the port. A serving process has [[StepHook.None]].
  *
  * '''What it holds.''' [[unit]] runs the unit of work of one step. A suite waits there for a gate of its own before
  * it runs the unit: a step is then held before its unit arrives in the engine's queue of units that may write,
  * outside every unit of the engine and after the step before it has ended, since steps run one at a time. While it
  * is held, no pull that has read its answer is taken, recorded or answered; pulls go on reading their answers and
  * wait for the step; and every other unit of work, one that only reads or one that may write, runs and takes effect,
  * because nothing of the engine is held. When the suite lets the unit run, that one step takes what waits, in the
  * order in which it came, as far as a step reaches ([[PullSteps.reach]]). That is what the held cases need: a
  * pull's answer and its step apart, with whatever the case places between the two.
  *
  * '''What it does not hold.''' Nothing inside a step: not the time between its read and its writes, nor that between
  * its block and the block's read-back. What falls there is the engine's to show, by its own fixtures: a second
  * engine over the database, a server that is killed, a unit that waits in the queue.
  *
  * The same member is where a suite puts a store that fails between the steps and the storage's own units, so that a
  * failure it is armed with is the failure of a step: refused, so that nothing of the step exists, or lost after the
  * step's unit took effect. */
trait StepHook {
  /** Runs the unit of work of one step: `work` once, in one unit of work of the storage that may write, which
    * `transaction` begins, or in what a suite puts around that. What it fails with is the step's failure, and that of
    * every pull the step took. Where its effect is cancelled, by itself or by anything it runs, the step is over as
    * one of whose unit the storage does not know the outcome: every pull it took fails `outcome-unknown`, and so does
    * what waits for it where its work had not begun; the unit, where it runs on, runs to its end, and the work of a
    * step that is over takes no pull. */
  def unit[A](transaction: (ChatTransaction => A) => IO[A])(work: ChatTransaction => A): IO[A]
  /** Told how many pulls a step took, once its unit has ended well and before any of those pulls is answered: every
    * pull the step took counts, also one that came out empty there or that its judgement refused there, of which
    * the step wrote nothing. A step whose unit failed or was cancelled is not told. Whatever this ends with, a
    * value, what it throws or a cancellation, the pulls are answered as the unit recorded them. */
  def taken(pulls: Int): IO[Unit]
}
object StepHook {
  /** A serving process: the unit of a step is the storage's own, as it comes, and nobody is told. */
  val None: StepHook = new StepHook {
    def unit[A](transaction: (ChatTransaction => A) => IO[A])(work: ChatTransaction => A): IO[A] = transaction(work)
    def taken(pulls: Int): IO[Unit] = IO.unit
  }
}

/** The pulls of a storage, each in two parts, as [[blabber.storage.ChatStore.pull]] lets a store run one for which a
  * unit of work that may write is dear (the design's 2.3; owner decision Q271).
  *
  *  1. '''The answer''' is read in a unit that only reads ([[PullRule.atSnapshot]]): the participant, the judgement
  *     of the caller, the head of the room and the messages are of one state, the snapshot's, which holds what every
  *     unit and every pull that ended before the pull began wrote. It waits for no unit that writes. With the answer
  *     the storage keeps the participant's mark as that state has it ([[ChatUnit.mark]]). A pull that answers empty,
  *     or whose judgement throws, ends here and has written nothing.
  *  2. '''The queue.''' What the pull decided waits here for a step, from the moment the pull joins the queue: when
  *     its answer is read, or later where a pull of its participant that reached the storage before it has not
  *     joined yet ("One participant's pulls" below). A storage holds at most `most` pulls between the beginning of
  *     a pull and the end of its step; one beyond them fails `admission-full` before it reads.
  *  3. '''A step''' is one unit of work that may write, and steps run one at a time, one after another without a
  *     pause while pulls wait. When its work begins, a step takes what waits, in the order in which it came, as far
  *     as a step reaches ([[PullSteps.reach]]: the rows it decides from are the keys of one call of several reads,
  *     and it takes [[PullSteps.StepPulls]] pulls at the most). It reads, in one statement and before it decides anything, the description
  *     and the acknowledged state of the participant of every pull it took and the two rows of each of their rooms.
  *     Then it records the pulls one after another, each inside a scope of the unit, by
  *     [[PullRule.Decided.written]]:
  *      - where the participant's mark is the one the answer's state had, no unit has written the participant
  *        otherwise than by an acknowledgement since, the answer stands whatever the head of the room has become,
  *        and the acknowledgement is written as the answer's state decided it: the smaller of the cursor and the
  *        answer's head, never the cursor ([[PullRule.Since.OnlyAcknowledgements]]);
  *      - otherwise (the mark is another, or the participant is gone, or another participant has the session) the
  *        pull is decided again in the step's state, its caller judged again ([[PullRule.Since.Written]]): it
  *        answers empty and writes nothing where the participant is no longer active. A pull that is decided again
  *        reads its messages inside the queue of units that write; where more than a page of messages lies above
  *        its cursor the step does not read them and fails that pull `conflict-with-writer`, which the port allows
  *        in place of deciding again: made again, the pull reads outside the queue.
  *     Pulls of one participant that one step took are written in the order in which they came, each over what
  *     the one before it left in the unit; the block holds the last. What the work of one pull throws (its
  *     judgement; a row the store refuses) is that pull's alone: its scope is dropped and the step goes on. A read
  *     that fails ends the unit, and then every pull of the step.
  *  4. '''The end.''' A pull is answered when the unit of its step has ended: its block acknowledged and read back,
  *     so that every unit that begins afterwards reads the acknowledgement. A step that fails, whatever the failure,
  *     fails every pull it took with that failure. Whatever a step ends with, every pull it took is told an outcome.
  *
  * '''One participant's pulls''' join the queue in the order in which they reached the storage, whichever of their
  * answers was read first, and so they are written in that order: the pull that is recorded last supplies the
  * sight, and the activity is replaced only by a recorded pull that carries a report of one (a pull without one
  * keeps what was there), so the report that reached the storage last stands, as where a pull is one unit of work
  * that waits for the one before it (owner decision Q405). A pull stands in the line of its participant from the
  * moment it is admitted, before it reads anything: the line of the room, the owner and the session key that the
  * pull names. Its admission is one step of the storage's state, in which it is refused as one beyond the pulls
  * the storage holds, or is one of them and has its place in its line: the order in which pulls reached the
  * storage is the order of that step, and no later pull of a participant passes an earlier one between the two.
  * When its answer is read, it joins the queue once every pull that stood in that line before it has joined the
  * queue or has ended without an answer: it answered empty, it failed, or it was cancelled while it read. Until
  * then it waits in its line, outside the queue, and the later pulls of the participant behind it. Whatever ends
  * that wait, the pulls of the line whose turn has come with it join the queue in the same step of the storage's
  * state, in their order. Pulls of different participants stand in different lines and nothing orders them: each
  * joins the queue when its answer is read, whatever a pull of another participant does meanwhile.
  *
  * What a pull holds while it waits in its line is its place among the `most` pulls of the storage, and nothing of
  * the engine: its unit that only reads has ended, so it has no reader's place, and it is not in the queue, so no
  * step takes it. It waits no longer than the pulls before it read, and each of them reads as long as a unit that
  * only reads may, whatever it ends with: in a serving process about two minutes at the most (30 s for a reader's
  * place; a unit reads within 60 s of its opening read, and each statement, the opening one too, is awaited 25 s).
  * That a pull before it is cancelled does not shorten the wait: such a pull leaves the line when its read lets it
  * go ("Cancellation" below).
  *
  * '''A step that cannot begin.''' A step takes its pulls when its work begins, so a step whose unit ends before
  * that has taken none: one that the engine's queue of units that write refused or kept waiting too long, one whose
  * engine is closing. Such a step then takes what waits at that moment, as a step that began would have (from the
  * first on, as far as a step reaches), and fails each of those pulls with its failure. So every step, begun or not,
  * ends by answering or failing what it took, and takes one pull at least while one waits: no pull is taken by two
  * steps, the steps do not go on while nothing waits, and a pull that came when `n` waited before it is taken, and
  * then answered or failed, by the `n + 1`-th step after its arrival at the latest.
  *
  * '''Cancellation.''' A pull is cancelable while it reads its answer and while it waits in its line for a pull of
  * its participant that came before it: either leaves nothing, the pull stands in its line no longer, and what
  * waited behind it there waits for it no longer. Where it reads, a cancellation is acted on before its unit runs:
  * at once, or, where the unit waits for a reader's place, when the engine's admission gives it the place or that
  * wait has passed. A unit that runs runs to its end, and a cancellation that came meanwhile finds the pull where
  * it stands after its read: in its line, or in the queue. In the queue a pull is not cancelable, from the moment
  * it joins to the end of its step: what it decided is written, and no answer is given without it, so a
  * cancellation that finds it there, also in the instant in which it joins, ends with its step. So nothing may
  * leave a pull waiting for ever, and nothing does: the two paragraphs that follow.
  *
  * '''A step that is cancelled.''' The effect of a step's unit can end by a cancellation raised inside it (a suite's
  * hook does that; nothing of a serving process does). The engine lets a unit that runs run to its end whatever
  * becomes of its caller, so of such a step the storage does not know whether its block is written: every pull the
  * step took fails `outcome-unknown`, at once, and the unit may take effect after that, as that class says of a
  * read made right after the failure. Such a step is over when the steps mark it over, not at the cancellation
  * (`over`): work that begins before the mark takes and writes what waits; work that begins after takes nothing;
  * where none had begun, what waits is taken in its place, as with a step that cannot begin.
  *
  * '''Who runs the steps.''' The first pull that waits starts them, and they go on, in a fiber of their own, until
  * nothing waits: no pull's caller runs a step, so none is delayed by a step that took others' pulls after its own was
  * recorded, and a caller that goes away ends no step. Nothing holds that fiber, so nothing outside it cancels it;
  * and it runs neither of a step's two effects itself, the unit's and the hook's hearing of what was taken, each of
  * which runs in a fiber of its own whose end the steps read: so nothing inside them ends it either, an error or a
  * cancellation. While a pull waits, a step follows. When the engine is closed, each step fails as the engine
  * refuses a unit from then on (`runtime-closed`), and step by step every pull that waits fails with that.
  *
  * `store`: the storage's units of work. `most`: how many pulls the storage holds at once. `hook`: [[StepHook]]. */
private[clickhouse] final class PullSteps(store: ClickHouseChatStore, most: Int, hook: StepHook) {
  import PullSteps.{Line, Outcome, Place, State, Waiting}
  private val state = new AtomicReference(State(Vector.empty, stepping = false, step = 0L, taken = None, held = 0, pulls = 0L, lines = Map.empty))

  /** How many pulls have joined the queue and wait for a step to take them. */
  def waiting: IO[Int] = IO(state.get.queue.size)
  /** How many pulls stand in the line of their participant, outside the queue: those whose answer is not read yet,
    * and those that have read it and wait for a pull of their participant that came before them. */
  def lined: IO[(Int, Int)] = IO { val pulls = state.get.lines.values.flatMap(_.values); (pulls.count(_.isEmpty), pulls.count(_.nonEmpty)) }

  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = IO.uncancelable { poll =>
    // Admitted and in its line by one step of the state, or refused there, before it reads.
    IO(came(pull)).flatMap { place =>
      // Cancelable while it reads: a unit that only reads leaves nothing. A pull that ends without an answer,
      // cancelled here, empty or failed, leaves its line: what waited behind it there waits for it no longer.
      poll(store.reading((reads, unit) => PullRule.atSnapshot(reads, pull, judge).map(decided => (decided, unit.mark(decided.found))))).onCancel(gone(place).void).flatMap {
        case None => gone(place).as(Option.empty[Pending])
        case Some((decided, mark)) => Deferred[IO, Outcome].flatMap { written =>
          // Cancelable while it waits in its line, which leaves nothing either. From the queue on it is not:
          // a pull that is cancelled and stands in its line no longer has joined, and waits for its step.
          read(place, Waiting(decided, judge, mark, written)) *>
            poll(written.get).onCancel(gone(place).flatMap(stood => if (stood) IO.unit else written.get.void)).rethrow
        }
      }.onError { case _ => gone(place).void }.guarantee(IO(state.updateAndGet(now => now.copy(held = now.held - 1))).void)
    }
  }
  /** A pull comes, in one step of the state: it is refused, as one beyond the pulls the storage holds, and then
    * nothing of it is there; or it is one of those pulls and stands in the line of its participant, the last
    * there, as the number it came as. So the order in which the pulls of one participant reached the storage is the
    * order of this one step, which is the order of their numbers: no pull holds a place among the storage's pulls
    * and has yet to take its place in its line, where a later pull of its participant could pass it. */
  private def came(pull: SessionPull): Place = {
    val session = (pull.room, pull.owner, pull.sessionKey)
    var place = Option.empty[Place]
    state.updateAndGet { now =>
      place = Option.when(now.held < most)(Place(session, now.pulls))
      place.fold(now)(_ => now.copy(held = now.held + 1, pulls = now.pulls + 1, lines = now.lines.updated(session, now.lines.getOrElse(session, PullSteps.NoLine).updated(now.pulls, None))))
    }
    place.getOrElse(throw RuntimeFailure(Places.Full))
  }
  /** The answer of the pull at `place` is read: the pull joins the queue, or waits in its line with what it decided
    * where a pull that came before it stands there still. */
  private def read(place: Place, pull: Waiting): IO[Unit] = turned(place)(_.updated(place.number, Some(pull))).void
  /** The pull at `place` stands in its line no longer: it ended without an answer, or it was cancelled while it
    * waited there. Whether it stood there: a pull that did not has joined the queue. */
  private def gone(place: Place): IO[Boolean] = turned(place)(_ - place.number).map(_.contains(place.number))
  /** One step of the state: `change` of the line of `place`, and the turn of those that stand first in it. The
    * pulls of the line whose answers are read join the queue in the order in which they came, up to the first
    * that reads still: so who joins, and after whom, is decided once, with the change that lets them. Where no
    * step runs, the steps begin, in a fiber of their own. The line as it was before. */
  private def turned(place: Place)(change: Line => Line): IO[Line] = IO {
    var before = PullSteps.NoLine
    var begin = false
    state.updateAndGet { now =>
      before = now.lines.getOrElse(place.session, PullSteps.NoLine)
      val line = change(before)
      val joining = line.takeWhile(_._2.nonEmpty)
      val behind = line.drop(joining.size)
      begin = joining.nonEmpty && !now.stepping
      now.copy(queue = now.queue ++ joining.valuesIterator.flatten, stepping = now.stepping || joining.nonEmpty,
        lines = if (behind.isEmpty) now.lines - place.session else now.lines.updated(place.session, behind))
    }
    (before, begin)
  }.flatMap((before, begin) => (if (begin) steps.start.void else IO.unit).as(before))
  /** Step after step until nothing waits: that nothing waits and that the steps have ended are decided together.
    * Nothing that a step ends with ends them while a pull waits. */
  private def steps: IO[Unit] = step.attempt *> IO {
    var more = false
    state.updateAndGet { now => more = now.queue.nonEmpty; if (more) now else now.copy(stepping = false) }
    more
  }.flatMap(more => if (more) steps else IO.unit)
  /** `effect` in a fiber of its own, and what it ended with: its value, what it failed with, or nothing where it was
    * cancelled. The fiber of the steps runs none of a step's two effects itself, the unit's and the hook's hearing
    * of what was taken: an error is caught where it is raised, also where the effect is made, and a cancellation
    * that is raised inside an effect, by the hook or by anything below it, ends that effect's fiber alone. */
  private def ended[A](effect: => IO[A]): IO[Option[Either[Throwable, A]]] = IO.defer(effect).attempt.start.flatMap(_.join).flatMap {
    case Succeeded(ended) => ended.map(Option(_))
    case Errored(error) => IO.pure(Some(Left(error)))
    case Canceled() => IO.pure(None)
  }
  /** One step, which fails with nothing and is ended by nothing: whatever its unit's effect ended with, every pull
    * it took is told an outcome.
    *  - The unit ended well: the hook is told what the step took, and whatever that hearing ends with (a value, what
    *    it threw, a cancellation) each pull is answered as the unit recorded it.
    *  - The unit failed: every pull the step took fails with that failure.
    *  - The unit's effect was cancelled: every pull the step took fails `outcome-unknown`.
    * A step whose work has not begun when it is marked over (`over`) takes then what waits, as far as a step
    * reaches, in the work's place, and fails those pulls. */
  private def step: IO[Unit] = IO(state.get.step).flatMap { number =>
    ended(hook.unit(store.transaction[Vector[Outcome]]) { unit => val own = store.running; written(unit, own, begun(number)) }).flatMap { unit =>
      IO(over(number)).flatMap { took =>
        def fail(error: Throwable): IO[Unit] = took.merge.traverse_(_.written.complete(Left(error)))
        (unit, took) match {
          case (Some(Right(outcomes)), Right(pulls)) => ended(hook.taken(pulls.size)) *> pulls.zip(outcomes).traverse_((pull, outcome) => pull.written.complete(outcome))
          case (Some(Right(_)), Left(_)) => fail(new IllegalStateException("store invariant: a step's unit ended without its work"))
          case (Some(Left(error)), _) => fail(error)
          // The engine lets a unit that runs run to its end whatever becomes of its caller, so the block of a step
          // that was cancelled may yet be written: the storage does not know its outcome, and says so. What `over`
          // took in the work's place is not written and is told the same: less than is known, and safe.
          case (None, _) => fail(StorageFailure(StorageFailureClass.OutcomeUnknown, None))
        }
      }
    }
  }
  /** The work of the step `number` begins, on the engine's thread of the units that may write: it takes what waits,
    * in the order in which it came, as far as a step reaches; what came while its unit waited for its turn is in it.
    * A step marked over (`over`) takes nothing: work that begins after that mark fails here, before it reads or
    * writes; until the mark it takes, also where its unit's effect was cancelled. */
  private def begun(number: Long): Vector[Waiting] = {
    var took = Option.empty[Vector[Waiting]]
    state.updateAndGet { now =>
      if (now.step != number || now.taken.nonEmpty) { took = None; now }
      else { val pulls = now.queue.take(PullSteps.reach(now.queue)); took = Some(pulls); now.copy(queue = now.queue.drop(pulls.size), taken = Some(pulls)) }
    }
    took.getOrElse(throw new PullSteps.Over)
  }
  /** The step `number` is over, and from this instant its work takes nothing: that, and what the step took, are
    * decided together. What its work took (right); or, where it has not begun, what waits at this instant, as far
    * as a step reaches, taken in the work's place (left). */
  private def over(number: Long): Either[Vector[Waiting], Vector[Waiting]] = {
    var took: Either[Vector[Waiting], Vector[Waiting]] = Left(Vector.empty)
    state.updateAndGet { now =>
      now.taken match {
        case Some(pulls) => took = Right(pulls); now.copy(step = number + 1, taken = None)
        case None => val pulls = now.queue.take(PullSteps.reach(now.queue)); took = Left(pulls); now.copy(queue = now.queue.drop(pulls.size), step = number + 1)
      }
    }
    took
  }
  /** The work of a step in `unit`, whose rows `own` holds: the outcome of each pull, at its place. */
  private def written(unit: ChatTransaction, own: ChatUnit, pulls: Vector[Waiting]): Vector[Outcome] = {
    // One statement for every row the step decides from, before it decides anything.
    own.read(pulls.flatMap(_.rows).distinct, Vector.empty)
    pulls.map { waiting =>
      val pull = waiting.decided.pull
      val now = own.participantAt(pull.room, waiting.key)
      val since = if (now.exists(own.mark(_) == waiting.mark)) PullRule.Since.OnlyAcknowledgements else PullRule.Since.Written
      // Decided again, an active participant's pull reads what lies above its cursor: not beyond a page, in the queue.
      def beyond: Boolean = now.exists(_.active) && own.room(pull.room).exists(_.lastSeq.toLong - pull.after.max(0) > own.messagePage)
      if (since == PullRule.Since.Written && beyond) Left(StorageFailure(StorageFailureClass.ConflictWithWriter, None))
      else try own.attempt(waiting.decided.written(unit, waiting.judge, since)) catch { case NonFatal(error) => Left(error) }
    }
  }
}
private[clickhouse] object PullSteps {
  /** What a pull is answered: its answer, nothing for a pull that came out empty, or what failed it. */
  type Outcome = Either[Throwable, Option[Pending]]
  /** A pull whose answer is read and that waits, in its line or in the queue, for a step: what it decided, the
    * judgement of its caller, the mark of its participant in the answer's state, and where its outcome is told. */
  final case class Waiting(decided: PullRule.Decided, judge: CallerStanding => Unit, mark: ChatUnit.Mark, written: Deferred[IO, Outcome]) {
    /** The key of the pull's participant, which its answer's state held. */
    val key: String = Keys.participant(decided.pull.room, decided.pull.owner, Some(decided.pull.sessionKey))
    /** The rows a step decides the pull from: its participant's description and acknowledged state, its room and
      * the room's head. */
    val rows: Vector[(String, String)] =
      Vector(BlabberKinds.Participant -> key, BlabberKinds.Seen -> key, BlabberKinds.Room -> decided.pull.room, BlabberKinds.Head -> decided.pull.room)
  }
  /** The participant a pull names, by its room, owner and session key: known before anything is read. It is not
    * the storage's key of a participant, which no key holds for some parts ([[Keys.participant]]): a pull of such
    * parts finds no participant, and has its line as every pull has. */
  type Session = (String, String, String)
  /** The line of one participant: its pulls that are admitted and have not joined the queue, each under the number
    * it came as, in the order in which they came; a pull whose answer is read stands there with what it decided.
    * Its first pull reads still: one whose answer is read joins the queue in the step in which its turn comes. */
  type Line = TreeMap[Long, Option[Waiting]]
  val NoLine: Line = TreeMap.empty
  /** Where a pull stands: in the line of `session`, as the pull that came as `number`. */
  final case class Place(session: Session, number: Long)
  /** The pulls that wait in the queue, in the order in which they came there; whether the steps run; the number of
    * the step that is not over yet, or of the next where none runs; what that step's work took when it began:
    * nothing while it has not begun; how many pulls the storage holds, from a pull's admission to its end; how
    * many pulls have been admitted, which is the number the next comes as; and the lines of the participants that
    * have a pull which has not joined the queue: no empty line among them. */
  final case class State(queue: Vector[Waiting], stepping: Boolean, step: Long, taken: Option[Vector[Waiting]], held: Int, pulls: Long, lines: Map[Session, Line])
  /** What the work of a step fails with where it begins when its step is over: its unit writes nothing. */
  final class Over extends RuntimeException("a step's work began when the step was over") with NoStackTrace
  /** How far a step reaches: the rows it decides its pulls from are the keys of one call of several reads of the
    * engine (`ReadLimits.MaxKeys`, 256: the server refuses a request of more fields). A pull is decided from four
    * rows, two of its participant and two of its room, and pulls share the rows they have in common: a step takes
    * 127 pulls of the sessions of one room, 64 of sessions of 64 rooms. So a step's reads are one statement at its
    * beginning, whatever it takes, and that statement is what a commit of several units together can declare for
    * it. Pulls of one session share all four rows, so the rows bound none of them: the pulls a step takes are
    * bounded beside ([[StepPulls]]).
    *
    * Chosen against a step of 256 pulls whose rows are read in three calls, by measurement (`blabber/README.md`,
    * "The pull, in steps, and the admissions"; `ClickHousePullMeasurements`), at a load of 25 to 32: the pulls of
    * 127 sessions of one room are one step of four statements, 66 ms from its beginning to the last answer; through
    * the engine alone a unit that reads those rows in one call and puts 127 is 60 ms, and one that reads the rows
    * of 256 in three calls and puts 256 is 118 ms. A step of 256 would record 2 170 pulls a second against 2 120 in
    * steps of 127, and hold the queue of units that write twice as long before a post has its turn. */
  val StepKeys: Int = ReadLimits.MaxKeys
  /** How many pulls a step takes at the most, whatever rows they are decided from. The rows bound the pulls of
    * different sessions and not those of one, which share all four; and a pull that is decided again in a step costs
    * the unit its caller's judgement and a range of messages by itself, one pull after another. So a step is
    * bounded by its pulls too, and what waits beyond is the next step's: between two steps the units that may write
    * which arrived meanwhile have their turn.
    *
    * Chosen from the worst step that was measured (`blabber/README.md`, "The pull, in steps, and the admissions";
    * `ClickHousePullMeasurements`, the part `worst`): 127 pulls of one session whose caller's credential is a row of
    * the accounts, 200 messages above their cursor, each of about 30 bytes and without recipients or outlooks, every
    * pull decided again after an attach of the session, at a load of 28: one step of 381 statements of the account
    * adapter and 127 ranges, and a post that arrived as it began was answered 4.7 s later, 37 ms a pull. At those
    * rows a unit that may write waited behind the step a sixth of the 30 s it may wait for its turn, and the step
    * lasted a thirteenth of the 60 s a unit may last. Twice as many would be 9.5 s there and, three times slower on
    * a loaded host, the whole of the 30 s. It is also the most a step takes of one room's sessions by its rows, so
    * a room's wake loses nothing by it.
    *
    * '''What the number does not bound.''' That figure is of the lightest rows. A pull that is decided again reads
    * a range of messages that costs what a page weighs, and a page is bounded by weight, up to one answer of the
    * engine. A step of many such pulls over heavy pages can last longer than a unit that may write waits for its
    * turn (the units that arrived as it began are then answered `admission-timeout`) and longer than a unit may last
    * (the step then fails `unit-too-long`, and every pull it took with it: nothing of them exists, and made again
    * they read outside the queue). Nothing bounds what a step spends on the pulls it decides again, and no step
    * over heavy pages was measured (`blabber/README.md`, "What is not there yet"). */
  val StepPulls: Int = 127
  /** How many of `queue`, from its first on, one step takes: as many as [[StepKeys]] hold the rows of and no more
    * than [[StepPulls]]; one at least. What waits beyond is the next step's, in the order in which it came. */
  def reach(queue: Vector[Waiting]): Int = {
    val rows = mutable.HashSet.empty[(String, String)]
    val beyond = queue.indexWhere { pull => rows ++= pull.rows; rows.size > StepKeys }
    (if (beyond < 0) queue.size else beyond).min(StepPulls)
  }
}
