package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, EmbeddingLedger, EmbeddingSpaceDescriptor}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, CoverageStep, cover}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{EngineConfig, ReadView, StagedTable, WriteView}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestHistory, ClickHouseManifestLedger}

private[clickhouse] final class ClickHouseTransferRegistryImport(declaration: ArchiveDeclaration, config: EngineConfig,
  bounds: Bounds) extends ClickHouseTransfer.FrozenAdmission {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferRegistry as Registry
  import ClickHouseTransferRegistry.{requireKey, rangeError}
  import ClickHouseTransferRegistryBlocks as Blocks

  val family = ImportClosure.FamilyOrder.Registry
  val kinds = Registry.kinds
  val groups = Map.empty[Logical, GroupLimit]
  val tables = Vector.empty[StagedTable]
  private val declared = declaration.profiles.profiles
  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
  private val namespace = Vector(Part.Text(ledger.namespace))
  private val verifyInverse = Vector(1.toByte)
  private def adoptionKey(position: Long) = Key(Logical.Adoption, namespace :+ Part.Num(position))

  def stage(row: Record): NativeRow = ClickHouseTransferRegistryImportRows.stage(row)
  def restore(kind: Logical, native: Json): Record = ClickHouseTransferRegistryImportRows.restore(kind, native)

  /** Installing reads the focus, then each window once to assemble and once to erase. Price both complete
    * scratch frames using the staging encoder, including the parent cursor and the actual offset each time. */
  private def priceInstallingReads(row: Record, snapshot: Digest): Unit = {
    val k = key(row)
    def framed(r: Record): Long = ClickHouseTransferStage.prepare(r, snapshot, _ => this).frameBytes
    def base64Bytes(bytes: Long): Long = ((bytes + 2L) / 3L) * 4L
    val marker = Vector(0.toByte)
    val readsPerWindow = 2L
    var left = bounds.bytes - framed(row)
    // The snapshot and reservation digests have identical encoded widths. Only the base64 data length varies
    // between the marker and the real payload; neither alphabet needs JSON escaping in this frame.
    ClickHouseTransferStage.obligationsAt(snapshot, row).foreach { o =>
      requireKey(o.ref.length <= Blocks.ValueBytes, Refusal.Limit, k)
      (0L until o.ref.length by BlockBytes.toLong).foreach { offset =>
        val payload = (o.ref.length - offset).min(BlockBytes.toLong)
        val frame = framed(Record.ValueBlock(k, o.field, offset, marker)) - base64Bytes(marker.size) + base64Bytes(payload)
        requireKey(frame <= left / readsPerWindow, Refusal.Limit, k)
        left -= frame * readsPerWindow
      }
    }
  }

  private def priced(row: Record, input: FrozenRecord): IO[(Cost, Option[EmbeddingSpaceDescriptor])] = IO.defer {
    val k = key(row)
    if (blocked(row)) priceInstallingReads(row, input.source.witness.snapshot)
    Registry.measure(row, input, declared, config.units, config.maxAnswerBytes).map { (cost, space) =>
      val next = row match {
        case _: Record.Adoption => verifyInverse.size
        case _: Record.OwnerTarget => coverageCursor(input.source.witness.snapshot, k).size
        case _ if blocked(row) => verifyInverse.size
        case _ => 0
      }
      (cost.copy(continuationBytes = next), space)
    }
  }
  def cost(row: Record, input: FrozenRecord): IO[Cost] = priced(row, input).map(_._1)

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val deployment = ClickHouseTransferAuthority.deployment(declaration)
    val authority = new ClickHouseTransferAuthority(deployment, config, bounds)
    val snapshot = source.witness.snapshot
    def frame(r: Record, codec: ClickHouseTransferKindSeam): Long = ClickHouseTransferStage.prepare(r, snapshot, _ => codec).frameBytes
    val plan = new ClickHouseTransferRegistryImport.Plan(snapshot, config.maxAnswerBytes, bounds,
      priced, frame(_, this), declared)
    // Authority owns User staging and pricing. Its *primary row* is what this reverse directory census reads.
    val users = new KindAccumulator(Logical.User)
    def walk(after: Option[Cursor]): IO[Unit] = source.page(Logical.User, after).flatMap { page =>
      IO {
        page.check(Logical.User, after, source.witness.snapshot, bounds)
        page.records.foreach { r =>
          val k = key(r)
          val projection = try ClickHouseTransferAuthority.item(r, deployment.directory, config.units, config.maxAnswerBytes) catch {
            case TransferFailure(code, _, None) => rangeError(code, k)
          }
          val weight = projection.rows.find(_.kind == UserRow.kind.name).fold(rangeError(Refusal.InvalidRecord, k))(Measure.of)
          plan.user(r, weight, frame(r, authority))
          users.add(r)
        }
      } *> page.next.fold(IO.unit)(c => IO.defer(walk(Some(c))))
    }
    walk(None) *> IO {
      val actual = users.finish()
      val expected = manifest.kinds(Logical.User.ordinal)
      if (actual != expected) throw TransferFailure(Refusal.ManifestMismatch, Some(Logical.User))
      plan
    }
  }

  private def blocked(row: Record): Boolean = values(row).exists(_._2.isInstanceOf[Value.Blocked])
  private def registration(stage: StageView, row: Record): ponygirls.clickhouse.Row = {
    val k = key(row)
    def descriptor = Blocks.stagedDescriptor(row, stage)
    row match {
      case s: Record.Space =>
        val json = descriptor
        Registry.checkDeclaration(s, json, declared)
        SpaceRow.row(Registry.space(s, json))
      case p: Record.Profile =>
        val json = descriptor
        Registry.checkDeclaration(p, json, declared)
        ProfileRow.row(Registry.profile(p, json))
      case t: Record.OwnerTarget => TargetRow.row(Registry.ownerTarget(t))
      case _ => rangeError(Refusal.InvalidRecord, k)
    }
  }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    val k = key(row)
    val separate = blocked(row) || row.kind == Logical.Adoption
    if (separate && position.isEmpty) Some(verifyInverse)
    else {
      requireKey(position == Option.when(separate)(verifyInverse), Refusal.InvalidCursor, k)
      row match {
        case a: Record.Adoption =>
          val before = Option.when(a.position > 1L) {
            stage.get(Link.Exact(adoptionKey(a.position - 1L))) match {
              case Some(r: Record.Adoption) => Registry.AdoptionTail(r.position, r.id)
              case _ => rangeError(Refusal.InvalidDensity, k)
            }
          }
          Registry.nextAdoption(before, a)
          Registry.adoption(a)
        case _ => registration(stage, row)
      }
      // Forward links have already been checked on restored or previously certified frames by control.
      None
    }
  }

  private def coverageCursor(binding: Digest, last: Key): Bytes = utf8(encodeCursor(Cursor(Logical.OwnerTarget, binding, CursorPosition.Keyset(last))))
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    val previous = position.map { bytes =>
      val c = decodeCursor(Blocks.text(bytes, Key(Logical.OwnerTarget, Vector.empty)))
      c.check(Logical.OwnerTarget, stage.binding)
      c.position match {
        case CursorPosition.Keyset(k @ Key(Logical.OwnerTarget, Vector(Part.Text(_)))) => k
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(Logical.OwnerTarget))
      }
    }
    val expected = stage.next(Logical.User, Vector.empty, previous.map(_.copy(kind = Logical.User))).map(key(_).copy(kind = Logical.OwnerTarget))
    val actual = stage.next(Logical.OwnerTarget, Vector.empty, previous).map(key)
    val next = try cover(CoverageStep(Logical.OwnerTarget, previous, expected, actual)) catch {
      case e: TransferFailure => throw e.copy(range = expected.orElse(actual).map(rangeOf))
    }
    next.map(coverageCursor(stage.binding, _))
  }

  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val k = key(row)
    requireKey(position.isEmpty, Refusal.InvalidCursor, k)
    val install: WriteView => Unit = row match {
      case a: Record.Adoption =>
        val input = Registry.adoption(a)
        view => {
          val address = Registry.address(k)
          requireKey(view.get(address.kind, address.key).isEmpty, Refusal.Duplicate, k)
          ledger.on(view).adopt(input.manifest, input.source, input.at)
          val found = Registry.readAdoption(ClickHouseManifestHistory.get(view, ledger.namespace, a.position, Registry.CensusNativeBytes))
          requireKey(found.exists(r => r.place == a.position && r.adoption.manifest == input.manifest &&
            r.adoption.source == input.source && r.adoption.adoptedAt == input.at && r.document == input.manifest.json.noSpaces),
            Refusal.InvalidDensity, k)
        }
      case _ =>
        val product = registration(stage, row)
        view => {
          requireKey(view.get(product.kind, product.key).isEmpty, Refusal.Duplicate, k)
          view.put(product)
        }
    }
    // Only the focus (and control-priced focus windows) become unreferenced; no sibling is removed.
    Promotion(Vector.empty, (v, acks) => { requireKey(acks.isEmpty, Refusal.InvalidRecord, k); install(v) }, None, Vector.empty)
  }

  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], limits: Bounds): Page =
    Registry.page(unit, at, kind, after, limits)
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    Registry.productBlock(unit, at, obligation, offset)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] =
    Registry.checkProducts(unit, at, after, limits)
}

