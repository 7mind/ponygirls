package chronicle

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.files.{ByteFailure, ImmutableBytes, ObjectId, OwnerScope, RootBinding, Shard}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferArchive.UnitRead
import PostgresFrozenTransferArchiveFiles.{Objects, Segments, Tails}
import PostgresFrozenTransferRead.{Query, requireOrders}
import PostgresTransferPreparation.RootBorrow
import java.security.MessageDigest
import java.util.UUID

/** The byte proof of the exporter's closure, under one frozen witness. It proves that the stored facts are complete
  * and bound to their bytes: every blocked field has exactly its blocks (and no block is left over), every origin file
  * and every revision prefix hashes to its committed reference, and every extent's disk bytes hash to its committed
  * digest. It does not recompute product digests, replay checkpoints or rebuild terminal upload state: the stored
  * hashes it compares with are carried, not recomputed.
  *
  * Retained: the current page of each stream, the position inside one value, and in-memory digest states. Nothing is
  * saved, no SQL connection spans a page, and no JDBC connection is borrowed while disk bytes are read. */
private[chronicle] object PostgresTransferClosureBytes {
  /** The prepared handle's entrances this proof uses; a test may wrap them, the product passes the handle. */
  trait Source {
    def page(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[Page]
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes]
    def requireUnchanged: IO[Unit]
  }
  def source(prepared: PostgresTransferPreparation): Source = new Source {
    def page(kind: Kind, after: Option[Cursor], bounds: Bounds): IO[Page] = prepared.page(kind,after,bounds)
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = prepared.fileWindow(file,offset,length)
    def requireUnchanged: IO[Unit] = prepared.requireUnchanged
  }

  /** What one proof read. Peaks are the largest single page, window and disk read it held at once. */
  final case class Evidence(pages: Long, parents: Long, blockedFields: Long, blocks: Long, blockBytes: Long,
    files: Long, fileBytes: Long, fileBlocks: Long, prefixes: Long, prefixBytes: Long, extents: Long, extentBytes: Long,
    peakPageRecords: Int, peakPageFrameBytes: Long, peakWindowBytes: Int, peakDiskReadBytes: Int)

  private final class Tally {
    var pages, parents, blockedFields, blocks, blockBytes, files, fileBytes, fileBlocks, prefixes, prefixBytes,
      extents, extentBytes, peakPageFrameBytes = 0L
    var peakPageRecords, peakWindowBytes, peakDiskReadBytes = 0
    def page(p: Page): Unit = {
      pages += 1
      peakPageRecords = peakPageRecords.max(p.records.size)
      peakPageFrameBytes = peakPageFrameBytes.max(p.records.iterator.map(encode(_).size.toLong).sum)
    }
    def window(n: Int): Unit = peakWindowBytes = peakWindowBytes.max(n)
    def result: Evidence = Evidence(pages,parents,blockedFields,blocks,blockBytes,files,fileBytes,fileBlocks,prefixes,
      prefixBytes,extents,extentBytes,peakPageRecords,peakPageFrameBytes,peakWindowBytes,peakDiskReadBytes)
  }

  private def refuse(code: Refusal, kind: Kind): IO[Nothing] = IO.raiseError(TransferFailure(code,Some(kind)))
  private def mismatch(kind: Kind): IO[Nothing] = refuse(Refusal.ManifestMismatch,kind)

  /** One kind's checked continuation, one page at a time, to the page that carries no continuation. */
  private final class Stream(source: Source, kind: Kind, bounds: Bounds, tally: Tally) {
    private var buffer = Vector.empty[Record]
    private var at = 0
    private var cursor = Option.empty[Cursor]
    private var done = false
    def next: IO[Option[Record]] = IO.defer {
      if (at < buffer.size) {
        val record = buffer(at); at += 1
        IO.pure(Some(record))
      } else if (done) IO.pure(None)
      else source.page(kind,cursor,bounds).flatMap { page =>
        tally.page(page)
        if (page.next.nonEmpty && page.records.isEmpty) refuse(Refusal.InvalidCursor,kind)
        else {
          buffer = page.records; at = 0; cursor = page.next; done = page.next.isEmpty
          next
        }
      }
    }
    def requireEnd: IO[Unit] = next.flatMap {
      case None => IO.unit
      case Some(_) => mismatch(kind)
    }
  }

  /** Records of these kinds carry bytes of their own, not a `Value`: the blocks and the file bytes have their own passes. */
  private val ByteKinds: Set[Kind] = Set(Kind.ValueBlock,Kind.FileBlock,Kind.FileExtent)

  /** The entrance for the sealing unit. `prepared` must be the published preparation of exactly `frozen`; `root` is the
    * caller's held borrow for a Files placement and None for a Store. A refusal of the readers propagates unchanged. */
  def check(fence: PostgresTransferFence, frozen: Frozen, prepared: PostgresTransferPreparation, root: Option[RootBorrow],
    bounds: Bounds): IO[Evidence] =
    if (prepared.frozen != frozen) IO.raiseError(TransferFailure(Refusal.SourceChanged))
    else checkWith(fence,frozen,source(prepared),root,bounds)

  private[chronicle] def checkWith(fence: PostgresTransferFence, frozen: Frozen, source: Source, root: Option[RootBorrow],
    bounds: Bounds): IO[Evidence] = {
    val tally = new Tally
    val unchanged = PostgresTransferClosureRead.checked(fence,frozen,root)(_ => ()) *> source.requireUnchanged
    unchanged *> blocked(source,bounds,tally) *> files(fence,frozen,source,root,bounds,tally) *> unchanged.map(_ => tally.result)
  }

  // 1. Every blocked field, in both directions, against the block stream of the same preparation. Parents are read
  // by their own checked pages; the block stream is the directory's seek. Both are ordered by (parent key, field, offset).
  private def blocked(source: Source, bounds: Bounds, tally: Tally): IO[Unit] = {
    val blocks = new Stream(source,Kind.ValueBlock,bounds,tally)
    def field(parent: Key, name: ValueField, ref: ValueRef): IO[Unit] = {
      val check = new ByteCheck(ref)
      def from(offset: Long): IO[Unit] =
        if (offset >= ref.length) IO(check.finish())
        else blocks.next.flatMap {
          case Some(b: Record.ValueBlock) if b.parent == parent && b.field == name && b.offset == offset =>
            IO { check.block(offset,b.bytes); tally.blocks += 1; tally.blockBytes += b.bytes.size; tally.window(b.bytes.size) } *>
              from(offset + b.bytes.size)
          case _ => mismatch(Kind.ValueBlock)
        }
      from(0L)
    }
    def owner(parents: Stream): IO[Unit] = parents.next.flatMap {
      case None => IO.unit
      case Some(row) =>
        tally.parents += 1
        val k = key(row)
        val fields = values(row).collect { case (f,Value.Blocked(_,ref)) => (f,ref) }.sortBy(_._1.ordinal)
        fields.traverse_ { (f,ref) => IO { tally.blockedFields += 1 } *> field(k,f,ref) } *> owner(parents)
    }
    Kind.values.toVector.sortBy(_.id).filter(k => k.accountKind.isEmpty && !ByteKinds(k)).traverse_ { kind =>
      owner(new Stream(source,kind,bounds,tally))
    } *> blocks.requireEnd
  }

  // 2 and 3. Origin files, revision prefixes and, for a Files placement, extents.
  private def files(fence: PostgresTransferFence, frozen: Frozen, source: Source, root: Option[RootBorrow], bounds: Bounds,
    tally: Tally): IO[Unit] = {
    val placement = frozen.header.placement
    val fileBlocks = new Stream(source,Kind.FileBlock,bounds,tally)
    val extents = new Stream(source,Kind.FileExtent,bounds,tally)
    def window(file: FileId, offset: Long, size: Int): IO[Bytes] =
      source.fileWindow(file,offset,size).flatMap { bytes =>
        if (bytes.size != size) refuse(Refusal.InvalidBytes,Kind.File) else IO { tally.window(size); bytes }
      }
    // The whole origin: its windows hash to the committed reference and, in a store, so do its blocks.
    def origin(f: Record.File): IO[Unit] = {
      val whole = new ByteCheck(f.length)
      val stored = new ByteCheck(f.length)
      def from(offset: Long): IO[Unit] =
        if (offset >= f.length.length) IO(whole.finish()) *> IO.whenA(placement == Placement.Store)(IO(stored.finish()))
        else {
          val size = math.min(BlockBytes.toLong,f.length.length - offset).toInt
          val block = placement match {
            case Placement.Store => fileBlocks.next.flatMap {
              case Some(b: Record.FileBlock) if b.file == f.id && b.offset == offset =>
                IO { stored.block(offset,b.bytes); tally.fileBlocks += 1 }
              case _ => mismatch(Kind.FileBlock)
            }
            case _: Placement.Files => IO.unit
          }
          block *> window(f.id,offset,size).flatMap(bytes => IO { whole.window(offset,bytes); tally.fileBytes += size }) *> from(offset + size)
        }
      IO { tally.files += 1 } *> from(0L)
    }
    // Each revision's own cut: the first `prefix.length` bytes of its origin, whatever the origin's last length is.
    def prefix(r: Record.RevisionFile): IO[Unit] = {
      val check = new ByteCheck(r.prefix)
      def from(offset: Long): IO[Unit] =
        if (offset >= r.prefix.length) IO(check.finish())
        else {
          val size = math.min(BlockBytes.toLong,r.prefix.length - offset).toInt
          window(r.origin,offset,size).flatMap(bytes => IO { check.window(offset,bytes); tally.prefixBytes += size }) *> from(offset + size)
        }
      // An empty prefix reads no byte, but its origin must still be a retained file.
      IO { tally.prefixes += 1 } *> IO.whenA(r.prefix.length == 0)(window(r.origin,0L,0).void) *> from(0L)
    }
    def each[A <: Record](kind: Kind)(use: A => IO[Unit]): IO[Unit] = {
      val s = new Stream(source,kind,bounds,tally)
      def loop: IO[Unit] = s.next.flatMap {
        case None => IO.unit
        case Some(r) => use(r.asInstanceOf[A]) *> loop
      }
      loop
    }
    val extentProof: Record.File => IO[Unit] = (placement,root) match {
      case (_: Placement.Files, Some(borrow)) => extentsOf(fence,frozen,borrow,extents,tally)
      case _ => _ => IO.unit
    }
    // Extents first: the root's own bytes decide before any reader's window can.
    each[Record.File](Kind.File)(f => extentProof(f) *> origin(f)) *>
      each[Record.RevisionFile](Kind.RevisionFile)(prefix) *>
      // A store holds no extent and a root holds no block: what is left in either stream is a substitution.
      fileBlocks.requireEnd *> extents.requireEnd
  }

  // 3. Extents. The obligations come from the published cut and the committed segments, tails and objects.
  private final case class Segment(start: Long, end: Long, tail: UUID)
  private final case class Derived(extent: Record.FileExtent, segment: Segment)
  private final case class Holder(source: UUID, physical: UUID)

  private[chronicle] def segmentQuery(c: UnitRead, source: UUID, epoch: UUID, file: Int, at: Long): Query =
    Query(s"""SELECT start_offset,end_offset,tail FROM ONLY ${c.table(Segments)}
      WHERE source=? AND epoch=? AND file_index=? AND start_offset<=? ORDER BY start_offset DESC LIMIT 1""",Seq(source,epoch,file,at))
  private[chronicle] def tailQuery(c: UnitRead, tail: UUID): Query =
    Query(s"""SELECT t.source,t.epoch,t.file_index,t.scope,t.base,t.frontier,t.clean,t.state,g.shard
      FROM ONLY ${c.table(Tails)} t JOIN ONLY ${c.s.table("ch_file_generations")} g USING(source,scope,owner_id,file_index,generation)
      WHERE t.tail=?""",Seq(tail))
  private[chronicle] def objectQuery(c: UnitRead, tail: UUID, at: Long): Query =
    Query(s"""SELECT object_id,start_offset,length,sha256 FROM ONLY ${c.table(Objects)}
      WHERE tail=? AND start_offset=? AND length IS NOT NULL AND generation IS NOT NULL AND sha256 IS NOT NULL
        AND proof IS NOT NULL AND seal IS NOT NULL AND ticket IS NULL AND NOT erased""",Seq(tail,at))

  private def layout(s: PostgresTransferFence.ReadSession): Unit =
    requireOrders(s,Vector(PostgresFrozenTransferArchive.Epochs,PostgresFrozenTransferArchive.Revisions,Segments,Tails,Objects))

  private def holder(c: UnitRead, file: FileId): Holder = file.origin match {
    case ArchiveOrigin.Epoch(epoch) =>
      val session = c.one(Query(s"SELECT session_id FROM ONLY ${c.table(PostgresFrozenTransferArchive.Epochs)} WHERE id=?",Seq(epoch)))(r => c.uuid(r,1))
      Holder(session.getOrElse(c.fail(Refusal.ManifestMismatch)),epoch)
    case ArchiveOrigin.Legacy(id) =>
      val revision = PostgresFrozenTransferArchive.revision(c,id)
      c.need(revision.external,Refusal.Placement)
      Holder(id.session,revision.binding)
  }

  private def derive(c: UnitRead, binding: RootBinding, file: FileId, h: Holder, length: Long, at: Long,
    previous: Option[Segment]): Derived = {
    def row[A](q: Query)(read: java.sql.ResultSet => A): A = c.one(q)(read).getOrElse(c.fail(Refusal.ManifestMismatch))
    val segment = row(segmentQuery(c,h.source,h.physical,file.file,at))(r => Segment(r.getLong(1),r.getLong(2),c.uuid(r,3)))
    // A new segment starts exactly where the last one ended; inside one, the segment stays the same.
    c.need(segment.start >= 0 && segment.start <= at && at < segment.end && segment.end <= length &&
      previous.forall(p => if (at == p.end) segment.start == at else segment == p),Refusal.ManifestMismatch)
    val shard = row(tailQuery(c,segment.tail)) { r =>
      val scope = try Some(OwnerScope.valueOf(c.text(r,4))) catch { case _: IllegalArgumentException => None }
      c.need(c.uuid(r,1) == h.source && c.uuid(r,2) == h.physical && r.getInt(3) == file.file && scope.nonEmpty &&
        r.getLong(5) == segment.start && r.getLong(6) == segment.end && r.getLong(7) == segment.start &&
        c.text(r,8) == "published",Refusal.ManifestMismatch)
      Shard(r.getInt(9))
    }
    row(objectQuery(c,segment.tail,at)) { r =>
      val id = ObjectId.fromBytes(r.getBytes(1)); val start = r.getLong(2); val size = r.getLong(3)
      c.need(id.shard == shard && start == at && size > 0 && size <= ImmutableBytes.MaxObjectBytes && size <= segment.end - start,
        Refusal.ManifestMismatch)
      Derived(Record.FileExtent(file,at,id,0L,size,c.digest(r,4),binding),segment)
    }
  }

  private def extentsOf(fence: PostgresTransferFence, frozen: Frozen, borrow: RootBorrow, extents: Stream, tally: Tally)
    (f: Record.File): IO[Unit] = {
    val length = f.length.length
    val binding = borrow.root.binding
    // Disk bytes are read with no SQL unit open, each read bracketed by the caller's authority check.
    def read(e: Record.FileExtent): IO[Unit] = {
      val hash = MessageDigest.getInstance("SHA-256")
      def from(done: Long): IO[Unit] =
        if (done >= e.length) borrow.requireUnchanged *>
          IO(if (Digest(hash.digest().toVector) != e.sha256) throw TransferFailure(Refusal.InvalidBytes,Some(Kind.FileExtent)))
        else {
          val n = math.min(BlockBytes.toLong,e.length - done).toInt
          borrow.requireUnchanged *> IO.blocking {
            val got = try borrow.root.bytes.read(e.objectId,e.objectOffset + done,n) catch {
              case _: ByteFailure.Binding => throw TransferFailure(Refusal.RootAuthority,Some(Kind.FileExtent))
              case _: ByteFailure => throw TransferFailure(Refusal.InvalidBytes,Some(Kind.FileExtent))
            }
            if (got.length != n) throw TransferFailure(Refusal.InvalidBytes,Some(Kind.FileExtent))
            hash.update(got)
            tally.peakDiskReadBytes = tally.peakDiskReadBytes.max(n)
            tally.extentBytes += n
          } *> from(done + n)
        }
      from(0L)
    }
    def step(h: Holder, at: Long, previous: Option[Segment]): IO[Unit] =
      if (at >= length) IO.unit
      else PostgresTransferClosureRead.checked(fence,frozen,Some(borrow)) { s =>
        layout(s)
        derive(new UnitRead(s,Kind.FileExtent,frozen.header.placement),binding,f.id,h,length,at,previous)
      }.flatMap { derived =>
        extents.next.flatMap {
          case Some(e: Record.FileExtent) if e == derived.extent =>
            IO { tally.extents += 1 } *> read(e) *> step(h,at + e.length,Some(derived.segment))
          case _ => mismatch(Kind.FileExtent)
        }
      }
    if (length == 0) IO.unit
    else PostgresTransferClosureRead.checked(fence,frozen,Some(borrow)) { s =>
      layout(s)
      holder(new UnitRead(s,Kind.FileExtent,frozen.header.placement),f.id)
    }.flatMap(step(_,0L,None))
  }
}
