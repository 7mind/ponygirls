package chronicle

import cats.effect.{Deferred, IO, Resource}
import cats.effect.std.{Hotswap, Semaphore}
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import PostgresTransferPreparation.RootBorrow

/** Offline only. The caller owns the private directory and holds any exclusive root borrow
  * throughout the operation, including the decision. No directory state certifies a seal. */
private[chronicle] final class PostgresTransferExport(fence: PostgresTransferFence, directory: Path,
  catalog: IndexProfileCatalog, defaultIndexing: Boolean, recordBounds: Bounds, compareBounds: Bounds,
  root: Option[RootBorrow]) extends StoreRetirement {
  // Permission for the runner's short copy reads, never for a seal or a retirement. After a
  // restart the runner seals again, including when it resumes directly from Verified.
  private val copyable = new AtomicReference[Option[Frozen]](None)
  private def refuse[A](code: Refusal): IO[A] = IO.raiseError(TransferFailure(code))
  def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = fence.terminalEvidence(id)
  /** Only after the runner recovered the decision from both sides' committed evidence (its evidence read has ended). */
  def finishPreparation(decision: TransferTerminal): IO[Unit] =
    PostgresTransferPreparation.finish(fence,decision,directory,catalog,defaultIndexing)
  def standing: IO[SourceStanding] = fence.standing
  def freeze(request: FreezeRequest): IO[Frozen] = fence.freeze(request)
  def beginCancel(id: FreezeId): IO[Cancelling] = fence.beginCancel(id)
  def thaw(cancelling: Cancelling, disabled: Disabled, reclaim: Option[RootReclaim]): IO[SourceStanding] =
    fence.thaw(cancelling,disabled,reclaim)
  def retire(reservation: Reservation, verified: Verified): IO[Retirement] =
    fence.retireSealed(reservation,verified,this)

  /** Called outside the decision transaction. Only the bound fence may use this scan, and the
    * already exclusive root borrow outlives its final recheck and the ensuing database CAS. */
  private[chronicle] def rederive(on: PostgresTransferFence, frozen: Frozen): IO[SealedManifest] =
    if (fence ne on) refuse(Refusal.SourceChanged)
    else withView(frozen,compareBounds)(ExportView.scan(_,compareBounds)).flatTap(_ => root.traverse_(_.requireUnchanged))

  def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = standing.flatMap {
    case SourceStanding.Frozen(frozen) => withView(frozen,bounds)(work)
    case _ => refuse(Refusal.SourceChanged)
  }

  private def withView[A](frozen: Frozen, bounds: Bounds)(work: ExportView => IO[A]): IO[A] = {
    val resources = for {
      slot <- Hotswap.create[IO,PostgresTransferPreparation]
      gate <- Resource.eval(Semaphore[IO](1))
      end <- Resource.make(Deferred[IO,Unit])(d => d.complete(()) *> gate.permit.use(_ => IO.unit))
    } yield (slot,gate,end)
    resources.use { (slot,gate,end) =>
      var borrowed = Option.empty[PostgresTransferPreparation]
      // Cancel an escaped in-flight operation and join it before closing the directory. New
      // calls cannot borrow the volume after release, even if they had already built the IO.
      def live[B](op: => IO[B]): IO[B] = gate.tryPermit.use {
        case false => refuse(Refusal.SourceBusy)
        case true => end.tryGet.flatMap {
          case Some(_) => refuse(Refusal.SourceChanged)
          case None => IO.race(end.get,IO.defer(op)).flatMap(_.fold(_ => refuse(Refusal.SourceChanged),IO.pure))
        }
      }
      // The runner probes the witness before its seal walk. Don't open/recover scratch on
      // that probe: inventory must precede preparation, with one handle for all four closures.
      def open: IO[PostgresTransferPreparation] = IO.defer(borrowed match {
        case Some(p) => IO.pure(p)
        case None => slot.swap(PostgresTransferPreparation.open(fence,frozen,directory,catalog,defaultIndexing,root))
          .flatTap(p => IO { borrowed = Some(p) })
      })
      def published[B](use: PostgresTransferPreparation => IO[B]): IO[B] =
        if (copyable.get().contains(frozen)) open.flatMap(use) else refuse(Refusal.NotReady)
      val current = PostgresTransferClosureRead.checked(fence,frozen,root)(_ => ())
      val view = new ExportView {
        val witness: ExportWitness = ExportWitness.Source(frozen)
        def requireUnchanged: IO[Unit] = live(borrowed.fold(current)(_.requireUnchanged))
        def validateClosure: IO[Unit] = live {
          IO(copyable.set(None)) *> PostgresTransferClosureInventory.checkCatalog(fence,frozen,root) *> open.flatMap { p =>
            p.prepareForSeal(recordBounds,compareBounds) *>
              PostgresTransferClosureLinks.check(fence,frozen,root,p,bounds) *>
              PostgresTransferClosureBytes.check(fence,frozen,p,root,bounds) *>
              PostgresTransferClosurePublication.check(fence,frozen,root) *>
              PostgresTransferClosureSearch.check(fence,frozen,p,root,bounds,catalog,defaultIndexing) *>
              p.requireUnchanged *> IO(copyable.set(Some(frozen)))
          }
        }
        def page(kind: Kind, after: Option[Cursor]): IO[Page] = live(published(_.page(kind,after,bounds)))
        def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = live(published(_.fileWindow(file,offset,length)))
      }
      work(view)
    }
  }
}
