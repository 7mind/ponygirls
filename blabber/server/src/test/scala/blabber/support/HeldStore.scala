package blabber.support

import blabber.domain.CallerStanding
import blabber.http.{Backend, Routes}
import blabber.storage.*
import cats.effect.{IO, Resource}
import ponygirls.auth.IndexingPolicy

/** A chat store that writes the acknowledgements of pulls later, in steps, as a held case has it in its hand: its
  * units of work and its pulls, the steps held back and let go ([[hold]], [[release]]), and what a case sees of them:
  * how many pulls have read their answer and wait for a step ([[waiting]]), and how many pulls each step that ran to
  * its end took, in the order of the steps ([[steps]]). The members have the test store's names and meanings
  * ([[BatchingPullStore]]): a case that was written for it runs on whatever is behind this. `inner`: what the case
  * has under the steps, a store that fails where the case says, or the store itself. Tests only. */
final class HeldStore[+S <: ChatStore](store: ChatStore, val inner: S, val hold: IO[Unit], val release: IO[Unit], val waiting: IO[Int], val steps: IO[Vector[Int]])
    extends ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A] = store.transaction(work)
  def read[A](work: ChatReads => A): IO[A] = store.read(work)
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = store.pull(pull, judge)
}
object HeldStore {
  /** The test store, as it is. */
  def of[S <: ChatStore](batching: BatchingPullStore[S]): HeldStore[S] =
    new HeldStore(batching, batching.inner, batching.hold, batching.release, batching.waiting, batching.steps)
}

/** Where the held cases of a pull get their store (`blabber.storage.BatchingPullCases`). */
trait HeldLeg {
  /** Whether a step goes by the store's own mark of a pull's participant, or compares
    * ([[blabber.storage.PullRule.Since]]). */
  def marked: Boolean
  /** A store of a case, its steps in the case's hand. */
  def store: Resource[IO, HeldStore[ChatStore]]
  /** A store of a case over a store that fails where the case says, which is under the steps: a failure it is armed
    * with for a unit of work that may write meets a step. The held store, and the failing one. */
  def failing: Resource[IO, (HeldStore[ChatStore], FailingChatStore)]
}
/** The test store over the in-memory store, in one of its two modes ([[BatchingPullStore]]). */
final class BatchingHeld(val marked: Boolean) extends HeldLeg {
  def store: Resource[IO, HeldStore[ChatStore]] =
    (if (marked) BatchingByMarkAdapter.batching(IndexingPolicy.defaults) else BatchingAdapter.batching(IndexingPolicy.defaults)).map(HeldStore.of)
  def failing: Resource[IO, (HeldStore[ChatStore], FailingChatStore)] = MemoryAdapter.store.map { memory =>
    val failing = new FailingChatStore(memory)
    val store = if (marked) BatchingPullStore.marking(failing) else BatchingPullStore.over(failing)
    (HeldStore.of(store), failing)
  }
}

/** Where the held case of the routes gets its routes (`blabber.http.BatchingRoutesCases`): the routes over a store
  * that writes the acknowledgements of pulls later, in steps, and under its steps a store that fails where the case
  * says. */
trait HeldRoutes {
  def routes: Resource[IO, (Routes, HeldStore[FailingChatStore])]
}
/** The test store, comparing, over the store that fails over the in-memory composition. */
object BatchingHeldRoutes extends HeldRoutes {
  def routes: Resource[IO, (Routes, HeldStore[FailingChatStore])] =
    Routes.over(Fixtures.limits, chat => BatchingPullStore.over(new FailingChatStore(chat)), Fixtures.live, Backend.memory, told = true,
      SearchSetup.lexical, None).map((routes, store) => (routes, HeldStore.of(store)))
}
