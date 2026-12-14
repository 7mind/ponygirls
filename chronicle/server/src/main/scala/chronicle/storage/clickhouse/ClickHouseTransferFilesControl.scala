package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.PostgresTransferPreparation.RootBorrow
import chronicle.TransferCommandBindings.RootLoan
import chronicle.storage.files.{ByteFailure, CandidatePage, ObjectId, RootBinding, Shard}
import chronicle.storage.files.{Cursor as DiskCursor}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, ReadView, Row, RuntimeInventory, WriteView}

/** The control join of a file-placed transfer: the one Archive part of an importer whose archive has its upload bytes in
  * a directory that the successor inherits, and everything the importer needs of the held directory.
  *
  * It is registered in place of the Store's Archive family and is the family's only user: the family
  * ([[ClickHouseTransferArchiveFilesFamily]]) and the parents that the dependent families read revisions through are
  * made for ONE borrow of the held root and are valid only inside it. This part therefore holds no reader: the importer
  * opens a borrow around exactly the work that reads the directory (`scoped`), and every other operation finds none and
  * refuses `RootAuthority`. What lives longer than a borrow is the plan (`Bound`): per invocation of the command, made
  * from the frozen source, and bound to its reservation.
  *
  * Without a loan (`loan` empty: the entrance of an observation, e.g. the successor's) it carries the Files run identity
  * and nothing else: every operation that needs the directory refuses `Placement`. It reads, writes and lists nothing
  * of the directory except through the loan, and never erases, drains or scans. */
