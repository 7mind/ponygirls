package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.{ExportView, ExportWitness, Refusal, Reservation, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import scala.collection.mutable

/** The Files-only planning entrance of the ClickHouse importer (dark: nothing registers Files in the Store family,
  * no retirement decision, no controller). It walks the sealed stream that a frozen source exports for an archive
  * whose upload bytes lie in a directory, proves that this actual stream is the sealed one, and hands the
  * manifest-derived input and the exact extents to the merged native planner. The directory inventory and the
  * byte reader are mandatory facets of one held root; this entrance never derives either from the sealed extents.
  * Nothing here writes, stages a statement or opens a directory. */
private[clickhouse] object ClickHouseTransferArchiveFilesPlan {
  import ClickHouseTransferArchiveProducts.{charge, measuredPopulation, revisionKey}
  import ClickHouseTransferArchiveValues.{check, refuse}
  import ClickHouseTransferExtentImport.{DirectoryInventory, Prepared, UnownedObjects}
  import ClickHouseTransferFileExtentsRead.BoundReader
  import ClickHouseTransferKindSeam.{Cost, NativeIdentity}

  // The Store path charges retained frames the same way (ClickHouseTransferArchiveImport): scratch, framing and address.
  private val FrameRoom = 256L
  private val ScratchRoom = 1024L

  /** What the Archive of a Files placement retains for the planner. FileBlock must be empty and is only scanned. */
  private val retained: Set[Logical] = Set(Logical.Source, Logical.Revision, Logical.Origin, Logical.Message,
    Logical.RecordKey, Logical.RevisionFile, Logical.File)
  private val walked: Vector[Logical] = (retained + Logical.FileBlock + Logical.FileExtent).toVector.sortBy(_.id)

  /** The planned products, caller-owned. `revisions` prices each revision's actual control rows and inserts (the
    * seam's own intents are the controller's); `root` is the ready root row's charge, separate from every
    * revision. `verify` is the committed inverse and answers a surplus object as a transfer refusal. */
  final case class Planned(prepared: Prepared, revisions: Map[RevisionId, Cost], root: Cost, extents: Int) {
    def verify(at: ExportWitness.Target, read: ClickHouseTransferFileExtentsRead,
        inventory: DirectoryInventory): IO[Unit] =
      IO.defer(prepared.verify(at, read, inventory)).adaptError { case _: UnownedObjects => surplusFailure(prepared.root) }
  }

  private def focus(root: chronicle.storage.files.RootBinding): Key =
    ClickHouseTransferArchiveFiles.fileKey(Logical.FileExtent, FileId(ArchiveOrigin.Epoch(root.archive), 0), Some(0L))
  /** The logical location is the extent kind of the archive's root, never an object ID or native text. */
  private def surplusFailure(root: chronicle.storage.files.RootBinding): TransferFailure = {
    val k = focus(root)
    TransferFailure(Refusal.UnnamedErasePending, Some(k.kind), Some(rangeOf(k)))
  }
  private def surplus(root: chronicle.storage.files.RootBinding): Nothing = throw surplusFailure(root)
  private def fail(kind: Logical, code: Refusal): Nothing = throw TransferFailure(code, Some(kind))

  private def sealedKind(manifest: SealedManifest, kind: Logical): KindSummary =
    manifest.kinds.find(_.kind == kind).getOrElse(fail(kind, Refusal.ManifestMismatch))

  /** One safe localization, never a key or a value: the first range that differs. */
  private def requireSame(expected: KindSummary, actual: KindSummary): Unit = if (expected != actual) {
    val got = actual.ranges.map(r => r.range -> r).toMap
    val want = expected.ranges.map(r => r.range -> r).toMap
    val different = (got.keySet ++ want.keySet).toVector.sorted.find(r => got.get(r) != want.get(r))
    throw TransferFailure(Refusal.ManifestMismatch, Some(expected.kind), different)
  }

  /** Retained scratch: every row is weighed by its frame (its native frame for a parent row, its Base64 form for
    * a block) before it is held, against one budget, and no native identity may repeat. */
  private final class Scratch(budget: Long) {
    val rows = mutable.LinkedHashMap.empty[Key, Record]
    private val unique = mutable.HashSet.empty[NativeIdentity]
    private var room = budget
    def retain(row: Record): Record = {
      val k = key(row)
      val encoded = encode(row).size.toLong
      val address = encodeKey(k).size.toLong
      val expansion = row match {
        case _: Record.ValueBlock => (encoded * 4 + 2) / 3
        case _ => encoded * 6L // JSON escaping can write six bytes for a single control character.
      }
      check(k, expansion + ScratchRoom + address <= room, Refusal.Limit)
      val (weight, held) = row match {
        case _: Record.ValueBlock => (expansion + ScratchRoom + address, row)
        case other =>
          val native = ClickHouseTransferArchiveImportFrames.stage(other)
          check(k, native.identities.forall(unique.add), Refusal.Duplicate)
          // The frame is the scratch form: what the planner sees is what the frame restores.
          val restored = ClickHouseTransferArchiveImportFrames.restore(other.kind, native.document)
          check(k, encode(restored) == encode(other))
          (utf8(native.document.noSpaces).size.toLong + FrameRoom + address + 128L, restored)
      }
      check(k, weight <= room, Refusal.Limit)
      room -= weight
      check(k, rows.put(k, held).isEmpty, Refusal.Duplicate)
      held
    }
  }

  /** Plan the Files products of one frozen archive.
    *
    * `reservation` and `manifest` are the exact sealed pair (`Reservation.matches`); `view` is the frozen source's
    * view and must carry `ExportWitness.Source(reservation.frozen)`; `reader` and `inventory` are the same held
    * root's physical facets. A refusal anywhere leaves every store as it was: nothing is written. */
  def plan(reservation: Reservation, manifest: SealedManifest, view: ExportView, bounds: Bounds, storage: StorageLimits,
      reader: BoundReader, inventory: DirectoryInventory): IO[Planned] = IO.defer {
    reservation.matches(manifest)
    val root = reservation.placement match {
      case Placement.Files(binding) => binding
      case Placement.Store => fail(Logical.FileExtent, Refusal.Placement)
    }
    val witness = ExportWitness.Source(reservation.frozen)
    val k = focus(root)
    check(k, view.witness == witness, Refusal.SourceChanged)
    // The selected root is the whole binding, also for an archive without a single record.
    check(k, root == reader.binding && root.archive == manifest.header.archive, Refusal.RootAuthority)
    try reader.requireUnchanged() catch {
      case _: chronicle.storage.files.ByteFailure.Binding => refuse(k, Refusal.RootAuthority)
      case _: chronicle.storage.files.ByteFailure => refuse(k, Refusal.InvalidBytes)
    }
    // Everything the sealed summaries say about size is decided before the first page is read.
    if (sealedKind(manifest, Logical.FileBlock).count != 0L) fail(Logical.FileBlock, Refusal.Placement)
    if (sealedKind(manifest, Logical.FileExtent).count > ClickHouseTransferExtentImport.MaxProofRows) fail(Logical.FileExtent, Refusal.Limit)
    retained.foreach { kind =>
      val s = sealedKind(manifest, kind)
      if (s.count > measuredPopulation.kindRows || s.bytes > measuredPopulation.kindFrameBytes) fail(kind, Refusal.Limit)
    }

    val scratch = new Scratch(bounds.bytes)
    val extents = Vector.newBuilder[Record.FileExtent]
    def walk(kind: Logical)(consume: Record => Unit): IO[Unit] = IO.defer {
      val expected = sealedKind(manifest, kind)
      val observed = new KindAccumulator(kind)
      var seen = 0L
      def at(after: Option[Cursor]): IO[Unit] = view.page(kind, after).flatMap { page =>
        IO {
          check(k, view.witness == witness, Refusal.SourceChanged)
          page.check(kind, after, witness.snapshot, bounds)
          seen += page.records.size
          if (seen > expected.count) fail(kind, Refusal.ManifestMismatch)
          page.records.foreach { row => observed.add(row); consume(row) }
        } *> page.next.fold(IO.unit)(next => IO.defer(at(Some(next))))
      }
      // The end of a kind is the end of its pages; only then does the actual stream's summary stand against the seal.
      at(None) *> IO(requireSame(expected, observed.finish()))
    }
    val stream = walked.traverse_ { kind =>
      walk(kind) {
        case e: Record.FileExtent => scratch.retain(e) match {
          case held: Record.FileExtent => extents += held
          case _ => refuse(key(e), Refusal.InvalidRecord)
        }
        case row if retained(kind) => scratch.retain(row)
        case row => refuse(key(row), Refusal.InvalidRecord) // an unexpected FileBlock, or a row of another kind
      }
    } *> walk(Logical.ValueBlock) {
      case b: Record.ValueBlock if retained(b.parent.kind) => scratch.retain(b)
      case _ => ()
    }
    (view.requireUnchanged *> stream *> view.requireUnchanged).flatMap { _ =>
      val byKind = scratch.rows.valuesIterator.toVector.groupBy(_.kind)
      val input = new ClickHouseTransferArchiveImportPlan.Input {
        def get(key: Key): Option[Record] = scratch.rows.get(key)
        def group(kind: Logical, prefix: Vector[Part]): Vector[Record] =
          byKind.getOrElse(kind, Vector.empty).filter(r => chronicle.storage.transfer.Manifest.key(r).parts.startsWith(prefix))
        def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock =
          need(ClickHouseTransferStage.blockKey(parent, field, offset)).asInstanceOf[Record.ValueBlock]
      }
      val sources = byKind.getOrElse(Logical.Source, Vector.empty).collect { case s: Record.Source => s }
      val exact = extents.result()
      IO.blocking {
        try ClickHouseTransferExtentImport.prepare(input, sources, exact, reservation.placement, reader, inventory, storage)
        catch { case _: UnownedObjects => surplus(root) }
      }.map { prepared =>
        val revisions = prepared.revisions.map { (id, cut) => id -> cut.plan.cost(revisionKey(id), storage, additionalConsumed = 0) }
        val rootCost = charge(k, Vector(prepared.rootProduct), Vector.empty, storage, Bounds.Production.bytes).seam(0, Set.empty, 0)
        Planned(prepared, revisions, rootCost, exact.size)
      }
    }
  }
}
