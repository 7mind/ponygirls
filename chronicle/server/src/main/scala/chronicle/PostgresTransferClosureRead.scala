package chronicle

import cats.effect.IO
import chronicle.storage.transfer.{Frozen, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.Placement
import PostgresTransferFence.ReadSession
import PostgresTransferPreparation.RootBorrow

private[chronicle] object PostgresTransferClosureRead {
  /** Borrow only. Each unit revalidates the whole frozen witness and may return only materialized evidence.
    * Physical walks must hold their heap lock and verify identity and horizon within this unit, including at EOF. */
  def checked[A](fence: PostgresTransferFence, frozen: Frozen, root: Option[RootBorrow])
    (read: ReadSession => A): IO[A] = IO.defer {
    val requireRoot = (frozen.header.placement,root) match {
      case (Placement.Store,None) => IO.unit
      case (Placement.Files(binding),Some(borrow)) if borrow.root.binding == binding => borrow.requireUnchanged
      case _ => IO.raiseError(TransferFailure(Refusal.RootAuthority))
    }
    requireRoot *> fence.readFrozen(frozen)(read).flatMap(result => requireRoot.as(result))
  }
}
