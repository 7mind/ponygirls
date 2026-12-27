package chronicle

import cats.effect.{Deferred, IO, Resource}
import cats.effect.std.{Hotswap, Semaphore}
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import PostgresTransferPreparation.RootBorrow

/** Offline only. The caller owns the private directory. A file-placed source reads its bytes through `root`, a
  * borrow the caller lends only while `lending` runs an operation of this exporter: every checked operation of a view
  * (including its first open and the final recheck of the re-seal) and the retirement's comparison and CAS run inside
  * `lending.around`, which is what makes the borrow live; at any other time it refuses. The exporter, and with it the
  * permission to copy after a seal, lives across the runner's calls; only the borrow is scoped to each of them, and
  * none of it is kept across `complete` or `thaw`. No directory state certifies a seal. */
private[chronicle] final class PostgresTransferExport(fence: PostgresTransferFence, directory: Path,
  catalog: IndexProfileCatalog, defaultIndexing: Boolean, recordBounds: Bounds, compareBounds: Bounds,
  root: Option[RootBorrow], lending: PostgresTransferExport.Lending) extends StoreRetirement {
  /** A database-placed source (or a test over a borrow it holds itself): no operation is lent a borrow. */
  def this(fence: PostgresTransferFence, directory: Path, catalog: IndexProfileCatalog, defaultIndexing: Boolean,
    recordBounds: Bounds, compareBounds: Bounds, root: Option[RootBorrow]) =
    this(fence,directory,catalog,defaultIndexing,recordBounds,compareBounds,root,PostgresTransferExport.Lending.Unscoped)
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
    lending.around(fence.retireSealed(reservation,verified,this))

  /** Called outside the decision transaction. Only the bound fence may use this scan, and the
    * already exclusive root borrow outlives its final recheck and the ensuing database CAS. */
  private[chronicle] def rederive(on: PostgresTransferFence, frozen: Frozen): IO[SealedManifest] =
    if (fence ne on) refuse(Refusal.SourceChanged)
    else lending.around(withView(frozen,compareBounds)(ExportView.scan(_,compareBounds)).flatTap(_ => root.traverse_(_.requireUnchanged)))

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
          case None => IO.race(end.get,lending.around(IO.defer(op))).flatMap(_.fold(_ => refuse(Refusal.SourceChanged),IO.pure))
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
          IO(copyable.set(None)) *> PostgresTransferClosureInventory.checkCatalog(fence,frozen,root) *> PostgresFrozenTransferRegistry.refuseIdentities(fence,frozen,root) *> open.flatMap { p =>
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

private[chronicle] object PostgresTransferExport {
  /** How the command lends its one offline exclusion to the operations of an exporter: `around(op)` runs `op` with the
    * exporter's borrow live (a nested call joins the enclosing one) and revokes it when `op` ends or is cancelled. */
  trait Lending { def around[A](op: IO[A]): IO[A] }
  object Lending {
    /** A database-placed source has no borrow to lend. */
    val Unscoped: Lending = new Lending { def around[A](op: IO[A]): IO[A] = op }
  }
}
