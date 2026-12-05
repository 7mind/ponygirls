package ponygirls.retrieval

import cats.effect.IO

object ManifestLedgerStores {
  /** The in-memory ledger as a store: tests and local experiments only. Its units run one at a time and none fails by
    * the store itself. */
  def memory(ledger: MemoryManifestLedger): ManifestLedgerStore = new ManifestLedgerStore {
    def unit[A](work: ManifestLedger => A): IO[A] = IO.blocking(ledger.unit(work))
  }
}
