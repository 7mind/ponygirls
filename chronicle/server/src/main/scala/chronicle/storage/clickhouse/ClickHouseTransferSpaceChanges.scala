package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{AnswerTooLarge, EngineConfig, ReadView, StagedTable}

private[clickhouse] final class ClickHouseTransferSpaceChanges(config: EngineConfig, bounds: Bounds)
  extends ClickHouseTransfer.FrozenAdmission {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferSpaceChangesRows.*
  import ClickHouseTransferSpaceChangesRead as Readback

  val family = FamilyOrder.Registry
  val kinds: Set[Logical] = Set(logical)
  val groups = Map.empty[Logical, GroupLimit]
  val tables = Vector.empty[StagedTable]
  export ClickHouseTransferSpaceChangesRows.{stage, restore}

  private def profileKey(r: Record.SpaceChange) = Key(Logical.Profile, Vector(Part.Text(r.profile)))
  private def spaceKey(id: String) = Key(Logical.Space, Vector(Part.Text(id)))
  private def checkBinding(r: Record.SpaceChange, actual: String): Unit =
    requireAt(actual == r.space, Refusal.InvalidRecord, key(r))

  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO(throw TransferFailure(Refusal.InvalidRecord, Some(row.kind), Some(rangeOf(key(row)))))

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val snapshot = source.witness.snapshot
    val census = new Readback.Census(config.maxAnswerBytes)
    def walk[A](kind: Logical)(fact: Record => A): IO[Map[Key, A]] = {
      val acc = new KindAccumulator(kind)
      def more(after: Option[Cursor], found: Map[Key, A]): IO[Map[Key, A]] = source.page(kind, after).flatMap { page =>
        IO {
          page.check(kind, after, snapshot, bounds)
          page.records.foldLeft(found) { (facts, row) =>
            val k = key(row)
            if (facts.size >= ClickHouseTransferRegistry.CensusRows) throw TransferFailure(Refusal.Limit, Some(kind), Some(rangeOf(k)))
            acc.add(row)
            facts.updated(k, fact(row))
          }
        }.flatMap { facts => page.next match {
          case Some(c) => IO.defer(more(Some(c), facts))
          case None => IO {
            if (acc.finish() != manifest.kinds(kind.ordinal)) throw TransferFailure(Refusal.ManifestMismatch, Some(kind))
            facts
          }
        }}
      }
      if (manifest.kinds(logical.ordinal).count == 0L) IO.pure(Map.empty) else more(None, Map.empty)
    }
    def parentFrame(row: Record): Long = {
      import ClickHouseTransferStage.{Frame, given}
      // A frame's two digests have identical, fixed-width JSON encodings; price the real native parent payload.
      val parent = ClickHouseTransferRegistryImportRows.stage(row)
      utf8(ClickHouseTransferRows.pack(Frame(snapshot.hex, snapshot.hex, parent.document))).size.toLong
    }
    for {
      spaces <- walk(Logical.Space)(parentFrame)
      profiles <- walk(Logical.Profile) {
        case p: Record.Profile =>
          // Keep only bindings to bounded, actually registered space keys in the frozen facts.
          spaces.get(spaceKey(p.space)).map(p.space -> _) -> parentFrame(p)
        case _ => invalid(Refusal.InvalidRecord)
      }
    } yield new ClickHouseTransfer.FrozenPlan {
      private var previous = 0L
      def cost(row: Record, input: FrozenRecord): IO[Cost] = IO {
        val r = change(row)
        val k = key(r)
        requireAt(input.source.witness.snapshot == snapshot, Refusal.SourceChanged, k)
        requireAt(r.id > previous, Refusal.InvalidRecord, k)
        val held = product(r)
        val bytes = Measure.of(held)
        val line = RawFiles.maxControlLine(held)
        census.add(k, bytes)
        val (registered, profileBytes) = profiles.getOrElse(profileKey(r), refuse(Refusal.MissingLink, k))
        val (space, spaceBytes) = registered.getOrElse(refuse(Refusal.MissingLink, k))
        checkBinding(r, space)
        val frame = ClickHouseTransferStage.prepare(r, snapshot, _ => ClickHouseTransferSpaceChanges.this).frameBytes
        requireAt(frame <= Readback.MaxRowBytes && frame <= bounds.bytes - profileBytes - spaceBytes &&
          line <= Readback.MaxRowBytes.min(config.units.rowJson.toLong) && bytes <= config.units.bytes - Measure.HeaderBytes &&
          config.units.rows >= 2, Refusal.Limit, k)
        previous = r.id
        Cost(1L, bytes, line, 0L, 0L, Vector.empty, 0, Set.empty, additionalConsumed = 0)
      }
    }
  }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    val r = change(row)
    val k = key(r)
    requireAt(position.isEmpty, Refusal.InvalidCursor, k)
    stage.get(Link.Exact(profileKey(r))) match {
      case Some(p: Record.Profile) if p.id == r.profile => checkBinding(r, p.space)
      case _ => refuse(Refusal.MissingLink, k)
    }
    stage.get(Link.Exact(spaceKey(r.space))) match {
      case Some(s: Record.Space) if s.id == r.space => None
      case _ => refuse(Refusal.MissingLink, k)
    }
  }

  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    // There are no secondary keys or value windows; the ordered seal covers the entire staged kind.
    if (position.nonEmpty) invalid(Refusal.InvalidCursor)
    None
  }

  private def checkInstalled(unit: ReadView, r: Record.SpaceChange): Unit = {
    val k = key(r)
    def parent(codec: Kind, id: String) = try unit.get(codec.name, codec.key(id)).getOrElse(refuse(Refusal.MissingLink, k))
      catch { case _: AnswerTooLarge => refuse(Refusal.Limit, k) }
    val profileRow = parent(ProfileRow.kind, r.profile)
    val profile = checked(k)(ProfileRow.checked(profileRow))
    requireAt(profile.profile == r.profile, Refusal.InvalidRecord, k)
    checkBinding(r, profile.space)
    val spaceRow = parent(SpaceRow.kind, r.space)
    val space = checked(k)(SpaceRow.checked(spaceRow))
    requireAt(space.id == r.space, Refusal.InvalidRecord, k)
  }

  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val r = change(row)
    val k = key(r)
    requireAt(position.isEmpty, Refusal.InvalidCursor, k)
    checkInstalled(unit, r)
    val held = product(r)
    Promotion(Vector.empty, (v, acks) => {
      requireAt(acks.isEmpty, Refusal.InvalidRecord, k)
      requireAt(v.get(held.kind, held.key).isEmpty, Refusal.Duplicate, k)
      v.put(held)
    }, None, Vector.empty)
  }

  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], limits: Bounds): Page =
    Readback.page(unit, at, kind, after, limits)
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    refuse(Refusal.InvalidBytes, obligation.parent)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] = {
    if (after.nonEmpty) invalid(Refusal.InvalidCursor)
    Readback.check(unit, at)
    None
  }
}
