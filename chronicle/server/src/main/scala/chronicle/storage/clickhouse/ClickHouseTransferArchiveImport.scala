package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.{ExportView, ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable
import ponygirls.clickhouse.{EngineConfig, ReadView, Row, RuntimeInventory}

private[clickhouse] object ClickHouseTransferArchiveImport {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferArchiveImportPlan.*
  import ClickHouseTransferArchiveProducts.*
  import ClickHouseTransferArchiveValues.*

  val kinds: Set[Logical] = Set(Logical.Source, Logical.Revision, Logical.Origin, Logical.Message, Logical.RecordKey,
    Logical.RevisionFile, Logical.File, Logical.FileBlock, Logical.IngestReceipt)
  private val Zero = Cost(0, 0, 0, 0, 0, Vector.empty, 0, Set.empty, 0)

  // One staged RecordKey group reads the whole origin prefix. This is neither the raw frontier
  // nor the manifest-wide census: the historical Payload pair consumes eight keys in this prefix.
  private val StagedRecordKeysPerOrigin = 8

  def groups(bounds: Bounds): Map[Logical, GroupLimit] = {
    def rule(parts: Int, rows: Int): GroupLimit = GroupLimit(parts, rows, bounds.bytes)
    Map(Logical.Source -> rule(1, 1), Logical.Revision -> rule(1, 319), Logical.Origin -> rule(1, 1),
      Logical.Message -> rule(1, measuredPopulation.originMessages), Logical.RecordKey -> rule(1, StagedRecordKeysPerOrigin),
      Logical.RevisionFile -> rule(2, 319), Logical.File -> rule(1, 319), Logical.FileBlock -> rule(2, 162),
      Logical.IngestReceipt -> rule(2, 319))
  }
  private val FrameRoom = 256L // Binding, logical hash and framing; control separately prices its locators.
  private val ScratchRoom = 1024L

  final class Certified private[ClickHouseTransferArchiveImport] (priced: Map[Key, (Digest, Cost)]) extends ClickHouseTransfer.FrozenPlan {
    def cost(row: Record, source: FrozenRecord): IO[Cost] = IO {
      val k = key(row)
      val (hash, cost) = priced.getOrElse(k, refuse(k, Refusal.ManifestMismatch))
      check(k, hash == Digest.hash(encode(row)), Refusal.ManifestMismatch)
      cost
    }
  }

  /** A bounded frozen pass. The only returned state is a digest and charge per record: neither an ExportView
    * nor a restoration payload survives into the control's ordinary pricing walk. */
  def certify(manifest: SealedManifest, view: ExportView, config: EngineConfig, bounds: Bounds): IO[Certified] = IO.defer {
    val storage = StorageLimits.of(config)
    admitMeasuredManifest(manifest)
    val census = ClickHouseTransferSources.startCensus(manifest.header.placement, limits, storage.answerBytes)
    val population = new FrozenPopulation(measuredPopulation)
    val rows = mutable.LinkedHashMap.empty[Key, Record]
    val unique = mutable.HashSet.empty[NativeIdentity]
    var room = bounds.bytes
    def retain(row: Record): Unit = {
      val k = key(row)
      val encoded = encode(row).size.toLong
      val address = encodeKey(k).size.toLong
      val base64 = (encoded * 4 + 2) / 3
      // Reserve room for expansion before producing a native JSON or Base64 frame.
      val expansion = row match {
        case _: Record.FileBlock | _: Record.ValueBlock => base64
        case _ => encoded * 6L // JSON escaping can write six bytes for a single control character.
      }
      check(k, expansion + ScratchRoom + address <= room, Refusal.Limit)
      val weight = row match {
        case _: Record.ValueBlock => base64 + ScratchRoom + address
        case other =>
          val native = ClickHouseTransferArchiveImportFrames.stage(other)
          check(k, native.identities.forall(unique.add), Refusal.Duplicate)
          utf8(native.document.noSpaces).size.toLong + FrameRoom + address + 128L
      }
      check(k, weight <= room, Refusal.Limit)
      room -= weight
      check(k, rows.put(k, row).isEmpty, Refusal.Duplicate)
    }
    def scan(kind: Logical)(consume: Record => Unit): IO[Unit] = {
      def at(after: Option[Cursor]): IO[Unit] = view.page(kind, after).flatMap { page =>
        IO { page.check(kind, after, view.witness.snapshot, bounds); page.records.foreach(consume) } *>
          page.next.fold(IO.unit)(position => IO.defer(at(Some(position))))
      }
      at(None)
    }
    val all = kinds.toVector.sortBy(_.id).traverse_(k => scan(k) { row =>
      population.observe(row)
      row match {
        case r: Record.Source =>
          ClickHouseTransferSources.admitSource(census, r)
        case _ => ()
      }
      retain(row)
    })
    val selected = mutable.Set.empty[Key]
    def published: IO[Unit] = IO.defer {
      rows.valuesIterator.collect { case s: Record.Source => s }.foreach(s => s.published.foreach(id =>
        selected += ClickHouseTransferPublicationCoreValues.generationKey(s.session, id)))
      if (selected.isEmpty) IO.unit else {
        var scanned = 0
        scan(Logical.Generation) { r =>
          val k = key(r)
          scanned += 1
          check(k, scanned <= ClickHouseTransferPublicationCoreImport.CoreRows, Refusal.Limit)
          if (selected(k)) {
            val charge = encode(r).size.toLong + ScratchRoom + encodeKey(k).size
            check(k, charge <= room, Refusal.Limit)
            room -= charge
            check(k, rows.put(k, r).isEmpty, Refusal.Duplicate)
          }
        }
      }
    }
    val uploadCensus = ClickHouseTransferUploadsImportProof.frozen(view, manifest, bounds).map { uploads =>
      ClickHouseTransferUploadsImportProof.census(uploads, view.witness.snapshot, bounds)
    }
    val readArchive = all *> published *> scan(Logical.User) {
      case r: Record.User => census.owner(r.id)
      case row => refuse(key(row), Refusal.InvalidRecord)
    } *> scan(Logical.ValueBlock) {
      case b: Record.ValueBlock if kinds(b.parent.kind) => retain(b)
      case _ => ()
    }
    (view.requireUnchanged *> uploadCensus <* readArchive <* view.requireUnchanged).map { uploadProof =>
      val byGroup = rows.valuesIterator.filter(r => kinds(r.kind)).flatMap { r =>
        groups(bounds).get(r.kind).map(rule => key(r).copy(parts = key(r).parts.take(rule.prefixParts)) -> r)
      }.toVector.groupMap(_._1)(_._2)
      val input = new Input {
        def get(k: Key) = rows.get(k)
        def group(kind: Logical, prefix: Vector[Part]) = byGroup.getOrElse(Key(kind, prefix), Vector.empty)
        def block(parent: Key, field: ValueField, offset: Long) = need(ClickHouseTransferStage.blockKey(parent, field, offset)).asInstanceOf[Record.ValueBlock]
      }
      val cost = mutable.Map.empty[Key, Cost]
      val assigned = mutable.Map.empty[RevisionId, Row]
      val declared = rows.valuesIterator.collect { case s: Record.Source => s }.toVector
      rows.valuesIterator.foreach { r =>
        val k = key(r)
        // Independent source links even for export views that didn't implement validateClosure.
        links(r).foreach {
          case Link.Exact(target) if kinds(target.kind) => check(k, rows.contains(target), Refusal.MissingLink)
          case _ => ()
        }
        r match {
          case rev: Record.Revision =>
            val previous = assigned.get(RevisionId(rev.id.session, rev.id.revision - 1)).map(RevRow.value)
            val product = cut(input, source(input, rev.id.session), rev, previous, storage)
            assigned(rev.id) = product.row
            cost(k) = product.plan.cost(k, storage, additionalConsumed = 0)
          case org: Record.Origin =>
            validateOrigin(input, org, revisions(input, org.session))
            cost(k) = Zero.copy(continuationBytes = utf8(ClickHouseTransferStage.keyToken(k, view.witness.snapshot)).size)
          case r: Record.IngestReceipt =>
            val src = census.source(r.owner, r.sourceKey).getOrElse(refuse(k, Refusal.MissingLink))
            val retained = uploadProof.frameBytes + Vector(r, src).iterator.map(
              ClickHouseTransferUploadsImportProof.frameBytes(_, view.witness.snapshot)).sum
            check(k, retained <= bounds.bytes, Refusal.Limit)
            cost(k) = receipt(input, r, src, uploadProof.forReceipt(k))._3.cost(k, storage, additionalConsumed = 0)
          case _ => ()
        }
      }
      declared.foreach { s =>
        val k = key(s)
        val price = if (s.tombstone) {
          val (proof, plan) = tombstone(input, s)
          census.dead(proof, storage)
          plan
        } else {
          val all = revisions(input, s.session)
          check(k, all.size == s.revision && all.indices.forall(i => all(i).id.revision == i + 1), Refusal.InvalidDensity)
          val plan = live(input, s, assigned(all.head.id), assigned(all.last.id), assigned.apply)
          census.live(plan, storage)
          Plan(plan.inserts, plan.control)
        }
        cost(k) = price.cost(k, storage, additionalConsumed = 0)
      }
      ClickHouseTransferSources.finishCensus(census)
      new Certified(rows.iterator.collect { case (k, r) if kinds(k.kind) => k -> (Digest.hash(encode(r)) -> cost.getOrElse(k, Zero)) }.toMap)
    }
  }
}

/** Dark Archive family. Revision steps read retained wire windows; their ordinary later foci release those
  * windows, so no revision can erase a prefix that another historical cut still needs. */
private[clickhouse] final class ClickHouseTransferArchiveImport(native: RuntimeInventory, config: EngineConfig, limits: Bounds)
    extends ClickHouseTransfer.FrozenAdmission with ClickHouseTransferKindSeam.FileWindows {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferArchiveImportPlan.*
  import ClickHouseTransferArchiveProducts.*
  import ClickHouseTransferArchiveValues.*

  val family = FamilyOrder.Archive
  val kinds = ClickHouseTransferArchiveImport.kinds
  val tables = ChronicleTables.SegmentTables.toVector
  val groups = ClickHouseTransferArchiveImport.groups(limits)
  private val storage = StorageLimits.of(config)

  def stage(row: Record): NativeRow = ClickHouseTransferArchiveImportFrames.stage(row)
  def restore(kind: Logical, native: Json): Record = ClickHouseTransferArchiveImportFrames.restore(kind, native)
  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] =
    ClickHouseTransferArchiveImport.certify(manifest, source, config, limits)
  def cost(row: Record, in: FrozenRecord): IO[Cost] = IO(refuse(key(row), Refusal.NotReady))

  private final class Scratch(stage: StageView) extends Input {
    private val byKey = mutable.Map.empty[Key, Option[Record]]
    private val byPrefix = mutable.Map.empty[Key, Vector[Record]]
    def get(k: Key): Option[Record] = byKey.getOrElseUpdate(k, stage.get(Link.Exact(k)))
    def group(kind: Logical, prefix: Vector[Part]): Vector[Record] = byPrefix.getOrElseUpdate(Key(kind, prefix), {
      val result = stage.group(kind, prefix)
      result.foreach(r => byKey(key(r)) = Some(r))
      result
    })
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock =
      byKey.getOrElseUpdate(ClickHouseTransferStage.blockKey(parent, field, offset), Some(stage.block(parent, field, offset))).get.asInstanceOf[Record.ValueBlock]
  }

  private def previous(in: Input, src: Record.Source, rev: Record.Revision): Option[StoredRevision] =
    in.get(revisionKey(RevisionId(src.session, rev.id.revision - 1))).collect {
      case r: Record.Revision if r.origin == rev.origin => RevRow.value(cut(in, src, r, None, storage).row)
    }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    val k = key(row)
    check(k, position.isEmpty, Refusal.InvalidCursor)
    val in = new Scratch(stage)
    row match {
      case r: Record.Source =>
        sourcePlan(in, r, storage)
      case r: Record.Revision =>
        val src = source(in, r.id.session)
        cut(in, src, r, previous(in, src, r), storage)
      case r: Record.IngestReceipt =>
        val result = body(in, r, ValueField.Result, r.result, ClickHouseTransferArchiveImportPlan.limits.envelopeBytes)
        val answer = checked(k, Refusal.InvalidRecord)(chronicle.Wire.decode(chronicle.api.IngestReceipt.codecJson, result))
        val uploads = ClickHouseTransferUploadsImportProof.staged(stage)
        receipt(in, r, source(in, answer.sessionId), uploads.forReceipt(k))
      case _ => ()
    }
    None
  }

  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    val last = position.map { bytes =>
      val k = ClickHouseTransferStage.fromToken(new String(bytes.toArray, UTF_8), stage.binding)
      check(k, k.kind == Logical.Origin, Refusal.InvalidCursor)
      k
    }
    // Each origin proves its greatest retained cut and reverse closure. Even an empty Archive does a terminal seek.
    stage.next(Logical.Origin, Vector.empty, last).map { record =>
      val r = record.asInstanceOf[Record.Origin]
      val in = new Scratch(stage)
      validateOrigin(in, r, revisions(in, r.session))
      utf8(ClickHouseTransferStage.keyToken(key(r), stage.binding))
    }
  }

  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    val k = key(row)
    check(k, position.isEmpty, Refusal.InvalidCursor)
    val in = new Scratch(stage)
    val headers = ClickHouseTransferArchiveImportPlan.limits
    val plan = row match {
      case r: Record.Source => sourcePlan(in, r, storage)
      case r: Record.Revision =>
        val id = r.id.session
        val src = unit.get(ChronicleKinds.Src.name, ChronicleKinds.Src.key(id)).map(SrcRow.value).getOrElse(refuse(k, Refusal.MissingLink))
        val prev = Option.when(r.id.revision > 1)(unit.get(ChronicleKinds.Rev.name, RevRow.key(id, r.id.revision - 1))
          .map(RevRow.value).getOrElse(refuse(k, Refusal.MissingLink)))
        cut(in, Record.Source(id, src.owner, src.key, src.head, None, false), r, prev, storage).plan
      case r: Record.IngestReceipt =>
        val id = unit.get(ChronicleKinds.Source.name, SourceRow.key(r.owner, r.sourceKey)).map(SourceRow.source).getOrElse(refuse(k, Refusal.MissingLink))
        val value = body(in, r, ValueField.Result, r.result, headers.envelopeBytes)
        val uploads = ClickHouseTransferUploadsImportProof.staged(stage)
        Plan(Vector.empty, _ => Vector(receiptRow(r, id, value, uploads.forReceipt(k), headers.envelopeBytes)))
      case _ => empty
    }
    Promotion(plan.inserts, (write, ack) => plan.control(ack).foreach(write.put), None, Vector.empty)
  }

  // The directory contains only charged product addresses and identifies one exact head. No unit survives the call.
  private val prepared = new java.util.concurrent.atomic.AtomicReference[Option[(ExportWitness.Target, ClickHouseTransferArchiveImportRead.Prepared)]](None)
  private def reader(unit: ReadView, at: ExportWitness.Target): ClickHouseTransferArchiveImportRead.Prepared =
    prepared.get().collect { case (`at`, product) => product }.getOrElse {
      val next = ClickHouseTransferArchiveImportRead.prepare(unit, native, at, storage)
      prepared.set(Some(at -> next))
      next
    }
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page =
    reader(unit, at).page(unit, at, kind, after, bounds)
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    reader(unit, at).productBlock(unit, at, obligation, offset)
  def fileWindow(unit: ReadView, at: ExportWitness.Target, file: FileId, offset: Long, length: Int): Bytes =
    reader(unit, at).fileWindow(unit, at, file, offset, length)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] =
    reader(unit, at).checkProducts(unit, at, after, bounds)
}
