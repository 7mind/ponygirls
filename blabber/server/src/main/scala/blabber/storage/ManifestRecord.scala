package blabber.storage

import cats.effect.IO
import java.time.Instant
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}

/** The record of the embedding manifests the index of a store was built with, the store's own
  * (`ponygirls.retrieval.ManifestLedger`, in the namespace of the index), as a start uses it: before its storage has
  * an index with a profile, because the profile is the adopted manifest's. Each call is one unit of work of the
  * store, begun and ended by the call: none is open when it returns, so a start asks its embedding service between
  * two calls with no unit open. The store is laid out before the first call ([[BlabberStorage.migrate]] of a storage
  * without a profile). The failures of a call are the store's and the ledger's own. */
trait ManifestRecord {
  /** The adoption made last, or none before the first. */
  def current: IO[Option[AdoptedManifest]]
  /** Records `manifest` as adopted at `at` and answers the adoption; a manifest of the id of the adoption made last
    * writes nothing and that adoption is the answer (`ManifestLedger.adopt`). */
  def adopt(manifest: EmbeddingManifest, source: ManifestSource, at: Instant): IO[AdoptedManifest]
}
