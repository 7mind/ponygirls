package blabber.storage.clickhouse

import blabber.auth.Standing
import blabber.domain.CallerStanding
import blabber.storage.{ChatReads, ChatStore, ChatTransaction, Pending, SessionPull}
import cats.effect.IO
import java.time.Clock
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{ClickHouseEngine, ReadView}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval

/** [[ChatStore]] on the ClickHouse engine (`shared/clickhouse-runtime`): a unit of work is a unit of the engine (the
  * design's B2). `transaction` is `engine.write`, `read` is `engine.read`, and no unit opens another: the caller's
  * standing and the index are read and written through the unit's own view.
  *
  * How it keeps the port:
  *  - '''Atomic and isolated.''' What a unit that may write puts and deletes is one block of the engine's log, which
  *    every reader sees whole or not at all; a unit whose `work` threw commits nothing. Every unit reads one state,
  *    the one at the head it opened at, with its own writes: every call of a unit answers from that state, which is
  *    more than the port asks of a unit that only reads.
  *  - '''Exclusion.''' Units that may write run one at a time in this process, in the order they arrive, each on the
  *    state the one before it left; a unit that only reads waits for none of them and holds none back. A unit of
  *    another process (a `migrate` beside `serve`) that read the same head fails `conflict-with-writer`, whatever the
  *    two name: coarser than the port's sentence of the calls that exclude, never weaker.
  *  - '''The caller's standing''' is the account adapter's reads over the unit's view: judged in the unit's one
  *    state, read anew each time it is asked.
  *  - '''Bounds.''' A unit lasts at most the engine's bound from its opening read (60 s in production:
  *    `unit-too-long`) and is at most one block (`unit-too-large`); `expire` deletes a part a call, and its range of
  *    what is due begins beyond what this storage's earlier parts deleted of the room ([[ExpiryMemory]]). A part
  *    whose unit is refused by one of the two bounds fails with that class, as every unit does, and the room's next
  *    part names half as many messages: the storage takes that from the failure after the unit has ended, and
  *    passes the failure on as it is.
  *  - '''Failures of the store''' are the engine's, passed on as they are: `conflict-with-writer`, `unit-too-long`,
  *    `unit-too-large` (nothing of the unit exists) and `outcome-unknown` are `ponygirls.storage.StorageFailure`s of
  *    their classes. The engine's `store-unavailable` and `store-fault` and the failures of its queue and of its
  *    readers' admission carry no class: nothing of such a unit exists, and a caller takes them for an unknown
  *    outcome, which is less than the engine knows and safe.
  *
  * '''A pull is no unit of work''' but an operation in two parts ([[PullSteps]]): its answer is read in a unit
  * that only reads, at a snapshot, beside the units that write; what it decided waits, behind what the earlier
  * pulls of its participant decided, in the order in which they reached the storage; and a step, one unit that may
  * write, records the pulls that wait together. So a pull that waits costs the queue of units that write no unit
  * of its own, and a pull that answers empty, or whose judgement throws, costs it nothing at all. What is observable
  * of it on this store and not where a pull is one unit of work that excludes by a lock, all within what the port
  * says: a pull's answer can be a state older than the one in which its acknowledgement is written (a message
  * stored between the two is neither returned nor passed); a pull that a write of its participant overtook is
  * decided again in its step, its caller judged again, and fails `conflict-with-writer` there where more than a
  * page of messages lies above its cursor; and pulls whose step failed fail together.
  *
  * `admissions`: how many pulls the storage holds at once (its engine is built with the two others,
  * [[StoreAdmissions.over]]). `hook`: what a suite puts into the steps ([[StepHook]]).
  *
  * `clock` is the account adapter's (it stamps nothing here). */
private[clickhouse] final class ClickHouseChatStore(engine: ClickHouseEngine, shape: StoreShape, layout: StoreLayout, index: ClickHouseRetrieval,
    standing: Standing, clock: Clock, admissions: StoreAdmissions, hook: StepHook) extends ChatStore {
  /** The rule over the account rows of the unit of `view`, read when a judgement is asked and each time anew. */
  private def judged(view: ReadView): CallerStanding = captured => ClickHouseAccounts.reading(view, clock)(reads => standing.in(reads).of(captured))
  /** What this storage remembers of retention: a process's, empty at a start ([[ExpiryMemory]]). */
  private val expiry = new ExpiryMemory
  private val steps = new PullSteps(this, admissions.pulls, hook)
  /** The rows of the unit of work that may write whose work runs now. Units that may write run one at a time in a
    * process, each from its beginning to its end on the engine's one thread for them, so there is one at the most,
    * and only its own work asks: a step, which is handed its unit by whatever a suite put around the storage's
    * units ([[StepHook.unit]]) and needs of it what no port gives, the rows it read and a scope of it. */
  @volatile private var writing = Option.empty[ChatUnit]
  private[clickhouse] def running: ChatUnit = writing.getOrElse(throw new IllegalStateException("store invariant: a step outside a unit of work of its storage"))
  /** How many pulls have joined the queue and wait for a step. */
  def waiting: IO[Int] = steps.waiting
  /** How many pulls stand in the line of their participant, outside the queue: those whose answer is not read yet,
    * and those that have read it and wait for an earlier pull of their participant ([[PullSteps.lined]]). */
  def lined: IO[(Int, Int)] = steps.lined
  def transaction[A](work: ChatTransaction => A): IO[A] = IO.defer {
    // The unit's primitives, for what the storage takes from them once the unit has ended, well or not.
    val begun = new java.util.concurrent.atomic.AtomicReference(Option.empty[ClickHouseChatWrites])
    engine.write { view =>
      val unit = new ChatUnit(view, Some(view), shape, layout)
      val writes = new ClickHouseChatWrites(unit, view, shape, index, judged(view), expiry)
      begun.set(Some(writes))
      writing = Some(unit)
      try work(writes) finally writing = None
    }.attempt.flatMap { outcome =>
      IO(begun.get.foreach { writes =>
        outcome match {
          case Right(_) =>
            // Only what a unit that ended well deleted is remembered as deleted.
            writes.learned.foreach { case (room, (last, appends)) => expiry.deleted(room, last, appends) }
            writes.parted.foreach { case (room, (_, more)) => expiry.ended(room, more) }
          // A part that was more than a unit may change or last: the room's next part names less.
          case Left(failure) if ExpiryMemory.refusal(failure) => writes.parted.foreach { case (room, (named, _)) => expiry.refused(room, named) }
          case Left(_) => ()
        }
      }) *> IO.fromEither(outcome)
    }
  }
  /** One unit of work that only reads, with the rows it reads: for what a port's view does not give (a pull's
    * answer with the mark of its participant, [[PullSteps]]). */
  private[clickhouse] def reading[A](work: (ChatReads, ChatUnit) => A): IO[A] = engine.read { view =>
    val unit = new ChatUnit(view, None, shape, layout)
    work(new ClickHouseChatReads(unit, index, judged(view)), unit)
  }
  def read[A](work: ChatReads => A): IO[A] = reading((reads, _) => work(reads))
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = steps.pull(pull, judge)
}
