package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.*
import chronicle.storage.transfer.Manifest.*
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.mongodb.{ReadUnit, WriteUnit}

private[mongodb] final class MongoTransferArchiveImport(bounds: Bounds, placement: Option[MongoTransferArchiveFiles.Placement] = None) extends MongoTransferKindSeam with MongoTransferKindSeam.FileWindows {
  import MongoTransferKindSeam.*
  import MongoTransferArchiveImport.*
  import MongoTransferArchiveImportValues.*
  import MongoTransferArchiveNative.*

  val family = FamilyOrder.Archive
  /** A directory-placed archive has extents where the native store has blocks: the one family serves either, never both. */
  val kinds = if (placement.isEmpty) MongoTransferArchiveImport.kinds else MongoTransferArchiveImport.kinds - Kind.FileBlock + Kind.FileExtent
  val collections = Vector(Sources.collection, Revisions.collection, Heads.collection, Pieces.collection, RawStrides.collection, Ingests.collection) ++
    MongoTransferArchiveImportReceipts.collections ++ placement.fold(Vector.empty[Collection])(_ => MongoExtentRows.collections :+ MongoFilePlacement.bindingRows)
  /** The binding of the archive to its root is the layout of a directory-placed target, written before any product. */
  override val firstCopy: Option[FirstCopy] = placement.map(held => MongoTransferArchiveFiles.firstCopy(held.root))
  private val content = ContentLimits.production
  private val units = UnitBounds.production
  private val shape = Digest.hash(Vector.empty)
  private val authorityShape = new MongoTransferAuthority(Map.empty, None)
  private val staging = new MongoTransferStage(shape, kind => if (kind == Kind.User) authorityShape else this)
  private var frozenPlan = Option.empty[(WeakReference[ExportView], MongoTransferArchiveImportProof.Plan)]

  private var frozenReceipts = Option.empty[(WeakReference[ExportView], MongoTransferArchiveImportReceiptsProof.Plan)]

  def stage(row: Record): NativeRow = NativeRow(MongoTransferArchiveImportRows.stage(row), row match {
    case r: Record.Source => Vector("owner-source" -> MongoTransferStage.id(Key(Kind.Source, Vector(Part.Text(r.owner), Part.Text(r.sourceKey)))))
    case r: Record.TerminalUpload => MongoTransferArchiveImportReceipts.identity(r)
    case _ => Vector.empty
  })
  def restore(kind: Kind, native: BsonDocument): Record = MongoTransferArchiveImportRows.restore(kind, native)
  private def stageBytes(row: Record): Long = ContentRows.size(staging.document(row))
  private def frozen(source: ExportView): IO[MongoTransferArchiveImportProof.Plan] = IO.defer {
    synchronized { frozenPlan.collect { case (ref, plan) if ref.get() eq source => plan } } match {
      case Some(plan) => IO.pure(plan)
      case None => MongoTransferArchiveImportProof.prepare(source, bounds, stageBytes, placement).flatTap(plan => IO {
        synchronized { frozenPlan = Some(new WeakReference(source) -> plan) }
      })
    }
  }
  private def ownBytes(row: Record, field: ValueField, value: Value, input: FrozenRecord): IO[Bytes] = IO.defer {
    reference(value, row).fold(IO(canonical(row, field, value)(Iterator.empty))) { ref =>
      offsets(ref).toVector.traverse(input.block(field, _)).map(blocks => canonical(row, field, value)(blocks.iterator))
    }
  }
  private def stagedBytes(view: StageView, row: Record, field: ValueField, value: Value): Bytes =
    canonical(row, field, value)(reference(value, row).iterator.flatMap(offsets).map(view.block(key(row), field, _)))

  private def room(row: Record, bytes: Long): Unit = need(bytes <= bounds.bytes, row, Refusal.Limit)
  private def product(collection: Collection, doc: BsonDocument, continuation: Int = 0): Cost = {
    val bytes = ContentRows.size(doc)
    Cost(1L, collection.entries.toLong, bytes, bytes, continuationBytes = continuation)
  }
  private def product(made: MongoTransferArchiveAdmission.Measured): Cost = {
    val cost = made.cost
    Cost(cost.documents, cost.keys, cost.bsonBytes, cost.largest)
  }
  private def blocksCharge(row: Record, field: ValueField, value: Value): Long = reference(value, row).fold(0L) { ref =>
    val size = stageBytes(Record.ValueBlock(key(row), field, 0, Vector(0.toByte))) - 1L
    ref.length + offsets(ref).size * size
  }
  private def receiptCosts(input: FrozenRecord, plan: MongoTransferArchiveImportProof.Plan): IO[MongoTransferArchiveImportReceiptsProof.Plan] = IO.defer {
    val source = input.source
    synchronized { frozenReceipts.collect { case (ref, held) if ref.get() eq source => held } } match {
      case Some(held) => IO.pure(held)
      case None =>
        def windows(row: Record): Long = values(row).map((field, value) => blocksCharge(row, field, value)).sum
        MongoTransferArchiveImportReceiptsProof.prepare(plan, source, bounds, stageBytes, windows, placement.nonEmpty).flatTap(held => IO {
          synchronized { frozenReceipts = Some(new WeakReference(source) -> held) }
        })
    }
  }
  def cost(row: Record, input: FrozenRecord): IO[Cost] = frozen(input.source).flatMap { plan =>
    if (MongoTransferArchiveImportReceipts.kinds(row.kind)) receiptCosts(input, plan).flatMap { receipts =>
      receipts.cost(row, (r, field, value) => ownBytes(r, field, value, input).map(MongoTransferArchiveImportReceipts.json(r)))
    }
    else IO.defer {
      val scratch = stageBytes(row)
      val frame = encode(row).size.toLong
      room(row, frame)
      val work = row match {
        case r: Record.Source => IO {
          val doc = Sources.document(plan.sources.getOrElse(r.session, refuse(key(r), Refusal.MissingLink)))
          val revision = plan.cuts.get(RevisionId(r.session, r.revision))
          val head = revision.fold(0L)(_.envelopeStage)
          val windows = revision.fold(0L)(_.envelopeWindows)
          room(r, scratch + head + math.max(plan.owners(r.owner), windows))
          product(Sources.collection, doc, MaxPosition)
        }
        case r: Record.Revision => ownBytes(r, ValueField.Envelope, r.envelope, input).map { canonical =>
          val held = plan.cuts.getOrElse(r.id, refuse(key(r), Refusal.MissingLink))
          val origin = plan.origins(held.origin)
          val evidence = MongoTransferArchiveAdmission.CutEvidence(held.observedMessages.chain, held.observedMessages.latest, r.prefix)
          val revision = MongoTransferArchiveAdmission.revision(r, canonical, origin, held.base, held.files, evidence)
          val doc = Revisions.document(revision)
          val joins = stageBytes(origin) + held.files.iterator.map(stageBytes).sum
          val source = stageBytes(plan.sourceRows(r.id.session))
          room(r, scratch + math.max(held.messageStageBytes, math.max(joins, source + stageBytes(origin)) + held.envelopeWindows))
          product(Revisions.collection, doc, MaxPosition)
        }
        case r: Record.Origin => placement.fold(IO {
          room(r, scratch + stageBytes(plan.sourceRows(r.session)))
          Cost(0, 0, 0, 0, continuationBytes = MaxPosition)
        }) { held => IO.blocking {
          room(r, scratch + stageBytes(plan.sourceRows(r.session)))
          // The origin's extents are installed in one unit with the control's own writes: the plan before reserve
          // prices that join, from the bytes the root holds, and the unit installs only what this plan priced.
          val made = MongoTransferArchiveFiles.price(held, MongoTransferArchiveFiles.frozen(plan, r.id))
          Cost(made.documents, made.entries, made.bytes, math.min(made.bytes, ponygirls.mongodb.MongoStore.DocumentBytes.toLong), continuationBytes = MaxPosition)
        }}
        case r: Record.Message => ownBytes(r, ValueField.Message, r.message, input).map { canonical =>
          val origin = plan.origins.getOrElse(r.origin, refuse(key(r), Refusal.MissingLink))
          room(r, stageBytes(origin) + 2 * scratch + blocksCharge(r, ValueField.Message, r.message))
          product(MongoTransferArchiveAdmission.message(r, canonical, plan.epoch(r.origin, r), content, units))
        }
        case r: Record.FileBlock if placement.nonEmpty => IO.raiseError(TransferFailure(Refusal.Placement, Some(r.kind), Some(rangeOf(key(r)))))
        case r: Record.FileExtent if placement.nonEmpty => IO {
          // The readback hashes one object in one page: an object beyond what a page may hash is refused here, whole, before reserve.
          need(r.length <= placement.get.limits.read.byteWork, r, Refusal.Limit)
          room(r, scratch + stageBytes(plan.files.getOrElse(r.file, refuse(key(r), Refusal.MissingLink))))
          Cost(0, 0, 0, 0)
        }
        case r: Record.FileBlock => IO {
          val origin = plan.origins.getOrElse(r.file.origin, refuse(key(r), Refusal.MissingLink))
          val file = plan.files.getOrElse(r.file, refuse(key(r), Refusal.MissingLink))
          room(r, stageBytes(origin) + 2 * scratch + stageBytes(file))
          product(MongoTransferArchiveAdmission.fileBlock(r, plan.epoch(r.file.origin, r), file.length, content, units))
        }
        case r: Record.RecordKey => IO {
          room(r, scratch + stageBytes(plan.origins(r.origin)))
          Cost(0, 0, 0, 0)
        }
        case r: Record.RevisionFile => IO {
          room(r, scratch + plan.cuts(r.revision).envelopeStage + stageBytes(plan.files(r.origin)))
          Cost(0, 0, 0, 0)
        }
        case r: Record.File => IO {
          room(r, scratch + stageBytes(plan.origins(r.id.origin)))
          Cost(0, 0, 0, 0)
        }
        case _ => IO.raiseError(TransferFailure(Refusal.UnrepresentableStaging, Some(row.kind)))
      }
      work
    }
  }.adaptError { case f: TransferFailure if f.range.isEmpty => f.copy(kind = Some(row.kind), range = Some(rangeOf(key(row)))) }

  /** The control proves the entire collection of staged frames is the one admitted by preflight, and checks
    * its links and blocked fields independently. Repeat the ordered source/head sweep on the stage. */
  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    need(position.isEmpty, row, Refusal.InvalidCursor)
    None
  }
  def coverage(view: StageView, position: Option[Bytes]): Option[Bytes] = {
    val last = position.map { value =>
      val c = decodeCursor(Content.decoded(value.toArray))
      c.check(Kind.Source, view.binding)
      c.position.asInstanceOf[CursorPosition.Keyset].last
    }
    view.next(Kind.Source, Vector.empty, last).map { next =>
      val row = next.asInstanceOf[Record.Source]
      val target = revisionKey(Kind.Revision, RevisionId(row.session, row.revision))
      need(view.get(Link.Exact(target)).isDefined != row.tombstone, row, Refusal.MissingLink)
      utf8(encodeCursor(Cursor(Kind.Source, view.binding, CursorPosition.Keyset(key(row)))))
    }
  }

  private def exact(view: StageView, focus: Record, k: Key): Record =
    view.get(Link.Exact(k)).getOrElse(refuse(key(focus), Refusal.MissingLink))
  private def originKey(id: ArchiveOrigin): Key = archiveKey(Kind.Origin, id)
  private def fileKey(id: FileId): Key = archiveKey(Kind.File, id.origin, Part.Num(id.file))
  private def storedRevision(unit: ReadUnit, id: RevisionId, focus: Record): StoredRevision =
    revision(unit, id, new Meter(key(focus), production))
  private def sourceDoc(view: StageView, row: Record.Source): StoredSource = {
    val request = Option.unless(row.tombstone) {
      val r = exact(view, row, revisionKey(Kind.Revision, RevisionId(row.session, row.revision))).asInstanceOf[Record.Revision]
      decodedEnvelope(r, stagedBytes(view, r, ValueField.Envelope, r.envelope)).source
    }
    val published = row.published.map { id =>
      val k = Key(Kind.Generation, Vector(Part.Id(row.session), Part.Id(id)))
      pointer(row, exact(view, row, k).asInstanceOf[Record.Generation])
    }
    MongoTransferArchiveAdmission.source(row, request, published)
  }
  private def revisionDoc(unit: WriteUnit, view: StageView, row: Record.Revision, evidence: MongoTransferArchiveAdmission.CutEvidence): Unit = {
    val origin = exact(view, row, originKey(row.origin)).asInstanceOf[Record.Origin]
    val files = Vector.tabulate(row.files) { index =>
      exact(view, row, revisionKey(Kind.RevisionFile, row.id, Part.Num(index))).asInstanceOf[Record.RevisionFile]
    }
    val base = row.origin match {
      case ArchiveOrigin.Epoch(id) if row.id.revision > 1 =>
        val prior = storedRevision(unit, row.id.copy(revision = row.id.revision - 1), row)
        val name = if (prior.base == prior.revision) prior
          else storedRevision(unit, row.id.copy(revision = prior.base), row)
        if (name.epochIdentity.contains(id)) prior.base else row.id.revision
      case _ => row.id.revision
    }
    Revisions.insert(unit, MongoTransferArchiveAdmission.revision(row, stagedBytes(view, row, ValueField.Envelope, row.envelope), origin, base, files, evidence))
  }

  /** Legacy message chain and latest time are derived in bounded substeps; a continuation has no message. */
  private def promoteRevision(unit: WriteUnit, view: StageView, row: Record.Revision, position: Option[Bytes]): Promotion = {
    val evidence = row.prefix match {
      case Some(p) =>
        need(position.isEmpty, row, Refusal.InvalidCursor)
        MongoTransferArchiveAdmission.CutEvidence(p.messageChain, p.messageTime, Some(p))
      case None =>
        val state = position.fold(emptyMessages)(legacyPosition(row, _))
        if (state.count < row.messages) {
          val expected = archiveKey(Kind.Message, row.origin, Part.Num(state.count))
          val next = exact(view, row, expected).asInstanceOf[Record.Message]
          val decoded = message(next, stagedBytes(view, next, ValueField.Message, next.message))
          return Promotion(Some(legacyPosition(state.add(decoded))), Vector.empty)
        }
        need(state.count == row.messages, row, Refusal.InvalidCursor)
        MongoTransferArchiveAdmission.CutEvidence(state.chain, state.latest, None)
    }
    revisionDoc(unit, view, row, evidence)
    Finished
  }

  /** Revisions are installed before origins. Seek the imported base by its existing native primary key, at
    * most one candidate per unit. Then keep the origin as the focus while consuming its indexed children. */
  private def promoteOrigin(unit: WriteUnit, view: StageView, row: Record.Origin, position: Option[Bytes]): Promotion = {
    val (phase, coordinate, completed) = position.fold {
      row.id match {
        case ArchiveOrigin.Legacy(id) => (MessagesPhase, id.revision, 0L)
        case _: ArchiveOrigin.Epoch => (FindBase, 1, 0L)
      }
    }(originPosition(row, _))
    phase match {
      case FindBase =>
        val candidate = storedRevision(unit, RevisionId(row.session, coordinate), row)
        val epoch = row.id.asInstanceOf[ArchiveOrigin.Epoch].id
        if (candidate.epochIdentity.contains(epoch)) Promotion(Some(originPosition(MessagesPhase, coordinate, 0L)), Vector.empty)
        else {
          need(Sources.get(unit, row.session).exists(_.head > coordinate), row, Refusal.MissingLink)
          Promotion(Some(originPosition(FindBase, Math.incrementExact(coordinate), 0L)), Vector.empty)
        }
      case MessagesPhase =>
        val epoch = ContentEpoch(row.session, coordinate)
        view.next(Kind.Message, Vector(Part.Archive(row.id)), None) match {
          case Some(next: Record.Message) =>
            need(next.position == completed && completed < row.messageEnd, row, Refusal.InvalidDensity)
            val canonical = stagedBytes(view, next, ValueField.Message, next.message)
            Ingest.insert(unit, MongoTransferArchiveAdmission.message(next, canonical, epoch, content, units).rows, content)
            Promotion(Some(originPosition(MessagesPhase, coordinate, Math.incrementExact(completed))), Vector(key(next)))
          case None =>
            need(completed == row.messageEnd, row, Refusal.InvalidDensity)
            Promotion(Some(originPosition(FilesPhase, coordinate, 0L)), Vector.empty)
          case _ => refuse(key(row), Refusal.InvalidRecord)
        }
      case FilesPhase if placement.nonEmpty => installExtents(unit, view, row, coordinate, placement.get)
      case FilesPhase =>
        val epoch = ContentEpoch(row.session, coordinate)
        view.next(Kind.FileBlock, Vector(Part.Archive(row.id)), None) match {
          case Some(next: Record.FileBlock) =>
            val file = exact(view, row, fileKey(next.file)).asInstanceOf[Record.File]
            Ingest.insert(unit, MongoTransferArchiveAdmission.fileBlock(next, epoch, file.length, content, units).rows, content)
            Promotion(Some(originPosition(FilesPhase, coordinate, Math.incrementExact(completed))), Vector(key(next)))
          case None => Finished
          case _ => refuse(key(row), Refusal.InvalidRecord)
        }
      case _ => refuse(key(row), Refusal.InvalidCursor)
    }
  }

  /** The origin's bytes are in the directory: nothing is copied. The extents, the cuts and the files of this origin are
    * read from the stage and the revisions already installed, planned again from the root (no preflight object is
    * kept), and installed FIRST in this unit, with the control's own writes charged beside them. */
  private def installExtents(unit: WriteUnit, view: StageView, row: Record.Origin, base: Int, held: MongoTransferArchiveFiles.Placement): Promotion = {
    val input = MongoTransferArchiveFiles.staged(view, row, base, id => storedRevision(unit, id, row).binding)
    val doc = staging.document(row)
    val others = MongoExtentRows.Cost(4L, 4L + doc.getArray("unique").size(), ContentRows.size(doc))
    MongoTransferArchiveFiles.install(MongoTransferArchiveFiles.plan(held, input), unit, others)
    Finished
  }

  def promote(unit: WriteUnit, view: StageView, row: Record, position: Option[Bytes]): Promotion = located(row) {
    row match {
      case r: Record.Source =>
        need(position.isEmpty, row, Refusal.InvalidCursor)
        Sources.insert(unit, sourceDoc(view, r))
        Finished
      case r: Record.Revision => promoteRevision(unit, view, r, position)
      case r: Record.Origin => promoteOrigin(unit, view, r, position)
      case _: Record.RecordKey | _: Record.RevisionFile | _: Record.File =>
        need(position.isEmpty, row, Refusal.InvalidCursor)
        Finished
      case _: Record.FileExtent if placement.nonEmpty =>
        need(position.isEmpty, row, Refusal.InvalidCursor)
        Finished
      case r if MongoTransferArchiveImportReceipts.kinds(r.kind) =>
        need(position.isEmpty, row, Refusal.InvalidCursor)
        MongoTransferArchiveImportReceipts.promote(unit, view, r, (owner, field, value) =>
          MongoTransferArchiveImportReceipts.json(owner)(stagedBytes(view, owner, field, value)), placement.nonEmpty)
        Finished
      case _ => refuse(key(row), Refusal.MissingLink)
    }
  }

  // Views of the same checked head share one bounded census. A lagging view can catch up to the
  // shared frontier without restarting the walk or stepping a builder that has already finished.
  private final case class Building(snapshot: Digest, position: Long, builder: MongoTransferArchiveFiles.Readback)
  private final case class Built(position: Long, readers: MongoTransferArchiveImportReceipts.Readers, extents: Option[Vector[Record.FileExtent]])
  private var building = Option.empty[Building]
  private var built = Option.empty[Built]
  /** A verification walk starts afresh: nothing of an earlier one stands in for the directory, the extents or the census. */
  def beginWalk(): Unit = synchronized { building = None; built = None }
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] = synchronized {
    val snapshot = at.snapshot
    guard(unit, at, snapshot, placement)
    val stamp = snapshot.bytes
    def invalid(): Nothing = throw TransferFailure(Refusal.InvalidCursor)
    def cursor(position: Long): Bytes = stamp ++ ByteBuffer.allocate(java.lang.Long.BYTES).putLong(position).array().toVector
    val position = after.fold(0L) { raw =>
      if (raw.size != stamp.size + java.lang.Long.BYTES || !raw.startsWith(stamp)) invalid()
      val n = ByteBuffer.wrap(raw.drop(stamp.size).toArray).getLong
      if (n <= 0L) invalid()
      n
    }
    built.filter(_.readers.archive.prepared.snapshot == snapshot) match {
      case Some(done) =>
        if (position > done.position) invalid()
        None
      case None =>
        val pending = building.filter(_.snapshot == snapshot)
        val frontier = pending.fold(0L)(_.position)
        if (position > frontier) invalid()
        if (position < frontier) Some(cursor(frontier))
        else {
          val builder = pending.fold(new MongoTransferArchiveFiles.Readback(at, placement))(_.builder)
          building = None // An unsuccessful step cannot leave a partially advanced builder behind.
          if (builder.step(unit, at, limits)) {
            val next = Math.incrementExact(frontier)
            building = Some(Building(snapshot, next, builder))
            Some(cursor(next))
          } else {
            built = Some(Built(frontier, builder.finish(), None))
            None
          }
        }
    }
  }
  private def readers(at: ExportWitness.Target): MongoTransferArchiveImportReceipts.Readers = synchronized {
    built.map(_.readers).filter(_.archive.prepared.snapshot == at.snapshot).getOrElse(throw TransferFailure(Refusal.NotReady))
  }
  /** Files only: the independent readback of the extents, before the first of their pages, OUTSIDE any unit (it takes
    * its own, and a unit inside a unit is refused): the target's cuts are read in the control's checked unit. */
  override def preparePage(at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds)(
    held: (ReadUnit => Boolean) => IO[Boolean]): IO[Unit] = placement match {
    case Some(files) if kind == Kind.FileExtent => IO.defer {
      val content = readers(at).archive
      if (synchronized(built.exists(_.extents.nonEmpty))) IO.unit
      else {
        val cuts = Vector.newBuilder[MongoTransferArchiveExtents.RevisionCut]
        val authorized: IO[Vector[MongoTransferArchiveExtents.RevisionCut]] = files.cuts match {
          case sealedCuts: MongoTransferArchiveFiles.Cuts.Sealed => sealedCuts.read
          case MongoTransferArchiveFiles.Cuts.Target => held { unit => cuts ++= MongoTransferArchiveFiles.cuts(unit, content); true } *> IO(cuts.result())
        }
        authorized.flatMap(from => IO.blocking(MongoTransferArchiveFiles.extents(files, at, from))).flatMap { found =>
          IO(synchronized { built = built.map(_.copy(extents = Some(found))) })
        }
      }
    }
    case _ => IO.unit
  }
  /** The extents as the independent readback found them: whole records, in key order, served by cursor. */
  private def extentPage(unit: ReadUnit, at: ExportWitness.Target, after: Option[Cursor], limits: Bounds): Page = {
    readers(at)
    guard(unit, at, at.snapshot, placement)
    val all = synchronized { built.flatMap(_.extents).getOrElse(throw TransferFailure(Refusal.NotReady)) }
    val from = after.map { cursor =>
      cursor.check(Kind.FileExtent, at.snapshot)
      cursor.position match {
        case CursorPosition.Keyset(last) => last
        case _ => throw TransferFailure(Refusal.InvalidCursor, Some(Kind.FileExtent))
      }
    }
    val rest = from.fold(all)(last => all.dropWhile(extent => keyOrder.lteq(key(extent), last)))
    var bytes = 0L
    val taken = rest.take(limits.records).takeWhile { extent =>
      val size = encode(extent).size.toLong
      val fits = size <= limits.bytes - bytes
      if (fits) bytes += size
      fits
    }
    if (taken.isEmpty && rest.nonEmpty) throw TransferFailure(Refusal.Limit, Some(Kind.FileExtent), Some(rangeOf(key(rest.head))))
    Page(taken, Option.when(taken.size < rest.size)(Cursor(Kind.FileExtent, at.snapshot, CursorPosition.Keyset(key(taken.last)))))
  }
  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], limits: Bounds): Page =
    if (kind == Kind.FileExtent && placement.nonEmpty) extentPage(unit, at, after, limits)
    else {
      val held = readers(at)
      if (MongoTransferArchiveImportReceipts.kinds(kind)) held.receipts.page(unit, at, kind, after, limits)
      else held.archive.page(unit, at, kind, after, limits)
    }
  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
    val held = readers(at)
    if (MongoTransferArchiveImportReceipts.kinds(obligation.parent.kind)) held.receipts.productBlock(unit, at, obligation, offset)
    else held.archive.valueBlock(unit, at, obligation.parent, obligation.field, offset).bytes
  }
  def fileWindow(unit: ReadUnit, at: ExportWitness.Target, file: FileId, offset: Long, length: Int): Bytes =
    readers(at).archive.fileWindow(unit, at, file, offset, length)

}

