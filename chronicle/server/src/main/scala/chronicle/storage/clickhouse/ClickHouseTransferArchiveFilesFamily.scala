package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.{ExportView, ExportWitness, Refusal, Reservation, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import io.circe.Json
import java.security.MessageDigest
import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, ReadView, Row, RuntimeInventory, WriteView}

/** The dark Files branch of the ClickHouse importer's Archive family, for one archive whose upload bytes lie in a
  * directory that the successor inherits. It installs what the Files planning priced and exports what was
  * installed. It reserves, verifies, retires, serves and scans nothing and copies no byte: the controller that does
  * is a later unit, and `Bound` below is what that controller holds.
  *
  * A plan is bound to the reservation it was made for BY CONSTRUCTION: `plan` is the only way to a `Bound`, it
  * calls the Files planner itself with that reservation, and every costing, promotion and verification compares the
  * reservation it is asked about with that one before it does anything else. Nothing in a `Bound` survives a fresh
  * invocation: the controller plans again from the frozen stream and a newly borrowed root. */
private[clickhouse] object ClickHouseTransferArchiveFilesFamily {
  import ClickHouseTransferArchiveImportPlan.{Input, Plan}
  import ClickHouseTransferArchiveValues.{boundedRow, check, checked, refuse}
  import ClickHouseTransferExtentImport.DirectoryInventory
  import ClickHouseTransferFileExtentsRead.BoundReader
  import ClickHouseTransferKindSeam.*

  /** One scoped borrow of the held root: the point reader and the physical inventory come from the same lender, and
    * `requireUnchanged` is its EFFECTFUL check (it reads the source database's standing; the synchronous check of
    * `reader` reads only the disk). The borrow ends when `use` ends. */
  final case class Lent(reader: BoundReader, inventory: DirectoryInventory, requireUnchanged: IO[Unit])
  trait Lender { def borrowing[A](use: Lent => IO[A]): IO[A] }

  private val Zero = Cost(0, 0, 0, 0, 0, Vector.empty, 0, Set.empty, 0)
  /** The kinds this branch carries. FileBlock is deliberately absent: a directory archive has no wire bytes. */
  val kinds: Set[Logical] = Set(Logical.Source, Logical.Revision, Logical.Origin, Logical.Message, Logical.RecordKey,
    Logical.RevisionFile, Logical.File, Logical.FileExtent, Logical.IngestReceipt)
  def groups(bounds: Bounds): Map[Logical, GroupLimit] = {
    def rule(parts: Int, rows: Int): GroupLimit = GroupLimit(parts, rows, bounds.bytes)
    Map(Logical.Source -> rule(1, 1), Logical.Revision -> rule(1, 319), Logical.Origin -> rule(1, 1),
      Logical.Message -> rule(1, ClickHouseTransferArchiveProducts.measuredPopulation.originMessages), Logical.RecordKey -> rule(1, 8),
      Logical.RevisionFile -> rule(2, 319), Logical.File -> rule(1, 319), Logical.FileExtent -> rule(1, ClickHouseTransferExtentImport.MaxProofRows),
      Logical.IngestReceipt -> rule(2, 319))
  }

  /** Plan the Files products of the frozen archive of `reservation` from a fresh borrow, and bind the plan to it.
    * The completed walks (the sealed stream's, then the directory's) are each bracketed by the lender's effectful
    * `requireUnchanged` before the result is used. Nothing is written. */
  def plan(reservation: Reservation, manifest: SealedManifest, view: ExportView, bounds: Bounds, storage: StorageLimits,
      lender: Lender): IO[Bound] =
    lender.borrowing { lent =>
      lent.requireUnchanged *>
        ClickHouseTransferArchiveFilesPlan.plan(reservation, manifest, view, bounds, storage, lent.reader, lent.inventory) <*
        lent.requireUnchanged
    }.map(planned => new Bound(reservation, planned, storage))

  /** What the controller holds for one invocation of one reservation. */
  final class Bound private[ClickHouseTransferArchiveFilesFamily] (val reservation: Reservation,
      val planned: ClickHouseTransferArchiveFilesPlan.Planned, storage: StorageLimits) {
    val root: RootBinding = planned.prepared.root
    private val k: Key = ClickHouseTransferArchiveFiles.fileKey(Logical.FileExtent, FileId(ArchiveOrigin.Epoch(root.archive), 0), Some(0L))
    reservation.placement match {
      case Placement.Files(binding) if binding == root => ()
      case _ => refuse(k, Refusal.RootAuthority)
    }

    /** The one comparison every use of the plan starts with. */
    private[clickhouse] def same(other: Reservation): Unit = check(k, other == reservation, Refusal.WrongReservation)

    /** The ready root row and its charge. The first copy block of the controller installs it, with its own receipt,
      * whether the archive has foci or not: `coverage` cannot write and `promote` needs a row. */
    def rootProduct: Row = planned.prepared.rootProduct
    def rootCost: Cost = planned.root
    /** The installer for that block: called inside the controller's `commit` write, after `enrollmentKeys` and before
      * `record(view, Receipt(...))`, on the first copy unit only. It refuses a root row that is already there and
      * different, and a root of another binding. */
    def installRoot(view: WriteView): Unit = {
      val row = rootProduct
      check(k, view.get(row.kind, row.key).forall(_ == row), Refusal.WrongReservation)
      view.put(row)
    }
    /** The committed inverse, bracketed by the lender's standing check, at the reservation this plan was made for. */
    def verify(at: ExportWitness.Target, engine: ClickHouseEngine, native: RuntimeInventory, lender: Lender): IO[Unit] =
      IO(same(at.reservation)) *> lender.borrowing { lent =>
        lent.requireUnchanged *>
          planned.verify(at, new ClickHouseTransferFileExtentsRead(engine, native, lent.reader), lent.inventory) *> lent.requireUnchanged
      }
    /** The seam of this branch for the controller's families, valid for the borrow `reader` belongs to. */
    def family(reader: BoundReader, native: RuntimeInventory, config: EngineConfig, limits: Bounds): ClickHouseTransferArchiveFilesFamily = {
      check(k, reader.binding == root, Refusal.RootAuthority)
      new ClickHouseTransferArchiveFilesFamily(this, new ClickHouseTransferFilesDirectory(root, reader), native, config, limits, storage)
    }
    def parents(reader: BoundReader): ClickHouseTransferArchiveParents = {
      check(k, reader.binding == root, Refusal.RootAuthority)
      new FilesParents(new ClickHouseTransferFilesDirectory(root, reader), reservation.placement)
    }
  }

  /** The parents interface for a directory placement. It enters no engine: the view is the caller's. */
  final class FilesParents(directory: ClickHouseTransferFilesDirectory, val placement: Placement) extends ClickHouseTransferArchiveParents {
    def revision(unit: ReadView, id: RevisionId): Option[(Record.Revision, Vector[Record.RevisionFile])] = {
      val k = ClickHouseTransferArchiveProducts.revisionKey(id)
      unit.get(ChronicleKinds.Tombstone.name, ChronicleKinds.Tombstone.key(id.session)) match {
        case Some(_) => None
        case None =>
          boundedRow(unit, k, ChronicleKinds.Rev.name, RevRow.key(id.session, id.revision), Vector("envelope"),
            ClickHouseTransferArchiveProducts.measuredPopulation.valueBytes).map { row =>
            val cut = checked(k, Refusal.InvalidRecord)(RevRow.value(row))
            val c = row.columns
            check(k, row == RevRow.row(cut) && cut.source == id.session && cut.revision == id.revision &&
              RevRow.extent(row.key, c.s1, c.s2, c.n1) == cut.extent, Refusal.MissingLink)
            val origin = ClickHouseTransferArchiveProducts.origin(cut, Some(directory.root))
            val address = ClickHouseTransferArchiveOrder.RevisionAddress(id, "", cut.epoch, origin, cut.segments, cut.messages, cut.records,
              cut.files.map(_.bytes).toVector)
            val state = directory.state(unit, k, cut)
            val limit = ClickHouseTransferArchiveProducts.measuredPopulation.valueBytes
            ClickHouseTransferArchiveProducts.portableRevision(address, cut, state, limit) ->
              cut.files.indices.map(ClickHouseTransferArchiveProducts.portableFile(address, cut, _)).toVector
          }
      }
    }
  }

  /** The committed uploads of the stream, as the Store family's frozen pass reads them, without its placement guard:
    * a directory archive's receipts bind to the same terminal upload rows. */
  private[clickhouse] def committedUploads(view: ExportView, manifest: SealedManifest, bounds: Bounds): IO[ClickHouseTransferUploadsImportProof.Census] = IO.defer {
    import ClickHouseTransferUploadsImportProof.{MaxAttempts, census, scan}
    import ClickHouseTransferUploadsChecks as ck
    val summary = manifest.kinds(Logical.TerminalUpload.ordinal)
    ck.census(Logical.TerminalUpload, summary.ranges)
    check(Key(Logical.TerminalUpload, Vector.empty), summary.count <= MaxAttempts, Refusal.Limit)
    val rows = Vector.newBuilder[Record.TerminalUpload]
    val proof = new KindAccumulator(Logical.TerminalUpload)
    var count = 0
    val read = if (summary.count == 0L) IO.unit else scan(view, Logical.TerminalUpload, bounds) {
      case r: Record.TerminalUpload =>
        ck.need(count.toLong < summary.count, key(r), Refusal.ManifestMismatch)
        ck.charge(r)
        rows += r
        proof.add(r)
        count += 1
      case other => ck.refuse(key(other), Refusal.InvalidRecord)
    }
    read *> IO {
      if (proof.finish() != summary) throw TransferFailure(Refusal.ManifestMismatch, Some(Logical.TerminalUpload))
      census(rows.result(), view.witness.snapshot, bounds)
    }
  }
}

