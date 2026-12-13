package blabber.support

import blabber.domain.{Accept, Activity, AgentInfo, CallerStanding, Participant}
import blabber.storage.*
import cats.effect.{Deferred, IO, Ref, Resource}
import cats.effect.std.Semaphore
import cats.syntax.all.*
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.EmbeddingSpace

/** A chat store that runs a pull as a store does for which a unit of work that writes is dear, the ClickHouse adapter
  * to come ([[ChatStore.pull]]): it reads the answer in a unit of work of the inner store that only reads, one state,
  * the answer's ([[PullRule.atSnapshot]]); it keeps the acknowledgement the rule decided there; and it writes the
  * acknowledgements that wait in one unit of work of the inner store, a step, later; there each pull is recorded by
  * [[PullRule.Decided.written]], which lets its answer stand or decides it again. A pull returns when the step that
  * took its acknowledgement has ended. Steps run one at a time, and a step takes every acknowledgement that waits when
  * it starts, in the order in which they came; one that the inner store fails fails every pull it took, with the
  * store's failure. Everything else is the inner store's. The inner store's units that only read must answer every
  * call from one state, as the in-memory store's do. A case holds the steps back ([[hold]], [[release]]) so that pulls
  * wait where it wants them, sees how many wait ([[waiting]]) and how many acknowledgements each step took
  * ([[steps]]). Tests only.
  *
  * What a step tells the rule of a pull's participant between its answer and the step ([[PullRule.Since]]) is one of
  * two modes.
  *
  * '''Comparing''' ([[BatchingPullStore.over]]; the legs named `Batching…` but those named `BatchingByMark…`). The
  * store knows nothing ([[PullRule.Since.Unknown]]): the rule decides the pull again when its participant or the head
  * of its room is no longer what the answer's state had.
  *
  * '''By its own mark''' ([[BatchingPullStore.marking]]), as an adapter does that keeps with a participant's row a
  * count of the writes of it that are no acknowledgement. The store keeps such a count for each participant, raised
  * by every call of a unit of work it forwards that writes the participant otherwise than by an acknowledgement:
  * `insertParticipant`, `reattach` (also one that moves no value), `rejoin`, `leave`, and what an `absent` or an
  * `expire` changed or deleted, found by reading the room's participants before and after the call. A pull's mark is
  * the count of its participant; a step says [[PullRule.Since.OnlyAcknowledgements]] for a pull whose participant
  * still has the count of its mark, so that its answer stands although a message was stored meanwhile, and
  * [[PullRule.Since.Written]] otherwise. Two orders keep the mark sound, and no held case places anything where
  * they matter, inside the end of a unit of work or between a pull's mark and its read:
  *
  *  - The counts of a unit are applied as the last thing its work does, inside the inner store's unit and so under
  *    the in-memory store's lock: no step runs between a unit's end and its counts. A unit that the inner store
  *    fails after its work has counted for nothing, and the pulls of the participants it named are decided again
  *    without need. What holds this order is a race, the port's contract of a pull on this mode
  *    (`BatchingByMarkChatPullSuite`, a pull and an attach of its session at the same time): with the counts applied
  *    after the unit it failed in each of the seven runs made.
  *  - A pull's mark is taken before its answer is read: a write of the participant that falls between the two can
  *    only make the pull be decided again. Taken after the read, the mark would hold a write that the answer's state
  *    does not, and the answer would stand across it. No case holds this order: with the mark taken after the read
  *    every case passed in seven runs.
  *
  * What an `expire` deleted is counted although no case can tell: a participant that retention deletes has left
  * before, by a `leave` or an `absent` that was counted.
  *
  * In this mode the inner store must run its units of work one at a time, as the in-memory store does, and every
  * unit that writes a participant must come through this store: a write made on the inner store behind it is not
  * counted. */