private[clickhouse] final class ClickHouseTransferFilesControl(val root: RootBinding, loan: Option[RootLoan], inventory: RuntimeInventory,
    config: EngineConfig, limits: Bounds) extends ClickHouseTransfer.FrozenAdmission with ClickHouseTransferKindSeam.FileWindows {
  import ClickHouseTransferArchiveFilesFamily.{Bound, Lender, Lent}
  import ClickHouseTransferArchiveValues.refuse
  import ClickHouseTransferExtentImport.DirectoryInventory
  import ClickHouseTransferFileExtentsRead.BoundReader
  import ClickHouseTransferKindSeam.*

  val family = FamilyOrder.Archive
  val kinds: Set[Logical] = ClickHouseTransferArchiveFilesFamily.kinds
  val groups: Map[Logical, GroupLimit] = ClickHouseTransferArchiveFilesFamily.groups(limits)
  val tables = ChronicleTables.SegmentTables.toVector
  private val storage = StorageLimits.of(config)
  private val witness = Key(Logical.FileExtent, Vector.empty)

  /** Whether this control can read the directory at all. */
  def loaned: Boolean = loan.nonEmpty

  private final class Held(val family: ClickHouseTransferArchiveFilesFamily, val parents: ClickHouseTransferArchiveParents)
  private val current = new AtomicReference[Option[Held]](None)
  private val planned = new AtomicReference[Option[Bound]](None)
  private def held(at: Key): Held =
    current.get().getOrElse(throw TransferFailure(Refusal.RootAuthority, Some(at.kind), Some(rangeOf(at))))
  private def denied[A]: IO[A] = IO.raiseError(TransferFailure(Refusal.Placement))

  /** What the dependent families (Uploads, Work, Publications, Search) read revisions through: valid only inside `scoped`. */
  val parents: ClickHouseTransferArchiveParents = new ClickHouseTransferArchiveParents {
    val placement: Placement = Placement.Files(root)
    def revision(unit: ReadView, id: RevisionId): Option[(Record.Revision, Vector[Record.RevisionFile])] =
      held(ClickHouseTransferArchiveProducts.revisionKey(id)).parents.revision(unit, id)
  }

  // ---- the loan, as the family's one scoped borrow ----

  private val Probe = ObjectId(0L, 0L)
  private def readerOf(borrow: RootBorrow): BoundReader = new BoundReader {
    val binding: RootBinding = borrow.root.binding
    def read(id: ObjectId, offset: Long, length: Int): Array[Byte] = borrow.root.bytes.read(id, offset, length)
    // The borrow's own point read checks the live root, its marker and its objects before it resolves a name.
    def requireUnchanged(): Unit =
      try { borrow.root.bytes.read(Probe, 0L, 0); () }
      catch { case ByteFailure.Missing(id) if id == Probe => () }
  }
  /** A reader that answers nothing: for the family's admission, which prices the stream and reads no byte. */
  private def closedReader: BoundReader = new BoundReader {
    val binding: RootBinding = root
    def read(id: ObjectId, offset: Long, length: Int): Array[Byte] = throw TransferFailure(Refusal.RootAuthority)
    def requireUnchanged(): Unit = throw TransferFailure(Refusal.RootAuthority)
  }
  private def directoryOf(listing: PostgresTransferRoot.RootInventory): DirectoryInventory = new DirectoryInventory {
    def shards(): Vector[Shard] = listing.shards()
    def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = listing.page(shard, after, limit)
  }
  private val lender: Lender = new Lender {
    def borrowing[A](use: Lent => IO[A]): IO[A] = loan match {
      case Some(l) => l.borrowing((borrow, listing) => IO.defer(use(Lent(readerOf(borrow), directoryOf(listing), borrow.requireUnchanged))))
      case None => denied
    }
  }

  // ---- the plan: from the source, once per invocation ----

  /** Preflight: the plan from the runner's own view of the frozen source, through the loan. */
  def plan(r: Reservation, manifest: SealedManifest, view: ExportView, bounds: Bounds): IO[Unit] =
    ClickHouseTransferArchiveFilesFamily.plan(r, manifest, view, bounds, storage, lender).flatMap(made => IO(planned.set(Some(made))))

  /** The plan of this invocation for `r`: the one preflight made, or (a fresh resume of a Reserved target, which skips
    * preflight) one made now from a fresh reading of the frozen source outside any view of the runner, resealed and
    * compared with the reservation. */
  def bound(r: Reservation): IO[Bound] = IO.defer(planned.get() match {
    case Some(made) => IO { made.same(r); made }
    case None => loan match {
      case None => denied
      case Some(l) => l.reading(limits) { view =>
        for {
          manifest <- ExportView.scan(view, limits)
          _ <- IO(r.matches(manifest))
          made <- ClickHouseTransferArchiveFilesFamily.plan(r, manifest, view, limits, storage, lender)
        } yield made
      }.flatTap(made => IO(planned.set(Some(made))))
    }
  })

  /** Every copy unit of an invocation needs the plan of this reservation before it stages a frame (the first also installs
    * the root and is priced with it): a process that resumes mid-copy plans, once, from a fresh reading of the frozen
    * source before its first unit. */
  def provide(r: Reservation): IO[Unit] = bound(r).void
  private def planFor(r: Reservation): Bound = planned.get().filter(_.reservation == r).getOrElse(throw TransferFailure(Refusal.NotReady))
  /** The ready root row that the first copy block installs, and what its charge is made of. */
  def rootProduct(r: Reservation): Row = planFor(r).rootProduct
  /** Inside the first copy unit's installing write, after the kind's span and before its receipt. */
  def install(view: WriteView, r: Reservation): Unit = planFor(r).installRoot(view)

  // ---- the borrow around the work that reads the directory ----

  /** Run `body` with the family and the parents of ONE borrow of the held root live. The loan itself re-reads both standings
    * when the borrow is entered and when it ends (an end of walk included), so the work is bracketed by that effectful check
    * at both ends; a second pair of reads here would only repeat it. Nothing of the borrow outlives the callback. */
  def scoped[A](r: Reservation)(body: IO[A]): IO[A] = bound(r).flatMap { made =>
    lender.borrowing { lent =>
      IO.defer {
        val opened = new Held(made.family(lent.reader, inventory, config, limits), made.parents(lent.reader))
        Resource.make(IO(current.set(Some(opened))))(_ => IO(current.set(None))).surround(body)
      }
    }
  }

  /** The committed inverse on the real directory inventory at the head the readback witnessed: before the target may be
    * Verified, fresh at every call even at an unchanged head. */
  def verify(r: Reservation, head: NativeHead, engine: ClickHouseEngine): IO[Unit] =
    bound(r).flatMap(_.verify(ExportWitness.Target(r, head), engine, inventory, lender))

  // ---- the seam ----

  // A staged frame is made and restored by the family of the plan of this invocation, never without one and never by a plan
  // of another reservation: the family reads no byte for it, and the plan is bound to its reservation.
  private val framing = new AtomicReference[Option[(Bound, ClickHouseTransferArchiveFilesFamily)]](None)
  private def framed(at: Key): ClickHouseTransferArchiveFilesFamily = {
    val made = planned.get().getOrElse(throw TransferFailure(Refusal.NotReady, Some(at.kind), Some(rangeOf(at))))
    framing.get().filter(_._1 eq made).map(_._2).getOrElse {
      val f = made.family(closedReader, inventory, config, limits)
      framing.set(Some(made -> f))
      f
    }
  }
  def stage(row: Record): NativeRow = framed(key(row)).stage(row)
  def restore(kind: Logical, native: Json): Record = framed(Key(kind, Vector.empty)).restore(kind, native)
  def cost(row: Record, in: FrozenRecord): IO[Cost] = IO(refuse(key(row), Refusal.NotReady))
  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    framed(witness).admitFrozen(source, manifest)
  }
  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] =
    held(key(row)).family.validate(stage, row, position)
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = held(witness).family.coverage(stage, position)
  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion =
    held(key(row)).family.promote(unit, stage, row, position)
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page =
    held(Key(kind, Vector.empty)).family.page(unit, at, kind, after, bounds)
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    held(obligation.parent).family.productBlock(unit, at, obligation, offset)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] =
    held(witness).family.checkProducts(unit, at, after, bounds)
  def fileWindow(unit: ReadView, at: ExportWitness.Target, file: FileId, offset: Long, length: Int): Bytes =
    held(witness).family.fileWindow(unit, at, file, offset, length)
}
