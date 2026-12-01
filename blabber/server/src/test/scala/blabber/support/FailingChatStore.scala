package blabber.support

import blabber.storage.*
import cats.effect.IO
import java.time.{Duration, Instant}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The entry of a chat store that a case makes fail. */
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
}
object FailingChatStore {
  /** Each class of the stores' common vocabulary, as a store raises it. */
  val classified: Vector[StorageFailure] = StorageFailureClass.values.toVector.map(StorageFailure(_, None))
  def failure(failureClass: StorageFailureClass): StorageFailure = StorageFailure(failureClass, None)
  /** The classes after which nothing of the unit exists. */
  val nothingExists: Vector[StorageFailure] = classified.filter(_.failureClass != StorageFailureClass.OutcomeUnknown)
}

/** A chat store that deletes what retention names in parts, as a store may that bounds what one unit of work changes
  * ([[ChatTransaction.expire]]): one call of `expire` deletes what is older than a cutoff `step` further than the
  * call before it reached, never beyond the cutoff it was given, and answers `more` until it has reached that. The
  * first call for a room starts `parts` steps before its cutoff. `calls`: how many calls of `expire` it has answered.
  * Tests only. */
final class PartialExpiryStore(inner: ChatStore, step: Duration, parts: Int) extends ChatStore {
  private val reached = new AtomicReference(Map.empty[String, Instant])
  val calls = new AtomicInteger(0)
  def transaction[A](work: ChatTransaction => A): IO[A] = inner.transaction(transaction => work(new ForwardingTransaction(transaction) {
    override def expire(room: String, cutoff: Instant): ExpiredPart = {
      calls.incrementAndGet()
      val from = reached.get.getOrElse(room, cutoff.minus(step.multipliedBy(parts.toLong)))
      val until = if (from.plus(step).isBefore(cutoff)) from.plus(step) else cutoff
      val part = super.expire(room, until)
      // Kept only by a unit that takes effect: a case that fails the unit does not use this store.
      reached.updateAndGet(_.updated(room, until))
      part.copy(more = part.more || until.isBefore(cutoff))
    }
  }))
  def read[A](work: ChatReads => A): IO[A] = inner.read(work)
}
