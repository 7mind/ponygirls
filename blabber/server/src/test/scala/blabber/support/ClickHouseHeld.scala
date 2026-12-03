package blabber.support

import blabber.domain.CallerStanding
import blabber.http.Routes
import blabber.storage.*
import blabber.storage.clickhouse.{ClickHouseBlabberStorage, StepHook, StoreAdmissions}
import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.ClickHouseEngine

/** A suite's hand on the steps in which one ClickHouse storage writes the acknowledgements of its pulls: the hook the
  * storage is built with (`blabber.storage.clickhouse.StepHook`).
  *
  * '''Held''' ([[hold]], [[release]]): while a case holds the steps, the unit of work of a step does not begin. The
  * step waits here, before its unit arrives in the engine's queue of units that may write, so nothing of the engine
  * is held: pulls read their answers and wait, and every other unit of work runs and takes effect. Let go, the step's
  * unit runs and takes everything that waits, as far as a step reaches.
  *
  * '''A store under the steps''' ([[over]]): the unit of a step is then a unit of work of that store, so that a
  * failure a case arms there is the failure of the step ([[FailingChatStore]]).
  *
  * [[steps]]: how many pulls each step whose unit ended well took, in the order of the steps. Tests only. */
final class HeldSteps extends StepHook {
  private val gate = Ref.unsafe[IO, Option[Deferred[IO, Unit]]](None)
  private val sizes = Ref.unsafe[IO, Vector[Int]](Vector.empty)
  private val under = new AtomicReference(Option.empty[ChatStore])
  private val storage = new AtomicReference(Option.empty[ClickHouseBlabberStorage])
  /** What the hook throws, once, where it is next asked for the unit of a step or told what a step took: thrown by
    * the call itself, before any effect of it is made. */
  private val thrown = new AtomicReference((Option.empty[Throwable], Option.empty[Throwable]))
  def unit[A](transaction: (ChatTransaction => A) => IO[A])(work: ChatTransaction => A): IO[A] = {
    thrown.getAndUpdate(armed => (None, armed._2))._1.foreach(error => throw error)
    gate.get.flatMap(_.traverse_(_.get)) *> IO.defer(under.get.fold(transaction(work))(_.transaction(work)))
  }
  def taken(pulls: Int): IO[Unit] = {
    thrown.getAndUpdate(armed => (armed._1, None))._2.foreach(error => throw error)
    sizes.update(_ :+ pulls)
  }
  /** The next call for the unit of a step throws `error`, in the call and not in its effect. */
  def throwAtUnit(error: Throwable): IO[Unit] = IO(thrown.updateAndGet(armed => (Some(error), armed._2))).void
  /** The next call that tells what a step took throws `error`, in the call and not in its effect. */
  def throwAtTaken(error: Throwable): IO[Unit] = IO(thrown.updateAndGet(armed => (armed._1, Some(error)))).void
  /** From now on no step begins: pulls read their answers and wait. */
  def hold: IO[Unit] = Deferred[IO, Unit].flatMap(held => gate.set(Some(held)))
  /** The steps go on: the first takes everything that waits. */
  def release: IO[Unit] = gate.getAndSet(None).flatMap(_.traverse_(_.complete(())))
  def steps: IO[Vector[Int]] = sizes.get
  /** The unit of every step is from now on a unit of work of `store`, which is one over the storage's own. */
  def over(store: ChatStore): Unit = under.set(Some(store))
  /** The storage these steps are of. */
  def of(built: ClickHouseBlabberStorage): Unit = storage.set(Some(built))
  /** How many pulls of the storage have read their answer and wait for a step. */
  def waiting: IO[Int] = IO.defer(storage.get.fold(IO.raiseError[Int](new IllegalStateException("test wiring: the steps of no storage")))(_.pullsWaiting))
  /** The storage's chat store `chat` with these steps in a case's hand, and under the steps and under every unit of
    * work that the case's service makes what `inside` puts over `chat`: the service's units and the steps' units
    * are units of that store, as they are on the legs of the test store ([[BatchingPullStore]] over such a store). A
    * pull's answer is read by the storage itself, outside that store. */
  def held[S <: ChatStore](chat: ChatStore, inside: ChatStore => S): HeldStore[S] = {
    val made = inside(chat)
    over(made)
    val top = new ChatStore {
      def transaction[A](work: ChatTransaction => A): IO[A] = made.transaction(work)
      def read[A](work: ChatReads => A): IO[A] = made.read(work)
      def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = chat.pull(pull, judge)
    }
    new HeldStore(top, made, hold, release, waiting, steps)
  }
  /** The storage's chat store `chat` with these steps in a case's hand, and nothing under them. */
  def held(chat: ChatStore): HeldStore[ChatStore] = new HeldStore(chat, chat, hold, release, waiting, steps)
}

/** Blabber's storage on ClickHouse with its steps in a case's hand ([[HeldSteps]]): the leg of the held cases of a
  * pull on the adapter, where a step goes by the storage's own mark of a pull's participant. A case gets a database
  * and an engine of its own, as on [[ClickHouseAdapter]]. */
object ClickHouseHeld extends HeldLeg with HeldRoutes {
  val marked = true
  /** A storage of a test without an account system over `engine`, laid out, and its steps. */
  def built(engine: ClickHouseEngine, indexing: IndexingPolicy = IndexingPolicy.defaults,
    admissions: StoreAdmissions = ClickHouseAdapter.Admissions): IO[(ClickHouseBlabberStorage, HeldSteps)] = {
    val steps = new HeldSteps
    val storage = ClickHouseAdapter.storage(engine, NoAccounts, indexing, admissions = admissions, hook = steps)
    steps.of(storage)
    storage.migrate.as((storage, steps))
  }
  private def one: Resource[IO, (ClickHouseBlabberStorage, HeldSteps)] = ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).evalMap(built(_))
  def store: Resource[IO, HeldStore[ChatStore]] = one.map((storage, steps) => steps.held(storage.chat))
  def failing: Resource[IO, (HeldStore[ChatStore], FailingChatStore)] = one.map { (storage, steps) =>
    val held = steps.held(storage.chat, new FailingChatStore(_))
    (held, held.inner)
  }
  /** The routes over the storage composition on an owned database, the store that fails under its steps. */
  def routes: Resource[IO, (Routes, HeldStore[FailingChatStore])] = ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).flatMap { engine =>
    val steps = new HeldSteps
    Routes.over(Fixtures.limits, chat => steps.held(chat, new FailingChatStore(_)), Fixtures.live, ClickHouseAdapter.backend(engine, steps), told = true, SearchSetup.lexical, None)
  }
}