final class BatchingPullStore[S <: ChatStore] private (val inner: S, counts: Option[AtomicReference[Map[Long, Long]]],
  queue: Ref[IO, Vector[BatchingPullStore.Waiting]], writer: Semaphore[IO], held: Ref[IO, Option[Deferred[IO, Unit]]], taken: Ref[IO, Vector[Int]]) extends ChatStore {
  import BatchingPullStore.{Marking, Waiting}

  def transaction[A](work: ChatTransaction => A): IO[A] = counts.fold(inner.transaction(work)) { marks =>
    inner.transaction { unit =>
      val marking = new Marking(unit)
      val result = work(marking)
      // The last thing the unit's work does, inside the inner store's unit: no step runs between its end and this.
      marks.updateAndGet(now => marking.written.foldLeft(now)((all, id) => all.updated(id, all.getOrElse(id, 0L) + 1)))
      result
    }
  }
  def read[A](work: ChatReads => A): IO[A] = inner.read(work)
  /** Not cancelable from its read to the end of its step, as a unit of work of PostgreSQL is not: what it decided is
    * written. */
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = IO.uncancelable { _ =>
    // The marks before the answer is read: what is written between this and the read makes the pull be decided again.
    IO(counts.map(_.get)).flatMap { before =>
      inner.read(PullRule.atSnapshot(_, pull, judge)).flatMap {
        case None => IO.pure(None)
        case Some(decided) => Deferred[IO, Either[Throwable, Option[Pending]]].flatMap { written =>
          queue.update(_ :+ Waiting(decided, judge, before.map(_.getOrElse(decided.found.id, 0L)), written)) *> step *> written.get.rethrow
        }
      }
    }
  }
  /** What this store knows, inside the unit of a step, of a waiting pull's participant since the pull's answer. */
  private def since(pull: Waiting): PullRule.Since = (counts, pull.mark) match {
    case (Some(marks), Some(mark)) => if (marks.get.getOrElse(pull.decided.found.id, 0L) == mark) PullRule.Since.OnlyAcknowledgements else PullRule.Since.Written
    case _ => PullRule.Since.Unknown
  }
  /** One step: what waits now, in one unit of work. A pull whose acknowledgement an earlier step took finds nothing. */
  private val step: IO[Unit] = writer.permit.surround {
    held.get.flatMap(_.traverse_(_.get)) *> queue.getAndSet(Vector.empty).flatMap { waiting =>
      // The counts are read inside the unit: every unit of work that ended before it has applied its own.
      IO.whenA(waiting.nonEmpty)(inner.transaction(unit => waiting.map(pull => pull.decided.written(unit, pull.judge, since(pull)))).attempt.flatMap {
        case Right(outcomes) => taken.update(_ :+ waiting.size) *> waiting.zip(outcomes).traverse_((pull, outcome) => pull.written.complete(outcome))
        case Left(error) => waiting.traverse_(_.written.complete(Left(error)))
      })
    }
  }

  /** From now on no step starts: pulls read their answers and wait. */
  def hold: IO[Unit] = Deferred[IO, Unit].flatMap(gate => held.set(Some(gate)))
  /** The steps go on: the first takes everything that waits. */
  def release: IO[Unit] = held.getAndSet(None).flatMap(_.traverse_(_.complete(())))
  /** How many pulls have read their answer and wait for a step to take their acknowledgement. */
  def waiting: IO[Int] = queue.get.map(_.size)
  /** How many acknowledgements each step that the inner store ran to its end took, in the order of the steps. */
  def steps: IO[Vector[Int]] = taken.get
}
object BatchingPullStore {
  /** `mark`: in the mode that marks, the count of the pull's participant as it was before the answer was read. */
  private final case class Waiting(decided: PullRule.Decided, judge: CallerStanding => Unit, mark: Option[Long], written: Deferred[IO, Either[Throwable, Option[Pending]]])
  /** The view of a unit of work that notes which participants the unit writes otherwise than by an acknowledgement. */
  private final class Marking(unit: ChatTransaction) extends ForwardingTransaction(unit) {
    var written: Vector[Long] = Vector.empty
    /** A call that may change or delete participants of `room`: those that are no longer as they were before it. */
    private def around[A](room: String)(call: => A): A = {
      val before = super.participants(room)
      val result = call
      val after = super.participants(room).map(participant => participant.id -> participant).toMap
      written = written ++ before.filterNot(participant => after.get(participant.id).contains(participant)).map(_.id)
      result
    }
    override def insertParticipant(participant: NewParticipant): Participant = { val created = super.insertParticipant(participant); written = written :+ created.id; created }
    override def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant = {
      val attached = super.reattach(id, nick, agent, about, accept, activity, seenAt); written = written :+ id; attached
    }
    override def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant = { val joined = super.rejoin(id, displayName, about, at); written = written :+ id; joined }
    override def leave(id: Long, at: Instant): Unit = { super.leave(id, at); written = written :+ id }
    override def absent(room: String, seenBefore: Instant, at: Instant): Int = around(room)(super.absent(room, seenBefore, at))
    override def expire(room: String, cutoff: Instant): ExpiredPart = around(room)(super.expire(room, cutoff))
  }
  private def create[S <: ChatStore](inner: S, counts: Option[AtomicReference[Map[Long, Long]]]): BatchingPullStore[S] = {
    import cats.effect.unsafe.implicits.global
    new BatchingPullStore(inner, counts, Ref.unsafe(Vector.empty), Semaphore[IO](1).unsafeRunSync(), Ref.unsafe(None), Ref.unsafe(Vector.empty))
  }
  /** The store that knows nothing of what is written between a pull's answer and its step: the rule compares. */
  def over[S <: ChatStore](inner: S): BatchingPullStore[S] = create(inner, None)
  /** The store that says from a mark of its own whether anything but acknowledgements wrote a pull's participant. */
  def marking[S <: ChatStore](inner: S): BatchingPullStore[S] = create(inner, Some(new AtomicReference(Map.empty[Long, Long])))
}

