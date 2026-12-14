package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes, RootBinding}
import chronicle.storage.files.DiskImmutableBytes.Location
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.Placement
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoLimits, MongoStore}

/** Opens the upload directory that a completed transfer handed to this MongoDB store. Nothing calls it yet.
  *
  * Nothing is delivered before five checks have passed, in this order; every refusal is a [[TransferFailure]], makes no
  * write to the database or to the directory and delivers nothing:
  *  1. the identity of the endpoint as it is now (`MongoTransferInventory.identity`) is the target of the reservation
  *     that the control document carries, not any archive UUID;
  *  2. the transfer's anchor names that reservation (`MongoTransferJournal.checkAnchor`);
  *  3. the control document is a Complete one and decodes as such, with the exact hand-off of its own binding and
  *     retirement (`State.completed`); neither the mode string nor `guard` proves that;
  *  4. the binding row of the archive (`MongoFilePlacement.binding`) is the binding of the reservation's Files
  *     placement AND the binding `selected` that the caller took from its own selection, also for an archive without a
  *     file; the stored binding is never taken for the selection;
  *  5. `PostgresTransferRoot.successor`: the directory's marker and device/inode are those binding, and its hand-off
  *     stamp is the digest of that retirement, checked at the open and again under the lease, where this whole
  *     observation is made a second time and must equal the first.
  *
  * Sources and lifetimes. `actual` is read from the server on every observation. The control document, the anchor and
  * the binding row are read in one snapshot of every observation. The completion head (generation and nonce) is the
  * historical one of that document: the head of the store may have advanced by ordinary writes since, as far as it is
  * not behind it; the later head is not compared. Only the directory's marker and stamp are read from the file system,
  * by the shared entrance, with the service lock held shared (MongoDB) from the first check of the open to its release.
  *
  * Limit: the trusted service user. A coordinated rewrite of the control document, the binding row and the stamp
  * together, as one principal that can write them all, is not detected, and nothing here derives `selected` for the
  * caller. A failure of the store (unreachable, a stored row that does not decode) is the store's, not an authority
  * answer. */
private[mongodb] object MongoSuccessorRoot {
  /** Called on the observing thread before and after each observation (two per open): cases hold a request or time it. */
  trait Seam {
    def before(): Unit = ()
    def after(): Unit = ()
  }
  object Seam { val none: Seam = new Seam {} }

  def resource(endpoint: MongoEndpoint, limits: MongoLimits, location: Location, selected: RootBinding,
      seam: Seam = Seam.none): Resource[IO, DiskImmutableBytes] =
    MongoStore.resource(endpoint, limits, "chronicle-successor-root").flatMap { store =>
      PostgresTransferRoot.successor(location, selected, observe(store, new MongoTransferInventory(store, endpoint), selected, seam))
    }

  private def refuse(code: Refusal): Nothing = throw TransferFailure(code)

  /** One whole observation: repeatable, so that the entrance runs it again under the lease. */
  private def observe(store: MongoStore, inventory: MongoTransferInventory, selected: RootBinding,
      seam: Seam): IO[PostgresTransferRoot.Successor] = IO.blocking {
    seam.before()
    try {
      def identity(): TargetId = try inventory.identity(inventory.inspect()) catch {
        case TransferFailure(Refusal.TargetOccupied, _, _) => refuse(Refusal.TargetChanged) // no runtime of this store
      }
      // (1) The endpoint's own identity, on both sides of the snapshot that reads everything else: one runtime held it.
      val actual = identity()
      val observed = try store.read { unit =>
        val state = MongoTransferJournal.current(unit).getOrElse(refuse(Refusal.TargetChanged))
        if (state.reservation.target != actual) refuse(Refusal.TargetChanged)
        // (2)
        MongoTransferJournal.checkAnchor(unit, state.reservation)
        // (3)
        state.mode match {
          case MongoTransferJournal.Mode.Complete => ()
          case MongoTransferJournal.Mode.Disabled => refuse(Refusal.Disabled)
          case _ => refuse(Refusal.NotReady)
        }
        val done = try state.completed catch { case _: NoSuchElementException => refuse(Refusal.RootAuthority) }
        if (done.head.generation > unit.head) refuse(Refusal.TargetChanged)
        // (4)
        val stored = try MongoFilePlacement.binding(unit) catch { case _: ByteFailure => refuse(Refusal.RootAuthority) }
        state.reservation.placement match {
          case Placement.Files(header) if stored.contains(header) && header == selected => ()
          case _ => refuse(Refusal.RootAuthority)
        }
        PostgresTransferRoot.Successor(actual, stored.get, TargetStanding.Complete(done), done.head)
      } catch {
        case failure: MongoFailure if failure.kind == MongoFailure.Kind.Layout => refuse(Refusal.TargetChanged)
      }
      if (identity() != actual) refuse(Refusal.TargetChanged)
      observed
    } finally seam.after()
  }
}
