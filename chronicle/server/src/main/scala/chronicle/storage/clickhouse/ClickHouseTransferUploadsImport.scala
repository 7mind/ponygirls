package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.{ExportView, ExportWitness, Refusal, Sequence, TransferFailure}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import scala.collection.mutable
import ponygirls.clickhouse.{EngineConfig, ReadView, Row}

/** Two entrances. `new ClickHouseTransferUploadsImport(config, bounds)` serves a database archive and refuses a
  * directory reservation. [[ClickHouseTransferUploadsImport.files]] takes the Archive family's reading of the revisions
  * for the ONE selected placement and reservation that the controller built, and serves exactly that directory archive. */
private[clickhouse] final class ClickHouseTransferUploadsImport private (config: EngineConfig, bounds: Bounds,
    parents: Option[ClickHouseTransferArchiveParents]) extends ClickHouseTransfer.FrozenAdmission {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferArchiveProducts.revisionKey
  import ClickHouseTransferUploadsImportProof.*
  import ClickHouseTransferUploadsImportRows.values
  import ClickHouseTransferUploadsChecks as check

  def this(config: EngineConfig, bounds: Bounds) = this(config, bounds, None)
  val family = FamilyOrder.Archive
  val kinds = Set(Logical.TerminalUpload, Logical.UploadPart)
  val tables = Vector.empty
  val groups = Map(Logical.TerminalUpload -> GroupLimit(1, 1, bounds.bytes),
    Logical.UploadPart -> GroupLimit(1, check.MaxMarkers, bounds.bytes))
  def stage(row: Record): NativeRow = ClickHouseTransferUploadsImportRows.stage(row)
  def restore(kind: Logical, native: Json): Record = ClickHouseTransferUploadsImportRows.restore(kind, native)
  def cost(row: Record, in: FrozenRecord): IO[Cost] = IO(check.refuse(key(row), Refusal.NotReady))

  private def terminalRowsOf(r: Record.TerminalUpload, v: check.Values, related: check.Dependencies): Vector[Row] =
    if (parents.isEmpty) ClickHouseUploadRows.terminalRows(r, v, related) else ClickHouseUploadRows.filesTerminalRows(r, v, related)
  private def markerGroup(parent: Record.TerminalUpload, stage: StageView): Vector[Record.UploadPart] =
    stage.group(Logical.UploadPart, key(parent).parts).map(_.asInstanceOf[Record.UploadPart])

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = source.requireUnchanged *>
    parents.fold(frozen(source, manifest, bounds))(frozen(source, manifest, bounds, _)).flatMap { headers =>
      val binding = source.witness.snapshot
      val proof = census(headers, binding, bounds)
      val indexed = headers.iterator.map(r => r.upload -> r).toMap
      val keys = headers.flatMap { r =>
        val v = values(r)
        val d = check.declaration(r, v.declaration)
        val result = v.receipt.map(check.result(r, _))
        val cuts = cutKeys(r, d, result).flatMap { id =>
          val k = revisionKey(id)
          Vector(k, k.copy(kind = Logical.RevisionFile, parts = k.parts :+ Part.Num(0)))
        }
        cuts ++ Vector(ClickHouseTransferArchiveImportPlan.sourceKey(r.session)) ++
          result.map(_ => ClickHouseTransferArchiveProducts.receiptKey(r.owner, r.sourceKey, r.request))
      }.toSet
      val parents = mutable.Map.empty[Key, (Record, Long)]
      var remaining = bounds.bytes - proof.frameBytes
      val markers = mutable.Map.empty[java.util.UUID, Vector[Record.UploadPart]]
      val prices = mutable.Map.empty[Key, (Digest, Cost)]
      val storage = StorageLimits.of(config)
      def priced(r: Record, rows: Vector[Row]): Unit = {
        val at = key(r)
        val charge = ClickHouseTransferArchiveProducts.charge(at, rows, Vector.empty, storage, bounds.bytes)
        check.need(!prices.contains(at), at, Refusal.Duplicate)
        prices(at) = Digest.hash(encode(r)) -> charge.seam(0, Set.empty, additionalConsumed = 0)
      }
      // Archive has already charged these kinds globally. Retain only the exact joins our bounded header census requests.
      val joins = keys.iterator.map(_.kind).toSet.toVector.sortBy(_.id).traverse_(k => scan(source, k, bounds) { r =>
        val at = key(r)
        if (keys(at)) {
          val bytes = frameBytes(r, binding)
          check.need(bytes <= remaining, at, Refusal.Limit)
          remaining -= bytes
          check.need(parents.put(at, r -> bytes).isEmpty, at, Refusal.Duplicate)
        }
      })
      val parts = if (manifest.kinds(Logical.UploadPart.ordinal).count == 0L) IO.unit else scan(source, Logical.UploadPart, bounds) {
        case p: Record.UploadPart =>
          val at = key(p)
          val parent = indexed.getOrElse(p.upload, check.refuse(at, Refusal.MissingLink))
          val kept = markers.getOrElse(p.upload, Vector.empty)
          check.need(kept.size < check.MaxMarkers, at, Refusal.Limit)
          markers(p.upload) = kept :+ p
          priced(p, Vector(ClickHouseUploadRows.terminalPartRow(parent, p)))
        case other => check.refuse(key(other), Refusal.InvalidRecord)
      }
      joins *> parts *> source.requireUnchanged *> IO {
        headers.foreach { r =>
          val at = key(r)
          val group = markers.getOrElse(r.upload, Vector.empty)
          val v = values(r)
          var loaded = frameBytes(r, binding)
          val related = dependencies(r, v, k => {
            parents.get(k).map { (record, bytes) =>
              loaded += bytes
              record
            }
          })
          val markerBytes = group.iterator.map(frameBytes(_, binding)).sum
          // A group read charges the whole acknowledged prefix and needs locator response room after it.
          val locator = group.lastOption.fold(0L) { last =>
            import ClickHouseTransferRows.{Index, slot}
            val slotWidth = slot(Sequence(0)).length
            Measure.HeaderBytes + Index.length + ClickHouseTransferStage.id(key(last)).length + 2 * slotWidth + 1 + binding.hex.length
          }
          check.need(loaded + markerBytes + locator <= bounds.bytes, at, Refusal.Limit)
          check.forgetCost(r, group, config.units)
          priced(r, terminalRowsOf(r, v, related))
        }
        val exact = prices.toMap
        new ClickHouseTransfer.FrozenPlan {
          def cost(row: Record, in: FrozenRecord): IO[Cost] = IO {
            val k = key(row)
            val (digest, charge) = exact.getOrElse(k, check.refuse(k, Refusal.ManifestMismatch))
            check.need(digest == Digest.hash(encode(row)), k, Refusal.ManifestMismatch)
            charge
          }
        }
      }
    }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    check.need(position.isEmpty, key(row), Refusal.InvalidCursor)
    row match {
      case r: Record.TerminalUpload =>
        val v = values(r)
        val related = dependencies(r, v, k => stage.get(Link.Exact(k)))
        terminalRowsOf(r, v, related)
        check.forgetCost(r, markerGroup(r, stage), config.units)
      case p: Record.UploadPart =>
        val parent = stage.get(Link.Exact(headerKey(p.upload))).collect { case r: Record.TerminalUpload => r }
          .getOrElse(check.refuse(key(p), Refusal.MissingLink))
        ClickHouseUploadRows.terminalPartRow(parent, p)
      case _ => check.refuse(key(row), Refusal.InvalidRecord)
    }
    None
  }
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    if (position.nonEmpty) throw TransferFailure(Refusal.InvalidCursor, Some(Logical.TerminalUpload))
    staged(stage)
    None
  }
  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    check.need(position.isEmpty, key(row), Refusal.InvalidCursor)
    val rows = row match {
      case r: Record.TerminalUpload =>
        val v = values(r)
        terminalRowsOf(r, v, parents.fold(ClickHouseTransferUploads.installedDependencies(unit, r, v))(ClickHouseTransferUploads.installedDependencies(unit, r, v, _)))
      case p: Record.UploadPart => Vector(ClickHouseTransferUploads.installedMarker(unit, p))
      case _ => check.refuse(key(row), Refusal.InvalidRecord)
    }
    Promotion(Vector.empty, (write, _) => rows.foreach(write.put), None, Vector.empty)
  }
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], b: Bounds): Page =
    parents.fold(ClickHouseTransferUploads.page(unit, at, kind, after, b))(ClickHouseTransferUploads.page(unit, at, kind, after, b, _))
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    parents.fold(ClickHouseTransferUploads.productBlock(unit, at, obligation, offset))(ClickHouseTransferUploads.productBlock(unit, at, obligation, offset, _))
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] =
    parents.fold(ClickHouseTransferUploads.checkImportedProducts(unit, at, after, bounds, MaxAttempts))(
      ClickHouseTransferUploads.checkImportedProducts(unit, at, after, bounds, MaxAttempts, _))
}

private[clickhouse] object ClickHouseTransferUploadsImport {
  /** The Files entrance: `parents` is built for the selected directory placement and reservation, not for a database one. */
  def files(config: EngineConfig, bounds: Bounds, parents: ClickHouseTransferArchiveParents): ClickHouseTransferUploadsImport =
    new ClickHouseTransferUploadsImport(config, bounds, Some(parents))
}