private[mongodb] object MongoTransferArchiveImport {
  import MongoTransferKindSeam.Promotion
  import MongoTransferArchiveImportValues.*
  val kinds: Set[Kind] = Set(Kind.Source, Kind.Revision, Kind.Origin, Kind.Message, Kind.RecordKey, Kind.RevisionFile, Kind.File, Kind.FileBlock) ++ MongoTransferArchiveImportReceipts.kinds
  private val Finished = Promotion(None, Vector.empty)
  private val FindBase = 0
  private val MessagesPhase = 1
  private val FilesPhase = 2
  private val OriginPositionBytes = 1 + java.lang.Integer.BYTES + java.lang.Long.BYTES
  private val LegacyPositionBytes = 65
  private val MaxPosition = 128 // longest: Source coverage's encoded typed cursor
  private def originPosition(phase: Int, base: Int, completed: Long): Bytes =
    ByteBuffer.allocate(OriginPositionBytes).put(phase.toByte).putInt(base).putLong(completed).array().toVector
  private def originPosition(row: Record.Origin, bytes: Bytes): (Int, Int, Long) = {
    need(bytes.size == OriginPositionBytes, row, Refusal.InvalidCursor)
    val in = ByteBuffer.wrap(bytes.toArray)
    val phase = in.get().toInt
    val base = in.getInt()
    val completed = in.getLong()
    need(base > 0 && completed >= 0L, row, Refusal.InvalidCursor)
    (phase, base, completed)
  }
  private def legacyPosition(state: Messages): Bytes = {
    val out = ByteBuffer.allocate(LegacyPositionBytes)
    out.putInt(state.count).putLong(state.bytes).putLong(state.fragments).put(state.chain.bytes.toArray)
    state.latest match {
      case None => out.put(0.toByte); ()
      case Some(at) => out.put(1.toByte).putLong(at.getEpochSecond).putInt(at.getNano); ()
    }
    out.array().toVector
  }
  private def legacyPosition(row: Record.Revision, bytes: Bytes): Messages = {
    need(bytes.size == LegacyPositionBytes, row, Refusal.InvalidCursor)
    val in = ByteBuffer.wrap(bytes.toArray)
    val count = in.getInt()
    val length = in.getLong()
    val fragments = in.getLong()
    val chain = new Array[Byte](32)
    in.get(chain)
    val latest = in.get() match {
      case 0 => None
      case 1 => Some(Instant.ofEpochSecond(in.getLong(), in.getInt().toLong))
      case _ => MongoTransferArchiveNative.refuse(key(row), Refusal.InvalidCursor)
    }
    need(count > 0 && count <= row.messages, row, Refusal.InvalidCursor)
    Messages(count, length, fragments, Digest(chain.toVector), latest)
  }
}
