package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.{ExportView, ExportWitness, Refusal, Reservation, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import io.circe.Json
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, ReadView, Row, RuntimeInventory, WriteView}

/** The dark Files branch of the ClickHouse importer's Archive family (first commit: the surface, refusing). */
private[clickhouse] object ClickHouseTransferArchiveFilesFamily {
  import ClickHouseTransferExtentImport.DirectoryInventory
  import ClickHouseTransferFileExtentsRead.BoundReader
  import ClickHouseTransferKindSeam.*

  final case class Lent(reader: BoundReader, inventory: DirectoryInventory, requireUnchanged: IO[Unit])
  trait Lender { def borrowing[A](use: Lent => IO[A]): IO[A] }

  val kinds: Set[Logical] = Set(Logical.Source, Logical.Revision, Logical.Origin, Logical.Message, Logical.RecordKey,
    Logical.RevisionFile, Logical.File, Logical.FileExtent, Logical.IngestReceipt)
  def groups(bounds: Bounds): Map[Logical, GroupLimit] = Map.empty
  private def refused: Nothing = throw TransferFailure(Refusal.Placement, Some(Logical.FileExtent))

  def plan(reservation: Reservation, manifest: SealedManifest, view: ExportView, bounds: Bounds, storage: StorageLimits,
      lender: Lender): IO[Bound] = IO(refused)

  final class Bound private[ClickHouseTransferArchiveFilesFamily] (val reservation: Reservation,
      val planned: ClickHouseTransferArchiveFilesPlan.Planned, storage: StorageLimits) {
    def rootProduct: Row = refused
    def rootCost: Cost = refused
    def installRoot(view: WriteView): Unit = refused
    def verify(at: ExportWitness.Target, engine: ClickHouseEngine, native: RuntimeInventory, lender: Lender): IO[Unit] = IO(refused)
    def family(reader: BoundReader, native: RuntimeInventory, config: EngineConfig, limits: Bounds): ClickHouseTransferArchiveFilesFamily = refused
    def parents(reader: BoundReader): ClickHouseTransferArchiveParents = refused
  }
}

private[clickhouse] final class ClickHouseTransferArchiveFilesFamily private[clickhouse] ()
    extends ClickHouseTransfer.FrozenAdmission with ClickHouseTransferKindSeam.FileWindows {
  import ClickHouseTransferKindSeam.*
  private def refused: Nothing = throw TransferFailure(Refusal.Placement, Some(Logical.FileExtent))
  val family = FamilyOrder.Archive
  val kinds = ClickHouseTransferArchiveFilesFamily.kinds
  val tables = ChronicleTables.SegmentTables.toVector
  val groups = Map.empty[Logical, GroupLimit]
  def stage(row: Record): NativeRow = refused
  def restore(kind: Logical, native: Json): Record = refused
  def cost(row: Record, in: FrozenRecord): IO[Cost] = IO(refused)
  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO(refused)
  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = refused
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = refused
  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = refused
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = refused
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = refused
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = refused
  def fileWindow(unit: ReadView, at: ExportWitness.Target, file: FileId, offset: Long, length: Int): Bytes = refused
}