/** The in-memory store behind [[BatchingPullStore]]: what the port lets a store do for a pull and neither the
  * in-memory store nor PostgreSQL does. The suites that run on it show that the callers of a pull rely on nothing
  * beyond what [[ChatStore.pull]] says. */
object BatchingAdapter extends StoreAdapter {
  val label = "batching"
  def store(indexing: IndexingPolicy): Resource[IO, ChatStore] = batching(indexing).widen
  def searchRestart(from: IndexingPolicy, to: IndexingPolicy, space: EmbeddingSpace): Resource[IO, (BlabberStorage, IO[BlabberStorage])] =
    MemoryAdapter.searchRestart(from, to, space)
  def batching(indexing: IndexingPolicy): Resource[IO, BatchingPullStore[ChatStore]] = MemoryAdapter.store(indexing).map(BatchingPullStore.over)
  /** The test store under the store that writes later: a failure it is armed with meets a step. */
  override def around[S <: ChatStore](inside: ChatStore => S): Resource[IO, (ChatStore, S)] =
    MemoryAdapter.store.map { plain => val made = inside(plain); (BatchingPullStore.over(made), made) }
}

/** The same store in its second mode ([[BatchingPullStore.marking]]): a pull's answer stands beside what is stored
  * between it and its step, and is decided again only where the store's mark says that its participant was written
  * otherwise than by an acknowledgement. */
object BatchingByMarkAdapter extends StoreAdapter {
  val label = "batching by mark"
  def store(indexing: IndexingPolicy): Resource[IO, ChatStore] = batching(indexing).widen
  def searchRestart(from: IndexingPolicy, to: IndexingPolicy, space: EmbeddingSpace): Resource[IO, (BlabberStorage, IO[BlabberStorage])] =
    MemoryAdapter.searchRestart(from, to, space)
  def batching(indexing: IndexingPolicy): Resource[IO, BatchingPullStore[ChatStore]] = MemoryAdapter.store(indexing).map(BatchingPullStore.marking)
  override def around[S <: ChatStore](inside: ChatStore => S): Resource[IO, (ChatStore, S)] =
    MemoryAdapter.store.map { plain => val made = inside(plain); (BatchingPullStore.marking(made), made) }
}
