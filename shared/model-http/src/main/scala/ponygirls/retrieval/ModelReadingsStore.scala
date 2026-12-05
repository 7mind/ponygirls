package ponygirls.retrieval

import cats.effect.IO
import ponygirls.storage.StorageFailure
import scala.concurrent.duration.FiniteDuration

/** The stored readings of the models for code that runs units of work of its own, as [[ManifestLedgerStore]] is for
  * the ledger: the writer loop ([[ModelReadingsWriter]]) and the reader of a history. A unit runs `work` once, as one
  * unit of work of the store, atomic and isolated; what it wrote is durable when the effect succeeds and absent when
  * `work` threw. The failures of the store itself are those [[RetrievalStore]] states. */
trait ModelReadingsStore {
  def unit[A](work: ModelReadings => A): IO[A]
  /** A unit of work that only reads: its view has no call that writes, it leaves nothing behind, and where the store
    * can run it so it waits for no unit that writes. `deadline`: how long the store lets a statement of the unit
    * last, where it has statements to bound (on PostgreSQL the transaction's statement timeout, which a store only
    * ever tightens); a unit that runs out of it fails by the store, as any failure of the store does, and nothing
    * of it is answered. A store whose reads are of its own memory has nothing to bound. */
  def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A]
  /** The fixed code, fit for a log, of an error of the kinds the store itself fails with, as
    * [[RetrievalStore.failureCode]]; None for an error of any other kind. Never a text of the failure. */
  def failureCode(error: Throwable): Option[String]
}
object ModelReadingsStore {
  /** The in-memory readings as a store: tests and local experiments only. Its units run one at a time, none fails
    * by the store itself, and none lasts: a read's deadline bounds nothing here. */
  def memory(readings: MemoryModelReadings): ModelReadingsStore = new ModelReadingsStore {
    def unit[A](work: ModelReadings => A): IO[A] = IO.blocking(readings.unit(work))
    def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = IO.blocking(readings.read(work))
    def failureCode(error: Throwable): Option[String] = StorageFailure.code(error)
  }
}
