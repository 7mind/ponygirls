package ponygirls.retrieval

import cats.effect.IO
import ponygirls.storage.StorageFailure
import java.time.Instant

/** An index for code that runs units of work of its own, as the indexing worker does around its calls of the embedding
  * endpoint. A service that writes the index together with its own data does not use this: its storage adapter puts
  * the index's [[RetrievalUnit]] into the service's own units of work.
  *
  * '''Failures of the store.''' A unit of work fails with what `work` threw (a refusal of the index among it): such a
  * unit never commits, and nothing of it exists. Every other failure is the store's own. A store may bound how long one
  * unit lasts and how much it changes (`unit-too-long`, `unit-too-large`) and may fail a unit because another writer
  * committed first (`conflict-with-writer`, after which the unit may be run again): nothing of such a unit exists. Any
  * other failure of the store leaves the outcome unknown: the whole unit, or nothing, and a store that knows it could
  * not learn the outcome says `outcome-unknown`. The four codes are those of [[ponygirls.storage.StorageFailureClass]]. */
trait RetrievalStore {
  def namespace: String
  /** Whether the index is bound to the indexing preferences of the accounts that own sources. */
  def controlsIndexing: Boolean
  /** Runs `work` once, as one unit of work of the index, atomic and isolated as [[RetrievalUnit]] states: what it wrote
    * is durable when the effect succeeds and absent when `work` threw; after a failure of the store itself it is as
    * this trait states above. `work` is synchronous; a unit that has begun is not interrupted by cancellation. */
  def unit[A](work: RetrievalUnit => A): IO[A]
  /** Runs `work` once, as one unit of work that only reads: its view has no call that writes. It reads what units of
    * work that ended wrote and nothing of any other unit, each call from one state of the index as [[RetrievalReads]]
    * states. A store may answer every call of the unit from the same state and need not: where it does not, a later
    * call can see a unit that ended after an earlier call. Where the store can run it so, it does not wait for units
    * that write, nor they for it. It leaves nothing behind, so after any failure it may be run again. `work` is
    * synchronous; a unit that has begun is not interrupted by cancellation. */
  def read[A](work: RetrievalReads => A): IO[A]
  /** Claims as [[RetrievalUnit.claim]] does, in a unit of work of its own. A store may first look for a due job in a
    * unit that only reads, and open a unit that writes only when it found one; the claim is then decided again in
    * that unit, at its own state. A job that becomes due between the two is claimed by the next call.
    *
    * It is the indexing worker's poll. Where a store looks first, a call that finds nothing due writes nothing and
    * opens no unit that writes: it neither waits for the units that write nor holds one back.
    *
    * '''What it answers.''' What [[RetrievalUnit.claim]] with these arguments answers in a unit of work that makes
    * no other call. A claim is always decided in a unit that writes, so everything that call states of a claim holds
    * of this one: the job is the due job of the first source by id at that unit's state, at most one claim of a job
    * is current, and the claim has a greater `fence` and `attempt` than every earlier claim of the job and the same
    * `run`. None: no job was due, or the index has no profile, at the state the store looked at, in which every unit
    * of work that had ended when the call began took effect.
    *
    * '''Refusals.''' Those of [[RetrievalUnit.claim]], whatever the index holds: a lease outside its bounds is
    * `invalid` also when no job is due, and where the store then opens no unit that writes.
    *
    * '''Failures of the store.''' Those of [[unit]], under the same codes ([[failureCode]]). Of a call that failed
    * before a unit that writes had begun, nothing exists; from then on the call has failed as that unit did, and
    * what holds of it is what this trait states of a failed unit: a claim that did commit although the store could
    * not tell runs out with its lease. */
  def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]]
  /** The fixed code, fit for a log, of an error of the kinds the store itself fails with (a unit of work it could not
    * run or finish): the code of a [[ponygirls.storage.StorageFailure]]'s class in every store, and the codes of the
    * store's own kinds; None for an error of any other kind. Never a text of the failure. */
  def failureCode(error: Throwable): Option[String]
}
object RetrievalStore {
  /** The in-memory index as a store: tests and local experiments only. */
  def memory(index: MemoryRetrieval): RetrievalStore = new RetrievalStore {
    def namespace: String = index.namespace
    def controlsIndexing: Boolean = index.controlsIndexing
    def unit[A](work: RetrievalUnit => A): IO[A] = IO.blocking(index.unit(work))
    def read[A](work: RetrievalReads => A): IO[A] = IO.blocking(index.read(work))
    // The unit that claims, and no look before it: no unit of the in-memory index waits longer than another lasts.
    def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = unit(_.claim(leaseSeconds,now))
    def failureCode(error: Throwable): Option[String] = StorageFailure.code(error)
  }
}
