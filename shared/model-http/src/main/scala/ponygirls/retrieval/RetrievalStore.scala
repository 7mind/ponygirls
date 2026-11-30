package ponygirls.retrieval

import cats.effect.IO

/** An index for code that runs units of work of its own, as the indexing worker does around its calls of the embedding
  * endpoint. A service that writes the index together with its own data does not use this: its storage adapter puts
  * the index's [[RetrievalUnit]] into the service's own units of work. */
trait RetrievalStore {
  def namespace: String
  /** Whether the index is bound to the indexing preferences of the accounts that own sources. */
  def controlsIndexing: Boolean
  /** Runs `work` once, as one unit of work of the index, atomic and isolated as [[RetrievalUnit]] states: what it wrote
    * is durable when the effect succeeds and absent when it fails, whether `work` threw or the store could not run or
    * finish the unit. `work` is synchronous; a unit that has begun is not interrupted by cancellation. */
  def unit[A](work: RetrievalUnit => A): IO[A]
  /** The fixed code, fit for a log, of an error of the kinds the store itself fails with (a unit of work it could not
    * run or finish); None for an error of any other kind. Never a text of the failure. */
  def failureCode(error: Throwable): Option[String]
}
object RetrievalStore {
  /** The in-memory index as a store: tests and local experiments only. */
  def memory(index: MemoryRetrieval): RetrievalStore = new RetrievalStore {
    def namespace: String = index.namespace
    def controlsIndexing: Boolean = index.controlsIndexing
    def unit[A](work: RetrievalUnit => A): IO[A] = IO.blocking(index.unit(work))
    def failureCode(error: Throwable): Option[String] = None
  }
}
