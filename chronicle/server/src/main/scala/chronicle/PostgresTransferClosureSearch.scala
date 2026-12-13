package chronicle

import cats.effect.IO
import chronicle.storage.transfer.{Frozen, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Bounds, Kind}
import PostgresTransferPreparation.RootBorrow

private[chronicle] object PostgresTransferClosureSearch {
  /** Sealing must lend the published preparation of exactly `frozen`, and its held root borrow for Files
    * placement (None for Store). A legitimately collected donor's historical `parent_first` and carry
    * digest are carried as stored, not verified; the child's own positions and content must still agree. */
  def check(fence: PostgresTransferFence, frozen: Frozen, prepared: PostgresTransferPreparation, root: Option[RootBorrow],
    bounds: Bounds, catalog: IndexProfileCatalog, defaultIndexing: Boolean): IO[Unit] =
    if (prepared.frozen != frozen) IO.raiseError(TransferFailure(Refusal.SourceChanged))
    else IO.raiseError(TransferFailure(Refusal.MissingLink,Some(Kind.IndexInstallation)))
}
