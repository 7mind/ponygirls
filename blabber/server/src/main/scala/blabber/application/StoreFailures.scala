package blabber.application

import cats.effect.IO
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** What the service knows of a unit of work that its store failed ([[blabber.storage.ChatStore]], "Failures of the
  * store"): the class of the failure and nothing else. A failure without a class (every failure of the PostgreSQL
  * store) says nothing of the unit: its outcome is unknown. */
object StoreFailures {
  /** Nothing of the unit exists: the store refused it for another writer, or as too long or too large. */
  def nothingExists(error: Throwable): Boolean = StorageFailure.classOf(error).exists(_ != StorageFailureClass.OutcomeUnknown)
  /** The store refused the unit because another writer committed first: nothing of it exists, and made again from its
    * first read it can succeed. Not a fault of the store or of the service. */
  def refusedForWriter(error: Throwable): Boolean = StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter)
  /** How often a unit of work that no client makes again (a live socket's report and its end, the live hints' reads,
    * a room's retention) is made again at once after the store refused it for another writer; then it is left to its
    * next occasion. */
  val Repeats = 3
  /** `unit`, made again at once while the store refuses it for another writer, at most [[Repeats]] times; the last
    * refusal is raised. Only for a unit that is the same when it is made twice. */
  def repeated[A](unit: IO[A]): IO[A] = {
    def attempt(left: Int): IO[A] = unit.handleErrorWith(error => if (left > 0 && refusedForWriter(error)) attempt(left - 1) else IO.raiseError(error))
    attempt(Repeats)
  }
  /** What a log line names of a failure: the store's code of a classified failure, otherwise the class of the error;
    * never its text. */
  def name(error: Throwable): String = StorageFailure.code(error).getOrElse(error.getClass.getSimpleName)
}
