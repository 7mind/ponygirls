package blabber.storage.clickhouse

import blabber.auth.Standing
import blabber.domain.CallerStanding
import blabber.storage.{ChatReads, ChatStore, ChatTransaction, Pending, PullRule, SessionPull}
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
  * '''A pull is one unit that may write''' ([[PullRule.asUnit]]), which the port allows: its participant, the
  * judgement, the head, the acknowledgement and the messages are of the unit's one state, the acknowledgement is
  * recorded when the unit's block is, and a pull that answers empty, or whose judgement throws, puts nothing and
  * takes no slot of the log. Every pull waits in the writers' queue with the posts; the pull that reads at a
  * snapshot and writes its acknowledgement with others' is a later slice (the design's S2-B2).
  *
  * `clock` is the account adapter's (it stamps nothing here). */
private[clickhouse] final class ClickHouseChatStore(engine: ClickHouseEngine, shape: StoreShape, layout: StoreLayout, index: ClickHouseRetrieval,
    standing: Standing, clock: Clock) extends ChatStore {
  /** The rule over the account rows of the unit of `view`, read when a judgement is asked and each time anew. */
  private def judged(view: ReadView): CallerStanding = captured => ClickHouseAccounts.reading(view, clock)(reads => standing.in(reads).of(captured))
  /** What this storage remembers of retention: a process's, empty at a start ([[ExpiryMemory]]). */
  private val expiry = new ExpiryMemory
  def transaction[A](work: ChatTransaction => A): IO[A] = IO.defer {
    // The unit's primitives, for what the storage takes from them once the unit has ended, well or not.
    val begun = new java.util.concurrent.atomic.AtomicReference(Option.empty[ClickHouseChatWrites])
    engine.write { view =>
      val writes = new ClickHouseChatWrites(new ChatUnit(view, Some(view), shape, layout), view, shape, index, judged(view), expiry)
      begun.set(Some(writes))
      work(writes)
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
  def read[A](work: ChatReads => A): IO[A] =
    engine.read(view => work(new ClickHouseChatReads(new ChatUnit(view, None, shape, layout), index, judged(view))))
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
}
