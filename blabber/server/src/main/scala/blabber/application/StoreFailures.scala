package blabber.application

import blabber.storage.TransferRefused
import cats.effect.IO
import cats.syntax.all.*
import izumi.functional.bio.{Error2, F}
import ponygirls.runtime.{CheckedIO, CheckedIOError}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** What the service knows of a unit of work that its store failed ([[blabber.storage.ChatStore]], "Failures of the
  * store"): its failure class or the specific retirement refusal. Other failures without a class say nothing of the
  * unit: its outcome is unknown. */
object StoreFailures {
  /** Nothing of the unit exists: the store is retired, or refused it for another writer or a bound. */
  def nothingExists(error: Throwable): Boolean = error == TransferRefused.RetiredWrite || StorageFailure.classOf(error).exists(_ != StorageFailureClass.OutcomeUnknown)
  /** The store refused the unit because another writer committed first: nothing of it exists, and made again from its
    * first read it can succeed. Not a fault of the store or of the service. */
  def refusedForWriter(error: Throwable): Boolean = StorageFailure.classOf(error).contains(StorageFailureClass.ConflictWithWriter)
  /** How often a unit of work that no client makes again (a live socket's report and its end, the live hints' reads,
    * a room's retention) is made again at once after the store refused it for another writer; then it is left to its
    * next occasion. */
  val Repeats = 3
  /** `unit`, made again at once while the store refuses it for another writer, at most [[Repeats]] times; the last
    * refusal is raised. Only for a unit that is the same when it is made twice. */
  def repeated[F[+_, +_]: Error2, E <: Throwable, A](unit: F[E, A]): F[E, A] = {
    def attempt(left: Int): F[E, A] = unit.catchAll(error => if (left > 0 && refusedForWriter(error)) attempt(left - 1) else F.fail(error))
    attempt(Repeats)
  }
  /** The projection at start still consumes the Cats store port directly. */
  def repeated[A](unit: IO[A]): IO[A] = {
    val checked = unit.map[Either[StorageFailure, A]](Right(_)).recover { case failed: StorageFailure => Left(failed) }
    repeated[CheckedIO, StorageFailure, A](checked)(using new CheckedIOError).rethrow
  }
  /** What a log line names of a failure: the store's code of a classified failure, otherwise the class of the error;
    * never its text. */
  def name(error: Throwable): String = error match {
    case TransferRefused.RetiredWrite => TransferRefused.RetiredWrite.code
    case _ => StorageFailure.code(error).getOrElse(error.getClass.getSimpleName)
  }
}
