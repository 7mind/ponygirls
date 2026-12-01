package blabber.support

import blabber.domain.CallerStanding
import blabber.storage.*
import cats.effect.{Deferred, IO, Ref, Resource}
import cats.effect.std.Semaphore
import cats.syntax.all.*
import ponygirls.auth.IndexingPolicy

/** A chat store that runs a pull as a store does for which a unit of work that writes is dear, the ClickHouse adapter
  * to come ([[ChatStore.pull]]): it reads the answer in a unit of work of the inner store that only reads, one state,
  * the answer's ([[PullRule.atSnapshot]]); it keeps the acknowledgement the rule decided there; and it writes the
  * acknowledgements that wait in one unit of work of the inner store, a step, later; there each pull is recorded by
  * [[PullRule.Decided.written]], which decides it again when its participant or the head of its room is no longer
  * what the answer's state had. A pull returns when the step that took its acknowledgement has ended. Steps run one at a time, and a step takes every acknowledgement that waits when
  * it starts, in the order in which they came; one that the inner store fails fails every pull it took, with the
  * store's failure. Everything else is the inner store's. The inner store's units that only read must answer every
  * call from one state, as the in-memory store's do. A case holds the steps back ([[hold]], [[release]]) so that pulls
  * wait where it wants them, sees how many wait ([[waiting]]) and how many acknowledgements each step took
  * ([[steps]]). Tests only. */
final class BatchingPullStore[S <: ChatStore] private (val inner: S, queue: Ref[IO, Vector[BatchingPullStore.Waiting]], writer: Semaphore[IO],
  held: Ref[IO, Option[Deferred[IO, Unit]]], taken: Ref[IO, Vector[Int]]) extends ChatStore {
  import BatchingPullStore.Waiting

  def transaction[A](work: ChatTransaction => A): IO[A] = inner.transaction(work)
  def read[A](work: ChatReads => A): IO[A] = inner.read(work)
  /** Not cancelable from its read to the end of its step, as a unit of work of PostgreSQL is not: what it decided is
    * written. */
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = IO.uncancelable { _ =>
    inner.read(PullRule.atSnapshot(_, pull, judge)).flatMap {
      case None => IO.pure(None)
      case Some(decided) => Deferred[IO, Either[Throwable, Option[Pending]]].flatMap { written =>
        queue.update(_ :+ Waiting(decided, judge, written)) *> step *> written.get.rethrow
      }
    }
  }
  /** One step: what waits now, in one unit of work. A pull whose acknowledgement an earlier step took finds nothing. */
  private val step: IO[Unit] = writer.permit.surround {
    held.get.flatMap(_.traverse_(_.get)) *> queue.getAndSet(Vector.empty).flatMap { waiting =>
      IO.whenA(waiting.nonEmpty)(inner.transaction(unit => waiting.map(pull => pull.decided.written(unit, pull.judge))).attempt.flatMap {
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
  private final case class Waiting(decided: PullRule.Decided, judge: CallerStanding => Unit, written: Deferred[IO, Either[Throwable, Option[Pending]]])
  def over[S <: ChatStore](inner: S): BatchingPullStore[S] = {
    import cats.effect.unsafe.implicits.global
    new BatchingPullStore(inner, Ref.unsafe(Vector.empty), Semaphore[IO](1).unsafeRunSync(), Ref.unsafe(None), Ref.unsafe(Vector.empty))
  }
}

/** The in-memory store behind [[BatchingPullStore]]: what the port lets a store do for a pull and neither the
  * in-memory store nor PostgreSQL does. The suites that run on it show that the callers of a pull rely on nothing
  * beyond what [[ChatStore.pull]] says. */
object BatchingAdapter extends StoreAdapter {
  val label = "batching"
  def store(indexing: IndexingPolicy): Resource[IO, ChatStore] = batching(indexing).widen
  def batching(indexing: IndexingPolicy): Resource[IO, BatchingPullStore[ChatStore]] = MemoryAdapter.store(indexing).map(BatchingPullStore.over)
  /** The test store under the store that writes later: a failure it is armed with meets a step. */
  override def around[S <: ChatStore](inside: ChatStore => S): Resource[IO, (ChatStore, S)] =
    MemoryAdapter.store.map { plain => val made = inside(plain); (BatchingPullStore.over(made), made) }
}