private[clickhouse] final class ClickHouseTransferArchiveFilesFamily private[clickhouse] (
    bound: ClickHouseTransferArchiveFilesFamily.Bound, directory: ClickHouseTransferFilesDirectory, native: RuntimeInventory,
    config: EngineConfig, limits: Bounds, storage: StorageLimits)
    extends ClickHouseTransfer.FrozenAdmission with ClickHouseTransferKindSeam.FileWindows {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferArchiveFilesFamily.*
  import ClickHouseTransferArchiveImportPlan.{Input, Plan, receipt, revisions, source as sourceOf, tombstone, validateOrigin, live, body}
  import ClickHouseTransferArchiveValues.{check, checked, refuse, restored}
  import ClickHouseTransferArchiveProducts.*

  val family = FamilyOrder.Archive
  val kinds = ClickHouseTransferArchiveFilesFamily.kinds
  val tables = ChronicleTables.SegmentTables.toVector
  val groups = ClickHouseTransferArchiveFilesFamily.groups(limits)
  private val root = bound.root
  private val planned = bound.planned
  private val headers = ClickHouseTransferArchiveImportPlan.limits
  private val rootKey: Option[RootBinding] = Some(root)
  private val witness = Key(Logical.FileExtent, Vector.empty)

  /** The scratch frame of a Files revision holds the compact continuation of its hash, never the pending bytes of the
    * unfinished block: those are bytes of a file in the directory, and the whole state is rebuilt for each revision from
    * the directory by this invocation's plan (`Prepared.continuations`). A restore under a fresh plan from the same
    * sealed source and a newly lent root gives the same record; under any other plan it gives none. */
  def stage(row: Record): NativeRow = ClickHouseTransferArchiveImportFrames.stageFiles(row, continuation)
  def restore(kind: Logical, native: Json): Record = ClickHouseTransferArchiveImportFrames.restoreFiles(kind, native, continuation)
  private def continuation(id: RevisionId): Option[Bytes] =
    planned.prepared.continuations.getOrElse(id, refuse(revisionKey(id), Refusal.MissingLink))
  def cost(row: Record, in: FrozenRecord): IO[Cost] = IO(refuse(key(row), Refusal.NotReady))

  // ---- costing: the frozen stream priced once, before any stage is named ----

  private final class Certified(priced: Map[Key, (Digest, Cost)], reservation: Reservation) extends ClickHouseTransfer.FrozenPlan {
    def cost(row: Record, in: FrozenRecord): IO[Cost] = IO {
      bound.same(reservation)
      check(key(row), in.source.witness == ExportWitness.Source(reservation.frozen), Refusal.SourceChanged)
      val k = key(row)
      val (hash, price) = priced.getOrElse(k, refuse(k, Refusal.ManifestMismatch))
      check(k, hash == Digest.hash(encode(row)), Refusal.ManifestMismatch)
      price
    }
  }

  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    bound.same(bound.reservation)
    bound.reservation.matches(manifest)
    check(witness, source.witness == ExportWitness.Source(bound.reservation.frozen), Refusal.SourceChanged)
    val census = ClickHouseTransferSources.startCensusFiles(root, headers, storage.answerBytes)
    val held = mutable.LinkedHashMap.empty[Key, Record]
    val digests = mutable.LinkedHashMap.empty[Key, Digest]
    var room = limits.bytes
    def retain(row: Record): Unit = {
      val k = key(row)
      val charge = encode(row).size.toLong * 2L + 1024L + encodeKey(k).size
      check(k, charge <= room, Refusal.Limit)
      room -= charge
      check(k, held.put(k, row).isEmpty, Refusal.Duplicate)
    }
    def scan(kind: Logical)(consume: Record => Unit): IO[Unit] = {
      def at(after: Option[Cursor]): IO[Unit] = source.page(kind, after).flatMap { page =>
        IO { page.check(kind, after, source.witness.snapshot, limits); page.records.foreach(consume) } *>
          page.next.fold(IO.unit)(next => IO.defer(at(Some(next))))
      }
      at(None)
    }
    val all = kinds.toVector.sortBy(_.id).traverse_(kind => scan(kind) { row =>
      val k = key(row)
      check(k, digests.put(k, Digest.hash(encode(row))).isEmpty, Refusal.Duplicate)
      row match {
        case s: Record.Source => ClickHouseTransferSources.admitSource(census, s); retain(s)
        case r @ (_: Record.Revision | _: Record.IngestReceipt) => retain(r)
        case _ => ()
      }
    })
    val published: IO[Unit] = IO.defer {
      val selected = held.valuesIterator.collect { case s: Record.Source => s }.flatMap(s =>
        s.published.map(id => ClickHouseTransferPublicationCoreValues.generationKey(s.session, id))).toSet
      if (selected.isEmpty) IO.unit else scan(Logical.Generation) { r => if (selected(key(r))) retain(r) }
    }
    val blocks = scan(Logical.ValueBlock) {
      case b: Record.ValueBlock if b.parent.kind == Logical.Revision || b.parent.kind == Logical.IngestReceipt => retain(b)
      case _ => ()
    }
    val users = scan(Logical.User) {
      case r: Record.User => census.owner(r.id)
      case row => refuse(key(row), Refusal.InvalidRecord)
    }
    val uploads = ClickHouseTransferArchiveFilesFamily.committedUploads(source, manifest, limits)
    (source.requireUnchanged *> uploads <* (all *> published *> users *> blocks) <* source.requireUnchanged).map { uploadProof =>
      val input: Input = new Input {
        def get(k: Key) = held.get(k)
        def group(kind: Logical, prefix: Vector[Part]) = held.valuesIterator.filter(r => r.kind == kind && key(r).parts.startsWith(prefix)).toVector
        def block(parent: Key, field: ValueField, offset: Long) =
          need(ClickHouseTransferStage.blockKey(parent, field, offset)).asInstanceOf[Record.ValueBlock]
      }
      val price = mutable.Map.empty[Key, Cost]
      held.valuesIterator.foreach {
        case rev: Record.Revision =>
          val k = key(rev)
          price(k) = planned.revisions.getOrElse(rev.id, refuse(k, Refusal.MissingLink))
        case r: Record.IngestReceipt =>
          val k = key(r)
          val src = census.source(r.owner, r.sourceKey).getOrElse(refuse(k, Refusal.MissingLink))
          price(k) = receipt(input, r, src, uploadProof.forReceipt(k))._3.cost(k, storage, additionalConsumed = 0)
        case _ => ()
      }
      held.valuesIterator.collect { case s: Record.Source => s }.foreach { s =>
        val k = key(s)
        val plan = if (s.tombstone) {
          val (proof, p) = tombstone(input, s)
          census.dead(proof, storage)
          p
        } else {
          val live = sourceLive(input, s)
          census.live(live, storage)
          Plan(live.inserts, live.control)
        }
        price(k) = plan.cost(k, storage, additionalConsumed = 0)
      }
      ClickHouseTransferSources.finishCensus(census)
      new Certified(digests.iterator.map((k, d) => k -> (d -> price.getOrElse(k, Zero))).toMap, bound.reservation)
    }
  }

  private def sourceLive(in: Input, s: Record.Source): ClickHouseTransferSources.LivePlan = {
    val k = key(s)
    val all = revisions(in, s.session)
    check(k, all.size == s.revision && all.indices.forall(i => all(i).id.revision == i + 1), Refusal.InvalidDensity)
    def row(id: RevisionId) = planned.prepared.revisions.getOrElse(id, refuse(k, Refusal.MissingLink)).row
    live(in, s, row(all.head.id), row(all.last.id), id => row(id), rootKey)
  }
  private def sourcePlan(in: Input, s: Record.Source): Plan =
    if (s.tombstone) tombstone(in, s)._2
    else { val p = sourceLive(in, s); Plan(p.inserts, p.control) }

  // ---- the seam over scratch frames ----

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
  private def bind(stage: StageView): Unit = check(witness, stage.binding == bound.reservation.binding, Refusal.WrongReservation)

  /** The staged revision must be exactly what the plan priced: same source, binding, origin, counts and files. */
  private def revisionPlan(r: Record.Revision): ClickHouseTransferArchiveImportPlan.Cut = {
    val k = key(r)
    val cut = planned.prepared.revisions.getOrElse(r.id, refuse(k, Refusal.MissingLink))
    val v = RevRow.value(cut.row)
    check(k, v.source == r.id.session && v.revision == r.id.revision && v.binding == r.binding && v.messages == r.messages &&
      v.files.size == r.files && origin(v, rootKey) == r.origin && r.prefix.forall(p => p.rawBytes == v.files.head.bytes && p.messageCount == v.messages),
      Refusal.MissingLink)
    restored(k, r.envelope, v.envelope, headers.envelopeBytes)
    cut
  }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    bind(stage)
    val k = key(row)
    check(k, position.isEmpty, Refusal.InvalidCursor)
    val in = new Scratch(stage)
    row match {
      case r: Record.Source => sourcePlan(in, r)
      case r: Record.Revision => revisionPlan(r)
      case r: Record.FileExtent => check(k, r.root == root, Refusal.RootAuthority)
      case r: Record.IngestReceipt =>
        val result = body(in, r, ValueField.Result, r.result, headers.envelopeBytes)
        val answer = checked(k, Refusal.InvalidRecord)(chronicle.Wire.decode(chronicle.api.IngestReceipt.codecJson, result))
        val uploads = ClickHouseTransferUploadsImportProof.staged(stage)
        receipt(in, r, sourceOf(in, answer.sessionId), uploads.forReceipt(k))
      case _ => ()
    }
    None
  }

  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    bind(stage)
    val last = position.map { bytes =>
      val k = ClickHouseTransferStage.fromToken(new String(bytes.toArray, UTF_8), stage.binding)
      check(k, k.kind == Logical.Origin, Refusal.InvalidCursor)
      k
    }
    stage.next(Logical.Origin, Vector.empty, last).map { record =>
      val r = record.asInstanceOf[Record.Origin]
      val in = new Scratch(stage)
      validateOrigin(in, r, revisions(in, r.session))
      utf8(ClickHouseTransferStage.keyToken(key(r), stage.binding))
    }
  }

  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    bind(stage)
    val k = key(row)
    check(k, position.isEmpty, Refusal.InvalidCursor)
    val in = new Scratch(stage)
    val plan: Plan = row match {
      case r: Record.Source =>
        check(k, unit.get(ChronicleKinds.User.name, ChronicleKinds.User.key(r.owner)).nonEmpty, Refusal.MissingLink)
        sourcePlan(in, r)
      case r: Record.Revision =>
        // The root is installed before any revision, the source before its revisions, each revision after its predecessor.
        check(k, unit.get(ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey).contains(bound.rootProduct), Refusal.MissingLink)
        check(k, unit.get(ChronicleKinds.Src.name, ChronicleKinds.Src.key(r.id.session)).nonEmpty, Refusal.MissingLink)
        if (r.id.revision > 1) {
          val before = RevisionId(r.id.session, r.id.revision - 1)
          check(k, unit.get(ChronicleKinds.Rev.name, RevRow.key(before.session, before.revision))
            .contains(planned.prepared.revisions.getOrElse(before, refuse(k, Refusal.MissingLink)).row), Refusal.MissingLink)
        }
        revisionPlan(r).plan
      case r: Record.IngestReceipt =>
        val id = unit.get(ChronicleKinds.Source.name, SourceRow.key(r.owner, r.sourceKey)).map(SourceRow.source).getOrElse(refuse(k, Refusal.MissingLink))
        val value = body(in, r, ValueField.Result, r.result, headers.envelopeBytes)
        val uploads = ClickHouseTransferUploadsImportProof.staged(stage)
        Plan(Vector.empty, _ => Vector(receiptRow(r, id, value, uploads.forReceipt(k), headers.envelopeBytes)))
      case _ => ClickHouseTransferArchiveImportPlan.empty
    }
    Promotion(plan.inserts, (write, ack) => {
      // Only what the control actually acknowledged is published: the sized stage name of `Plan.cost` never is, and no
      // segment or head names a stage that does not hold exactly the rows this plan staged.
      check(k, ack.forall(a => a.id != ClickHouseTransferRows.SizedStage), Refusal.InvalidRecord)
      check(k, ack.size == plan.inserts.size, Refusal.MissingLink)
      ack.zip(plan.inserts).foreach { (a, i) =>
        check(k, write.staged(i.table, i.namespace, i.source, a.id, 0L, i.rows.size + 1).map(_.ordinal) == i.rows.map(_.ordinal), Refusal.MissingLink)
      }
      plan.control(ack).foreach { r =>
        check(k, write.get(r.kind, r.key).isEmpty, Refusal.Duplicate)
        write.put(r)
      }
    }, None, Vector.empty)
  }

  // ---- the readback ----

  private val prepared = new java.util.concurrent.atomic.AtomicReference[Option[(ExportWitness.Target, ClickHouseTransferArchiveImportRead.Prepared)]](None)
  private def reader(unit: ReadView, at: ExportWitness.Target): ClickHouseTransferArchiveImportRead.Prepared = {
    bound.same(at.reservation)
    prepared.get().collect { case (`at`, product) => product }.getOrElse {
      val next = ClickHouseTransferArchiveImportRead.prepare(unit, native, at, storage, Some(directory))
      prepared.set(Some(at -> next))
      next
    }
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

/** The Files form of the Store family's independent byte and message folds: every byte of a cut's file is read from the
  * directory through authenticated windows, never from a stage, and the resumable state is rebuilt from them. */
private[clickhouse] object ClickHouseTransferArchiveFilesChecks {
  import ClickHouseTransferArchiveOrder.*
  import ClickHouseTransferArchiveProducts.*
  import ClickHouseTransferArchiveValues.*

  def revision(reader: ClickHouseTransferArchiveRead, d: ClickHouseTransferFilesDirectory, view: ReadView, address: RevisionAddress,
      origin: OriginAddress, maxBytes: Long, maxLineBytes: Int, maxValueBytes: Long): Unit = {
    val at = revisionKey(address.id)
    val cut = reader.cut(view, address)
    val greatest = if (address == origin.head) cut else reader.cut(view, origin.head)
    val logical = reader.revisionRecord(view, address, cut)
    check(at, cut.files.map(_.path) == greatest.files.map(_.path) && address.segments <= origin.segments.size, Refusal.MissingLink)
    val files = cut.files.indices.map(reader.revisionFile(address, cut, _)).toVector
    val bytes = files.foldLeft(0L) { (n, file) =>
      check(at, file.prefix.length <= maxBytes - n, Refusal.Limit)
      n + file.prefix.length
    }
    check(at, cut.messageBytes >= 0 && cut.messageBytes <= maxBytes - bytes, Refusal.Limit)
    val held = origin.segments.take(address.segments)
    val chain = held.foldLeft(MessageCut.empty) { (before, s) =>
      reader.messageCoverage(view, origin, s)
      if (address.origin.isInstanceOf[ArchiveOrigin.Epoch]) reader.recordCoverage(view, origin, s)
      val (fragmentCount, fragments) = reader.fragmentRows(view, origin, s)
      val fragmentKey = Key(Logical.Message, Vector(Part.Archive(address.origin), Part.Num(s.first.toLong)))
      var position = 0L
      val result = (s.first until Math.addExact(s.first, s.messages)).foldLeft(before) { (count, index) =>
        val (_, product, _) = reader.message(view, origin, s, index)
        check(at, count.count == index && product.bytes <= cut.messageBytes - count.bytes, Refusal.InvalidDensity)
        product.fragments(position).foreach { expected =>
          check(fragmentKey, fragments.hasNext && fragments.next() == expected, Refusal.InvalidDensity)
          position += 1
        }
        count.append(product.message, product.bytes)
      }
      check(fragmentKey, position == fragmentCount && !fragments.hasNext, Refusal.InvalidDensity)
      result
    }
    check(at, chain.count == address.messages, Refusal.InvalidDensity)
    val nativeKeys = logical.origin match {
      case _: ArchiveOrigin.Legacy => Iterator.empty.buffered
      case _: ArchiveOrigin.Epoch => held.iterator.flatMap(reader.keys(view, origin, _, None)).buffered
    }
    val aggregate = java.security.MessageDigest.getInstance("SHA-256")
    val sha = Option.when(RevRow.rawEncoding(cut.rawState)._2.nonEmpty)(chronicle.ResumableSha256())
    var count = 0
    files.foreach { file =>
      val fileKey = chronicle.storage.transfer.Manifest.key(file)
      val length = file.prefix.length
      val proof = new ByteCheck(file.prefix)
      var lf = length == 0
      val windows = Iterator.unfold(0L) { offset =>
        Option.when(offset < length) {
          val take = (length - offset).min(BlockBytes.toLong).toInt
          val part = d.window(view, fileKey, cut, file.file, offset, take)
          proof.block(offset, part)
          val data = part.toArray
          aggregate.update(data)
          sha.foreach(_.update(data))
          lf = data.last == '\n'.toByte
          part -> (offset + take)
        }
      }
      ClickHouseTransferArchiveFiles.recordDigests(at, windows, maxLineBytes).foreach { keys =>
        if (sha.nonEmpty) keys.foreach { h =>
          check(at, nativeKeys.hasNext && nativeKeys.next() == Record.RecordKey(logical.origin, count, h), Refusal.InvalidDensity)
        }
        count = Math.incrementExact(count)
      }
      check(fileKey, sha.isEmpty || lf, Refusal.InvalidBytes)
      proof.finish()
    }
    check(at, !nativeKeys.hasNext && count == cut.records, Refusal.InvalidDensity)
    val rebuilt = RevRow.value(revisionRow(logical, cut.envelope, Option.when(sha.isEmpty)(address.epoch), address.segments, files, chain,
      RawCut(count, Digest(aggregate.digest().toVector), sha.map(_.state.toVector)), maxValueBytes))
    check(at, rebuilt.copy(rawState = RevRow.packedRaw(d.root, sha.map(ClickHouseFilePlacement.midstate))) == cut, Refusal.InvalidBytes)
  }

  /** Every object, owner and span row the heads' cuts name and no other, and the ready root. */
  def complement(reader: ClickHouseTransferArchiveRead, d: ClickHouseTransferFilesDirectory, view: ReadView, catalogue: Catalogue): Unit = {
    val named = catalogue.origins.valuesIterator.flatMap { o =>
      val cut = reader.cut(view, o.head)
      cut.files.indices.map { file =>
        (cut.source, cut.epoch, file, d.extents(view, ClickHouseTransferArchiveFiles.fileKey(Logical.FileExtent, FileId(o.head.origin, file)), cut, file))
      }
    }.toVector
    d.complement(view, Key(Logical.FileExtent, Vector.empty), named)
  }
}
