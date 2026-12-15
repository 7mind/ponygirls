package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{StorageFailure, StorageFailureClass}
import chronicle.storage.files.{BoundedBlocks, ByteFailure, Candidate, CandidatePage, Cursor as DiskCursor, ImmutableBytes, ObjectId, Prepared, RootBinding, Shard, WriterToken}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import ponygirls.mongodb.{MongoStore, ReadUnit, WriteUnit}
import scala.collection.mutable
import MongoTransferArchiveExtents.{RevisionCut, RootBorrow, Witness}
import MongoTransferExtentImport.{Cut, CutFile, DirectoryRefusal, ImportLimits, Input, Inventory}

/** The Files branch of the Archive family: an archive whose upload bytes lie in a directory. The family copies no byte.
  * It takes the frozen source's file records and ordered extents, plans them against the borrowed root before reserve
  * ([[MongoTransferExtentImport.plan]]), installs the native extent products in the origin's own promotion unit
  * (`Plan.install` first in it), and on readback proves the target's extents against the real paged inventory of the
  * same root. A transfer erases, drains and copies nothing: an object that no extent owns vetoes the admission. */
private[mongodb] object MongoTransferArchiveFiles {
  private val focus = Key(Kind.FileExtent, Vector.empty)

  /** A refusal of this branch. Its range is the extents' own, so that a family's re-keying of a refusal that names no
    * range (to the record whose cost it was computing) leaves it alone. */
  def refusal(code: Refusal): TransferFailure = TransferFailure(code, Some(Kind.FileExtent), Some(rangeOf(focus)))

  private def directoryRefusal(found: DirectoryRefusal): TransferFailure = {
    val code = found.reason match {
      case DirectoryRefusal.Reason.Surplus => Refusal.UnnamedErasePending // the refusal the source's freeze gives for the same condition
      case DirectoryRefusal.Reason.Absent => Refusal.MissingLink
      case _ => Refusal.RootAuthority // an inventory that is not a listing of this root
    }
    val typed = refusal(code)
    typed.initCause(found)
    typed
  }

  /** Every call into the importer, the root or the store from this branch ends in a typed refusal with a range. */
  def boundary[A](body: => A): A = try body catch {
    case found: DirectoryRefusal => throw directoryRefusal(found)
    case failed: TransferFailure if failed.range.isEmpty => throw failed.copy(range = Some(rangeOf(Key(failed.kind.getOrElse(Kind.FileExtent), Vector.empty))))
    case _: ByteFailure.Binding => throw refusal(Refusal.RootAuthority)
    case _: ByteFailure => throw refusal(Refusal.InvalidBytes)
    case failed: StorageFailure if failed.failureClass == StorageFailureClass.UnitTooLarge => throw refusal(Refusal.Limit)
  }

  /** Where the revision cuts of the independent readback come from. A cut that the target defines authorizes itself. */
  sealed trait Cuts
  object Cuts {
    /** The target's own revision rows ([[cuts]]): for the family's own cases only, never a control's. */
    case object Target extends Cuts
    /** The control's: the cuts the sealed source authorizes, read again through the command's loan on every resume, and the
      * control's own check of the target's standing at every snapshot the readback takes (reservation, anchor, head with its nonce). */
    final class Sealed(val read: IO[Vector[RevisionCut]], val bind: (ReadUnit, ExportWitness.Target) => Unit) extends Cuts
  }

  /** What the branch holds, for the lifetime of the caller's borrow: the root the archive is bound to, the target's
    * store (for the independent readback), the lent point reads, the real paged inventory of the same root and the
    * stated limits. Build it inside the borrow's scope and drop it with the borrow: every read through it fails after
    * the borrow ends. Nothing here opens a pathname, takes a lock or writes to the directory. */
  final class Placement(val root: RootBinding, val store: MongoStore, val borrow: RootBorrow, val inventory: Inventory, val limits: ImportLimits, val cuts: Cuts) {
    /** The family's own cases, which have no control and no source: the readback takes the cuts of the target's own revision rows. */
    def this(root: RootBinding, store: MongoStore, borrow: RootBorrow, inventory: Inventory, limits: ImportLimits) = this(root, store, borrow, inventory, limits, Cuts.Target)
    if (borrow.binding != root) throw refusal(Refusal.RootAuthority)

    private val bytes: ImmutableBytes = new ImmutableBytes {
      private def readOnly: Nothing = throw ByteFailure.Invalid("the transfer's borrowed root is read only")
      def withStaging[A](token: WriterToken)(body: => A): A = readOnly
      def tryReclaim[A](shard: Shard)(body: => A): Option[A] = readOnly
      def put(writerToken: WriterToken, boundedBlocks: BoundedBlocks): Prepared = readOnly
      def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = { borrow.requireUnchanged(); borrow.read(id, offset, count) }
      def erase(id: ObjectId): Unit = readOnly
      def candidates(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = readOnly
    }
    private val external = new MongoFilePlacement.External(root, bytes, Limits.production)

    /** The borrow is still the lent root. */
    def live(): Unit = try borrow.requireUnchanged() catch { case _: ByteFailure => throw refusal(Refusal.RootAuthority) }

    /** A window of a committed file as the TARGET's extent rows name it, through the borrowed objects. */
    def window(r: ReadUnit, epoch: ContentEpoch, file: Int, end: Long, from: Long, length: Int): Array[Byte] = try {
      live()
      val view = MongoExtentPlacement.View.Committed(MongoFilePlacement.view(epoch, file, end))
      if (length == 0) {
        external.extent.window(r, view, from, from)
        Array.emptyByteArray
      } else {
        val out = new Array[Byte](length)
        var at = 0
        while (at < length) {
          val take = math.min(ImmutableBytes.MaxReadBytes, length - at)
          val got = external.extent.window(r, view, from + at, from + at + take)
          System.arraycopy(got, 0, out, at, take)
          at += take
        }
        out
      }
    } catch {
      case _: ByteFailure.Binding => throw refusal(Refusal.RootAuthority)
      case _: ByteFailure => throw refusal(Refusal.InvalidBytes)
    }
  }

  def firstCopy(root: RootBinding): MongoTransferKindSeam.FirstCopy = {
    val row = MongoFilePlacement.bindingRow(root)
    MongoTransferKindSeam.FirstCopy(1L, MongoFilePlacement.bindingRows.entries.toLong, ContentRows.size(row), w => MongoFilePlacement.bindingRows.in(w).insert(row))
  }

  /** The input of one origin from the frozen source's evidence (preflight). */
  def frozen(plan: MongoTransferArchiveImportProof.Plan, origin: ArchiveOrigin): Input = {
    val mine = plan.cuts.valuesIterator.filter(_.origin == origin).toVector.sortBy(_.id.revision)
    val epoch = origin match {
      case ArchiveOrigin.Legacy(id) => ContentEpoch(id.session, id.revision)
      case ArchiveOrigin.Epoch(_) => ContentEpoch(plan.origins(origin).session, mine.head.base)
    }
    val cuts = mine.map(c => Cut(c.id, c.binding, origin, c.files.map(f => CutFile(f.path, f.origin, f.prefix))))
    val files = plan.files.valuesIterator.filter(_.id.origin == origin).toVector.sortBy(_.id.file)
    Input(Map(origin -> epoch), cuts, files, files.flatMap(f => plan.extents.getOrElse(f.id, Vector.empty)))
  }

  /** The input of one origin from the control's stage and the revisions already installed, with no object kept from
    * preflight: the revision files, files and extents of the origin are staged (their kinds follow the origins'),
    * and each revision's binding is the native one, installed by the revision's own promotion. */
  def staged(view: MongoTransferKindSeam.StageView, origin: Record.Origin, base: Int, binding: RevisionId => UUID): Input = {
    val id = origin.id
    def all(kind: Kind, prefix: Vector[Part], from: Option[Key] = None, stop: Record => Boolean = _ => false): Vector[Record] = {
      val found = Vector.newBuilder[Record]
      var after = from
      var more = true
      while (more) view.next(kind, prefix, after) match {
        case Some(row) if !stop(row) =>
          found += row
          after = Some(key(row))
        case _ => more = false
      }
      found.result()
    }
    val revisionFiles = (id match {
      case ArchiveOrigin.Legacy(revision) => all(Kind.RevisionFile, Vector(Part.Id(revision.session), Part.Num(revision.revision.toLong)))
      case ArchiveOrigin.Epoch(_) =>
        val from = Option.when(base > 1)(MongoTransferArchiveNative.revisionKey(Kind.RevisionFile, RevisionId(origin.session, base - 1), Part.Num(Int.MaxValue.toLong)))
        all(Kind.RevisionFile, Vector(Part.Id(origin.session)), from, {
          case f: Record.RevisionFile => f.origin.origin != id
          case _ => true
        })
    }).collect { case f: Record.RevisionFile => f }
    val cuts = id match {
      case ArchiveOrigin.Legacy(revision) => Vector(Cut(revision, binding(revision), id, revisionFiles.map(f => CutFile(f.path, f.origin, f.prefix))))
      case _ => revisionFiles.map(f => Cut(f.revision, binding(f.revision), id, Vector(CutFile(f.path, f.origin, f.prefix))))
    }
    val files = all(Kind.File, Vector(Part.Archive(id))).collect { case f: Record.File => f }
    val extents = all(Kind.FileExtent, Vector(Part.Archive(id))).collect { case e: Record.FileExtent => e }
    Input(Map(id -> ContentEpoch(origin.session, base)), cuts, files, extents)
  }

  /** Plans before any write (and before reserve, at preflight): every named object is read once under the borrow. */
  def plan(held: Placement, input: Input): MongoTransferExtentImport.Plan = boundary(MongoTransferExtentImport.plan(input, held.borrow, held.limits))
  def price(held: Placement, input: Input): MongoExtentRows.Cost = plan(held, input).cost
  /** Inside the caller's unit, FIRST in it: checks the product's revisions, admits the rows with `others` and writes them. */
  def install(plan: MongoTransferExtentImport.Plan, w: WriteUnit, others: MongoExtentRows.Cost): Unit = boundary { plan.install(w, others); () }

  /** The directory against the extents: an object no extent owns (a final or a temporary entry) is a veto, an extent
    * whose object is absent is a refusal, a listing that ends short or repeats is not a listing of this root. Returns
    * the pages walked. The root is re-checked before every page. */
  def directory(held: Placement, owned: Set[ObjectId]): Int = boundary {
    def bad(reason: DirectoryRefusal.Reason, id: Option[ObjectId] = None): Nothing = throw DirectoryRefusal(reason, 1L, id)
    val finals = mutable.Set.empty[ObjectId]
    val temporaries = mutable.Set.empty[ObjectId]
    held.live()
    val shards = held.inventory.shards()
    if (shards.distinct.size != shards.size) bad(DirectoryRefusal.Reason.Repeat)
    var pages = 0
    shards.foreach { shard =>
      var after = Option.empty[DiskCursor]
      var more = true
      while (more) {
        pages += 1
        if (pages > held.limits.inventoryPages) throw refusal(Refusal.Limit)
        held.live()
        val page = held.inventory.page(shard, after, held.limits.pageSize)
        if (page.entries.size > held.limits.pageSize || (page.next.nonEmpty && page.entries.size != held.limits.pageSize)) bad(DirectoryRefusal.Reason.Page)
        page.entries.foreach { entry =>
          if (entry.id.shard != shard) bad(DirectoryRefusal.Reason.Page, Some(entry.id))
          val fresh = entry match {
            case _: Candidate.Final => finals.add(entry.id)
            case _: Candidate.Temporary => temporaries.add(entry.id)
          }
          if (!fresh) bad(DirectoryRefusal.Reason.Repeat, Some(entry.id))
        }
        after = page.next
        more = after.nonEmpty
      }
    }
    held.live()
    val surplus = (finals.toSet -- owned).toVector ++ temporaries.toVector
    if (surplus.nonEmpty) throw DirectoryRefusal(DirectoryRefusal.Reason.Surplus, surplus.size.toLong, surplus.map(_.hex).sorted.headOption.map(ObjectId.fromHex))
    val absent = owned -- finals
    if (absent.nonEmpty) throw DirectoryRefusal(DirectoryRefusal.Reason.Absent, absent.size.toLong, absent.map(_.hex).toVector.sorted.headOption.map(ObjectId.fromHex))
    pages
  }

  /** The product census of the target, as `MongoTransferArchiveImportReceipts.Readback` (whose steps it repeats), with
    * the raw reads of a directory-placed archive taken from the target's extents through the borrowed root. */
  final class Readback(at: ExportWitness.Target, placement: Option[Placement]) {
    private val archive = new MongoTransferArchiveCensus.Builder(at, MongoTransferArchiveNative.production, placement)
    private val receipts = new MongoTransferArchiveReceipts.Census(at, MongoTransferArchiveReceipts.PlanBytes, placement.nonEmpty)
    private var content = Option.empty[MongoTransferArchiveContent]
    private var retained = Option.empty[MongoTransferArchiveReceipts]
    private var audit = Option.empty[Bytes]

    def step(unit: ReadUnit, at: ExportWitness.Target, limits: Bounds): Boolean = (content, retained) match {
      case (None, _) =>
        if (!archive.step(unit, at)) content = Some(new MongoTransferArchiveContent(archive.finish()))
        true
      case (_, None) =>
        if (!receipts.step(unit, at)) retained = Some(new MongoTransferArchiveReceipts(receipts.finish()))
        true
      case (_, Some(reader)) =>
        audit = reader.checkProducts(unit, at, audit, limits)
        audit.nonEmpty
    }
    def finish(): MongoTransferArchiveImportReceipts.Readers =
      MongoTransferArchiveImportReceipts.Readers(content.getOrElse(throw TransferFailure(Refusal.NotReady)), retained.getOrElse(throw TransferFailure(Refusal.NotReady)))
  }

  /** The target's cuts, read in the caller's checked unit: proven by the census against the bytes it read through the
    * extents, they are not the manifest's and are compared with it by the control, record by record. */
  def cuts(unit: ReadUnit, content: MongoTransferArchiveContent): Vector[RevisionCut] = boundary {
    import MongoTransferArchiveNative.{Meter, production, revision, source}
    content.prepared.revisions.map { slot =>
      val meter = new Meter(slot.key, production)
      val native = revision(unit, slot.id, meter)
      RevisionCut(slot.id, source(unit, slot.id.session, meter).owner, native.binding, slot.proof.origin,
        native.files.iterator.map(f => ValueRef(f.bytes, Digest.parse(f.sha256))).toVector)
    }
  }

  /** The independent readback of the extents, OUTSIDE any unit (it takes its own short ones): the product read back
    * through the extent reader under the same reserved head and the same borrow, with the reverse inventory of its
    * sources and the real paged inventory of the root. Whole records, in key order. */
  def extents(held: Placement, at: ExportWitness.Target, cuts: Vector[RevisionCut]): Vector[Record.FileExtent] = boundary {
    val observe = (r: ReadUnit) => {
      if (r.head != at.head.generation) throw refusal(Refusal.TargetChanged)
      held.cuts match { case sealedCuts: Cuts.Sealed => sealedCuts.bind(r, at); case Cuts.Target => () }
      Witness(at.snapshot, r.head, held.root)
    }
    MongoTransferExtentImport.inverse(held.store, observe, Some(held.borrow), held.inventory, cuts, held.limits).extents
  }
}
