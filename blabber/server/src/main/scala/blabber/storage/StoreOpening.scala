package blabber.storage

import cats.effect.IO
import ponygirls.retrieval.{AdoptedManifest, EmbeddingSpace, ManifestLedger}

/** A store as a start opens its search index. A start learns the profile of its index from the embedding manifest it
  * goes on with, so it lays the store out and reads the store's record of adopted manifests before a storage with
  * that profile exists, and it makes its adoption in the unit of work that initialises the index under the profile.
  *
  * The record is the store's own `ponygirls.retrieval.ManifestLedger`, in the namespace of the index: the manifests
  * the index was built with, in the order of their adoption. No unit of work is open when a call here has returned:
  * a start asks its embedding service between [[saved]] and [[profiled]] with none open. The failures of a call are
  * the store's and the ledger's own, and what a storage's layout raises ([[BlabberStorage.migrate]]). */
trait StoreOpening {
  /** The storage whose index has no profile, laid out ([[BlabberStorage.migrate]]): a store of a layout this binary
    * does not know is refused here, before a start reads or writes anything else. */
  def unprofiled: IO[BlabberStorage]
  /** The adoption the record holds as made last, or none before the first: one unit of work, which writes no row of
    * the record. The store is laid out before ([[unprofiled]]). */
  def saved: IO[Option[AdoptedManifest]]
  /** The storage whose index has the profile of `space` and the projection's policy, laid out. `record` runs on the
    * store's record of manifests inside the unit of work in which the storage initialises its index under that
    * profile, after the index's own part of that unit: what `record` writes exists with that unit or not at all, and
    * what it throws fails the call, and nothing of the unit exists. A layout that the store refuses, or that fails,
    * does not run `record` or leaves nothing of it. The store is laid out before ([[unprofiled]]). */
  def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage]
}
