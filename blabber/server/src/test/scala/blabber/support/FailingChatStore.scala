package blabber.support

import blabber.domain.CallerStanding
import blabber.storage.*
import cats.effect.IO
import java.time.Instant
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The entry of a chat store that a case makes fail: the units of work that may write, a pull among them
  * (`Transaction`), or those that only read (`Read`). */
enum StoreEntry { case Transaction, Read }
/** Where a failure of the store falls. */
enum FailurePoint {
  /** The store refuses the unit of work: `work` runs to its end, the unit then fails inside the store, and nothing of
    * it exists. */
  case Refused
  /** The store runs the unit, it takes effect, and the store then fails: all of it exists, and the caller is not told. */
  case AfterCommit
}

/** A chat store that fails by itself where a case says: every unit of work is the inner store's, except that the next
  * units of the armed entry fail, one for each time armed. A failure after which nothing of the unit exists (another
  * writer, a unit too long or too large) cannot follow its commit. `units`: how many units of work of each entry the
  * service has asked for, the failed ones included. Tests only. */
final class FailingChatStore(inner: ChatStore) extends ChatStore {
  private val armed = new AtomicReference(Vector.empty[(StoreEntry, Throwable, FailurePoint)])
  private val asked = Map(StoreEntry.Transaction -> new AtomicInteger(0), StoreEntry.Read -> new AtomicInteger(0))
  def failNext(entry: StoreEntry, failure: Throwable, point: FailurePoint, times: Int = 1): IO[Unit] = IO {
    val nothingExists = StorageFailure.classOf(failure).exists(_ != StorageFailureClass.OutcomeUnknown)
    require(point == FailurePoint.Refused || !nothingExists, "a failure after which nothing of the unit exists cannot follow its commit")
    armed.updateAndGet(_ ++ Vector.fill(times)((entry, failure, point)))
    ()
  }
  /** How many failures are still armed. */
  def pending: IO[Int] = IO(armed.get.size)
  def units(entry: StoreEntry): IO[Int] = IO(asked(entry).get)
  private def take(entry: StoreEntry): Option[(Throwable, FailurePoint)] = {
    asked(entry).incrementAndGet()
    var taken = Option.empty[(Throwable, FailurePoint)]
    armed.updateAndGet { plans =>
      val at = plans.indexWhere(_._1 == entry)
      if (at < 0) { taken = None; plans } else { taken = Some((plans(at)._2, plans(at)._3)); plans.patch(at, Nil, 1) }
    }
    taken
  }
  private def unit[V, A](entry: StoreEntry, run: (V => A) => IO[A])(work: V => A): IO[A] = IO.defer(take(entry) match {
    case Some((failure, FailurePoint.Refused)) => run { view => work(view); throw failure }
    case Some((failure, FailurePoint.AfterCommit)) => run(work) *> IO.raiseError(failure)
    case None => run(work)
  })
  def transaction[A](work: ChatTransaction => A): IO[A] = unit(StoreEntry.Transaction, inner.transaction[A])(work)
  def read[A](work: ChatReads => A): IO[A] = unit(StoreEntry.Read, inner.read[A])(work)
  /** A pull is armed and counted with the units that may write. Refused, its rule runs to its end in a unit of work of
    * the inner store that then fails, so that nothing of it exists; failed after its commit, it is the inner store's
    * pull, recorded, and the caller is not told. */
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = IO.defer(take(StoreEntry.Transaction) match {
    case Some((failure, FailurePoint.Refused)) => PullRule.asUnit(work => inner.transaction { view => work(view); throw failure })(pull, judge)
    case Some((failure, FailurePoint.AfterCommit)) => inner.pull(pull, judge) *> IO.raiseError(failure)
    case None => inner.pull(pull, judge)
  })
}
object FailingChatStore {
  /** Each class of the stores' common vocabulary, as a store raises it. */
  val classified: Vector[StorageFailure] = StorageFailureClass.values.toVector.map(StorageFailure(_, None))
  def failure(failureClass: StorageFailureClass): StorageFailure = StorageFailure(failureClass, None)
  /** The classes after which nothing of the unit exists. */
  val nothingExists: Vector[StorageFailure] = classified.filter(_.failureClass != StorageFailureClass.OutcomeUnknown)
}

/** A chat store that deletes what retention names one row a call, as a store may that bounds what one unit of work
  * changes ([[ChatTransaction.expire]]): a call deletes the row that is due first, a message by the time it was created
  * or a participant by the time it left (rows of one instant go together), and answers `more` exactly while something
  * the call names is left. So an answer with `more` has deleted something, as the port requires. `calls`: how many
  * calls of `expire` it has answered. It reads at most [[RowByRowExpiryStore.Rows]] messages of a room. Tests only. */
final class RowByRowExpiryStore(inner: ChatStore) extends ChatStore {
  val calls = new AtomicInteger(0)
  def transaction[A](work: ChatTransaction => A): IO[A] = inner.transaction(transaction => work(new ForwardingTransaction(transaction) {
    override def expire(room: String, cutoff: Instant): ExpiredPart = {
      calls.incrementAndGet()
      val messages = super.history(room, RowByRowExpiryStore.Everything, HistoryPage.After(0), RowByRowExpiryStore.Rows).fold(Vector.empty[Instant])(_.messages.map(_.createdAt))
      val due = (messages ++ super.participants(room).flatMap(_.leftAt)).filter(_.isBefore(cutoff)).sorted
      due.headOption.fold(super.expire(room, cutoff)) { first =>
        // Everything of the first instant, and nothing later: the store's own cutoff is exclusive.
        val until = if (first.plusMillis(1).isBefore(cutoff)) first.plusMillis(1) else cutoff
        val part = super.expire(room, until)
        part.copy(more = part.more || due.exists(at => !at.isBefore(until)))
      }
    }
  }))
  def read[A](work: ChatReads => A): IO[A] = inner.read(work)
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = inner.pull(pull, judge)
}
object RowByRowExpiryStore {
  /** How many messages of a room one call looks at: more than a case stores. */
  val Rows = 1000
  private val Everything = blabber.domain.Reader("retention", anyRoom = true, othersDirect = true)
}
