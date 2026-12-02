package chronicle

import cats.effect.IO
import scala.concurrent.duration.*

/** What a caller of the storage ports does with a unit of work that its store refused because another writer committed
  * first ([[StorageFailureClass.ConflictWithWriter]]). Nothing of such a unit exists and nothing else has to change for
  * it to succeed, so the caller makes the whole unit again, from its first read: at once (after `pause`, which keeps a
  * store that goes on refusing from occupying a processor) and a bounded number of times (`limit`), after which the
  * refusal is the unit's failure and is handled as the failure of a store that cannot take the unit now. A unit is
  * refused so only when another process committed between its first read and its commit; that many refusals in a row
  * say that the other writer does not stop. No other failure of a store is made again here: after an unknown outcome
  * the unit may exist, and a unit too long or too large fails again as it is. PostgreSQL never refuses a unit so: on
  * it every unit runs once, as before. */
object StoreUnits {
  /** A refused unit is made again after `pause`, at most `limit` times. */
  final case class Repeats(pause: FiniteDuration,limit: Int) {
    require(pause>=Duration.Zero && limit>=0,"a refused unit is made again a bounded number of times")
  }
  object Repeats {
    /** After 50 ms, at most 20 times: a second of waiting for one unit beside what its tries take, the bound of the
      * services' shared indexing worker for a unit of its own (ponygirls.retrieval.IndexingWorker.Repeats). */
    val production: Repeats = Repeats(50.millis,20)
  }
  /** Whether `error` is the store's refusal of a unit for another writer. */
  def refused(error: Throwable): Boolean = StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter)
  /** `unit`, made again while the store refuses it for another writer, at most `repeats.limit` times; `repeating(n)`
    * runs before the n-th repeat. It ends with the unit's result, with the unit's first other failure, or with the
    * refusal that followed the last repeat. `unit` is the whole unit from its first read: what it read before a
    * refusal is read again. */
  def unrefused[A](repeats: Repeats,repeating: Int => IO[Unit])(unit: IO[A]): IO[A] = {
    def made(repeated: Int): IO[A] = unit.recoverWith {
      case error if repeated<repeats.limit && refused(error) => repeating(repeated+1) *> IO.sleep(repeats.pause) *> made(repeated+1)
    }
    made(0)
  }
  def unrefused[A](repeats: Repeats)(unit: IO[A]): IO[A] = unrefused(repeats,_ => IO.unit)(unit)
}