private[clickhouse] object ClickHouseTransferRegistryImport {
  import ClickHouseTransferKindSeam.{Cost, FrozenRecord}
  import ClickHouseTransferRegistry as Registry
  import ClickHouseTransferRegistry.{rangeError, requireKey}

  /** Lives only inside the ordered frozen scan. The maps are bounded by the same census that admits product
    * reads; never retain source/target handles, and never recover a table allowlist from a name prefix. */
  final class Plan(snapshot: Digest, answer: Long, bounds: Bounds,
    price: (Record, FrozenRecord) => IO[(Cost, Option[EmbeddingSpaceDescriptor])], frame: Record => Long,
    declared: Seq[chronicle.IndexProfile]) extends ClickHouseTransfer.FrozenPlan {
    private var census = (Registry.kinds + Logical.User).toVector.sortBy(_.id).map(k => k -> Registry.startCensus(k, answer)).toMap
    private var seen = Map.empty[Key, Record]
    private var userFrames = Map.empty[Key, Long]
    private var tail = Option.empty[(Registry.AdoptionTail, Long)]
    private var widths = Vector.empty[EmbeddingSpaceDescriptor]
    def user(row: Record, weight: Long, frameBytes: Long): Unit = {
      val k = key(row)
      census = census.updated(k.kind, census(k.kind).add(k, weight))
      seen = seen.updated(k, row)
      userFrames = userFrames.updated(k, frameBytes)
    }
    def cost(row: Record, input: FrozenRecord): IO[Cost] = price(row, input).map { (cost, space) =>
      val k = key(row)
      requireKey(input.source.witness.snapshot == snapshot, Refusal.SourceChanged, k)
      census = census.updated(k.kind, census(k.kind).add(k, cost.bytes))
      Registry.checkLinks(row, seen.get)
      row match {
        case a: Record.Adoption =>
          val bytes = frame(row)
          requireKey(bytes <= bounds.bytes - tail.fold(0L)(_._2), Refusal.Limit, k)
          tail = Some(Registry.nextAdoption(tail.map(_._1), a) -> bytes)
        case _: Record.OwnerTarget =>
          val user = k.copy(kind = Logical.User)
          requireKey(frame(row) <= bounds.bytes - userFrames(user), Refusal.Limit, k)
          seen = seen.updated(k, row)
        case _ => seen = seen.updated(k, row)
      }
      widths ++= space
      cost
    }
    override def finish: IO[Unit] = IO {
      seen.keysIterator.filter(_.kind == Logical.User).toVector.sorted(using keyOrder)
        .foreach(Registry.checkOwnerCoverage(_, seen.contains))
    }
    def ordinaryTables: List[StagedTable] = Registry.requiredVectorTables(widths, declared)
  }
}
