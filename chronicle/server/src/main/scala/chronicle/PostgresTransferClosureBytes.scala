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
  * Under a Files placement it also closes the stored file-placement rows of every carried file in both directions: the
  * extents the cut derives are the only stored objects of the tails the chain visits, the chain's segments are the only
  * segment rows of the file, and every other tail of the file is one of the two states the product's writers leave at
  * a frozen source (see `leftovers`), at a base the file's own chain reached. Within one file a generation belongs to
  * one tail: as its current generation or as the generation one of its object rows names. A row that none of these
  * accounts for refuses; an end is proved only by an empty seek, never by a count or by the published cut.
  *
  * Retained: the current page of each live stream (a stream drops its page before it asks for the next one, and the
  * tally measures the sum of the pages held at once, `peakHeldFrameBytes`), at most one page of census rows per live
  * seek (`peakCensusRows`), the position inside one value, and in-memory digest states. One thing grows with the data:
  * for the file being walked, a map from each owner and generation that one of its tails holds or that one of its
  * object rows names to that tail, to refuse a generation that two tails use (no index serves that question). It has
  * at most `MaxTailsPerFile` entries (the file's tails plus the distinct generations its objects name beyond their
  * tails' own), is dropped when the file's walk ends, and `peakFileGenerations` measures it; a file that needs more
  * refuses with `Limit` before anything is reserved. Nothing is saved, no SQL connection spans a page, and no JDBC
  * connection is borrowed while disk bytes are read.
  *
  * Cancellation: the proof reads the fence at the start and the end of each unit and nowhere between, so a disk read can
  * follow a cancellation that committed after the previous unit. No proof succeeds then: the next unit's frozen check
  * refuses with `SourceChanged`, and so does the check at the end of `check`. */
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

  /** What one proof read. Peaks are the largest single page, window and disk read it held at once, the largest sum of
    * the stream pages held at once, and the most census rows held at once. `censusSegments`, `censusTails` and
    * `censusObjects` count the stored rows the closure enumerated beside the chain, each to an empty seek. */
  final case class Evidence(pages: Long, parents: Long, blockedFields: Long, blocks: Long, blockBytes: Long,
    files: Long, fileBytes: Long, fileBlocks: Long, prefixes: Long, prefixBytes: Long, extents: Long, extentBytes: Long,
    peakPageRecords: Int, peakPageFrameBytes: Long, peakWindowBytes: Int, peakDiskReadBytes: Int,
    censusSegments: Long, censusTails: Long, censusObjects: Long, peakCensusRows: Int, peakHeldFrameBytes: Long,
    peakFileGenerations: Int)

  private[chronicle] final class Tally {
    var pages, parents, blockedFields, blocks, blockBytes, files, fileBytes, fileBlocks, prefixes, prefixBytes,
      extents, extentBytes, peakPageFrameBytes = 0L
    var censusSegments, censusTails, censusObjects, heldFrameBytes, peakHeldFrameBytes = 0L
    var peakPageRecords, peakWindowBytes, peakDiskReadBytes, heldCensusRows, peakCensusRows, peakFileGenerations = 0
    /** A page arrives: its framed size is returned so that its stream can release exactly that much. */
    def page(p: Page): Long = {
      pages += 1
      val framed = p.records.iterator.map(encode(_).size.toLong).sum
      peakPageRecords = peakPageRecords.max(p.records.size)
      peakPageFrameBytes = peakPageFrameBytes.max(framed)
      retain(framed)
      framed
    }
    def retain(delta: Long): Unit = {
      heldFrameBytes += delta
      peakHeldFrameBytes = peakHeldFrameBytes.max(heldFrameBytes)
    }
    def census(kind: Census, rows: Int): Unit = {
      kind match {
        case Census.Segments => censusSegments += rows
        case Census.Tails => censusTails += rows
        case Census.Objects => censusObjects += rows
      }
      holdRows(rows)
    }
    def holdRows(delta: Int): Unit = {
      heldCensusRows += delta
      peakCensusRows = peakCensusRows.max(heldCensusRows)
    }
    def fileGenerations(n: Int): Unit = peakFileGenerations = peakFileGenerations.max(n)
    def window(n: Int): Unit = peakWindowBytes = peakWindowBytes.max(n)
    def result: Evidence = Evidence(pages,parents,blockedFields,blocks,blockBytes,files,fileBytes,fileBlocks,prefixes,
      prefixBytes,extents,extentBytes,peakPageRecords,peakPageFrameBytes,peakWindowBytes,peakDiskReadBytes,
      censusSegments,censusTails,censusObjects,peakCensusRows,peakHeldFrameBytes,peakFileGenerations)
  }
  private[chronicle] enum Census { case Segments, Tails, Objects }

  private def refuse(code: Refusal, kind: Kind): IO[Nothing] = IO.raiseError(TransferFailure(code,Some(kind)))
  private def mismatch(kind: Kind): IO[Nothing] = refuse(Refusal.ManifestMismatch,kind)

  /** One kind's checked continuation, one page at a time, to the page that carries no continuation. The page that was
    * consumed is released before the next one is asked for, so a stream holds one page at a time. */
  private[chronicle] final class Stream(source: Source, kind: Kind, bounds: Bounds, tally: Tally) {
    private var buffer = Vector.empty[Record]
    private var at = 0
    private var held = 0L
    private var cursor = Option.empty[Cursor]
    private var done = false
    private def release(): Unit = { tally.retain(-held); held = 0L; buffer = Vector.empty; at = 0 }
    def next: IO[Option[Record]] = IO.defer {
      if (at < buffer.size) {
        val record = buffer(at); at += 1
        IO.pure(Some(record))
      } else if (done) { release(); IO.pure(None) }
      else {
        release()
        source.page(kind,cursor,bounds).flatMap { page =>
          held = tally.page(page)
          if (page.next.nonEmpty && page.records.isEmpty) refuse(Refusal.InvalidCursor,kind)
          else {
            buffer = page.records; at = 0; cursor = page.next; done = page.next.isEmpty
            next
          }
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
    else checkWith(fence,frozen,source(prepared),root,bounds,MaxTailsPerFile)

  /** The most entries the generation map of one carried file may hold: its tails plus the distinct generations its
    * object rows name beyond those (a takeover leaves a tail and its earlier objects under two). The closure holds one
    * entry for each while it walks the file (see the class documentation); a file beyond it is refused with `Limit`
    * before a target is reserved. Measured (13 December 2026, every statement logged, host load 38-51): an entry costs
    * 170.6 bytes in a `HashMap`, so the bound holds about 171 MB; a file of 20,001 tails (20,003 in its three-file
    * source) took 487 s with the logging (about 300 s without), 40,602 checked units and 996,516 SQL statements, about
    * 50 a tail, two units a tail. Extrapolated, a file at the bound needs about 50 million statements and hours. The pass holds
    * no more than a page of rows beside the map. */
  val MaxTailsPerFile: Int = 1000000

  /** `tailCap` is `MaxTailsPerFile` in production; a suite passes a small one to reach the refusal. */
  private[chronicle] def checkWith(fence: PostgresTransferFence, frozen: Frozen, source: Source, root: Option[RootBorrow],
    bounds: Bounds, tailCap: Int = MaxTailsPerFile): IO[Evidence] = {
    val tally = new Tally
    val unchanged = PostgresTransferClosureRead.checked(fence,frozen,root)(_ => ()) *> source.requireUnchanged
    unchanged *> blocked(source,bounds,tally) *> files(fence,frozen,source,root,bounds,tally,tailCap) *> unchanged.map(_ => tally.result)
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
    tally: Tally, tailCap: Int): IO[Unit] = {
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
      case (_: Placement.Files, Some(borrow)) => extentsOf(fence,frozen,borrow,extents,tally,tailCap)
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
  private final case class TailRow(tail: UUID, epoch: UUID, file: Int, state: String, base: Long, frontier: Long, clean: Long,
    key: Option[GenerationKey])
  /** What `fresh` makes unique (with the source and file): no two tails of a file are written under one of these. */
  private final case class GenerationKey(scope: Int, owner: UUID, generation: UUID)
  /** `shard` is the shard recorded for the object's own generation in the inventory of its tail's owner and file, if any. */
  private final case class ObjectRow(id: ObjectId, start: Long, length: Long, sha: Digest, ticketed: Boolean, erased: Boolean, shard: Option[Int],
    key: GenerationKey)

  /** The rows one census unit reads: the page of the freeze's own obligation walk (`PostgresTransferRootObligations`).
    * A unit visits at most this many rows of one statement, whatever the file's length or its number of tails. */
  private val CensusRows = 128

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

  // The census statements. Each names the index that serves its key prefix; `requireIndex` shows that index in the
  // unit, and a page reads at most CensusRows rows.
  /** The segment rows of one file after a start: the primary key (source, epoch, file_index, start_offset). */
  private[chronicle] def segmentsQuery(c: UnitRead, source: UUID, epoch: UUID, file: Int, after: Long): Query =
    Query(s"""SELECT start_offset,end_offset,tail FROM ONLY ${c.table(Segments)}
      WHERE source=? AND epoch=? AND file_index=? AND start_offset>? ORDER BY start_offset LIMIT ?""",Seq(source,epoch,file,after,CensusRows))
  /** The tails of one source after a tail: `ch_file_tails_source` (source, tail). The page is of the source's tails, not
    * of the file's: a file's tails are picked out of the rows read, so a page is bounded whatever other files hold. */
  private[chronicle] def tailsQuery(c: UnitRead, source: UUID, after: Option[UUID]): Query = {
    val seek = if (after.isDefined) " AND tail>?" else ""
    Query(s"""SELECT tail,epoch,file_index,state,base,frontier,clean,scope,owner_id,generation FROM ONLY ${c.table(Tails)}
      WHERE source=?$seek ORDER BY tail LIMIT ?""",Seq[Sql.Param](source) ++ after.toList :+ CensusRows)
  }
  /** The one segment that names a tail: the unique index of `ch_file_segments.tail`. */
  private[chronicle] def tailSegmentQuery(c: UnitRead, tail: UUID): Query =
    Query(s"SELECT source,epoch,file_index,start_offset,end_offset FROM ONLY ${c.table(Segments)} WHERE tail=?",Seq(tail))
  /** The object rows of one tail after a start: the unique index (tail, start_offset). The named columns are not null
    * for every row of a tail (the migration's `ch_file_objects_form` and its column checks). The last column is the
    * shard that the generation inventory (`ch_file_generations`, primary key) records for the OBJECT's generation under
    * its tail's owner and file; it is null when no such generation exists. The three after it name that generation and
    * the owner (scope and id) it was written under. */
  private[chronicle] def objectsQuery(c: UnitRead, tail: UUID, after: Long): Query =
    Query(s"""SELECT o.object_id,o.start_offset,o.length,o.sha256,o.ticket IS NOT NULL,o.erased,
        (SELECT g.shard FROM ONLY ${c.s.table("ch_file_generations")} g WHERE g.source=t.source AND g.scope=t.scope
          AND g.owner_id=t.owner_id AND g.file_index=t.file_index AND g.generation=o.generation),
        o.generation,t.scope,t.owner_id
      FROM ONLY ${c.table(Objects)} o JOIN ONLY ${c.table(Tails)} t ON t.tail=o.tail
      WHERE o.tail=? AND o.start_offset>? ORDER BY o.start_offset LIMIT ?""",Seq(tail,after,CensusRows))

  private def layout(s: PostgresTransferFence.ReadSession): Unit =
    requireOrders(s,Vector(PostgresFrozenTransferArchive.Epochs,PostgresFrozenTransferArchive.Revisions,Segments,Tails,Objects))

  /** A statement that is not served by the primary or unique key of its table needs its own index: a valid, ready,
    * plain B-tree whose leading key columns are these, in order, ascending, with the default operator classes. Without
    * it a page would scan the table, so the unit refuses instead. */
  private def requireIndex(s: PostgresTransferFence.ReadSession, relation: String, columns: Vector[String]): Unit = {
    val keys = columns.zipWithIndex.map { (name,p) =>
      s"""EXISTS (SELECT 1 FROM pg_catalog.pg_attribute a WHERE a.attrelid=t.oid AND a.attname='$name' AND NOT a.attisdropped
          AND a.attnum=i.indkey[$p] AND i.indoption[$p]=0 AND i.indcollation[$p]=a.attcollation
          AND EXISTS (SELECT 1 FROM pg_catalog.pg_opclass oc WHERE oc.oid=i.indclass[$p] AND oc.opcdefault))"""
    }.mkString(" AND ")
    val found = Sql.one(s.connection,s"""SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_index i
      JOIN pg_catalog.pg_class t ON t.oid=i.indrelid JOIN pg_catalog.pg_namespace n ON n.oid=t.relnamespace
      JOIN pg_catalog.pg_class ix ON ix.oid=i.indexrelid JOIN pg_catalog.pg_am am ON am.oid=ix.relam
      WHERE n.nspname=? AND t.relname=? AND i.indisvalid AND i.indisready AND i.indpred IS NULL AND i.indexprs IS NULL
        AND am.amname='btree' AND i.indnkeyatts>=${columns.size} AND $keys)""",s.schema,relation)(_.getBoolean(1))
    if (!found.contains(true)) throw TransferFailure(Refusal.SourceLayout,Some(Kind.FileExtent))
  }
  private val TailsBySource = Vector("source","tail")
  private val SegmentByTail = Vector("tail")

  /** `None` for a legacy file of a revision that holds no placement rows (a revision that is not external). */
  private def holder(c: UnitRead, file: FileId): Option[Holder] = file.origin match {
    case ArchiveOrigin.Epoch(epoch) =>
      val session = c.one(Query(s"SELECT session_id FROM ONLY ${c.table(PostgresFrozenTransferArchive.Epochs)} WHERE id=?",Seq(epoch)))(r => c.uuid(r,1))
      Some(Holder(session.getOrElse(c.fail(Refusal.ManifestMismatch)),epoch))
    case ArchiveOrigin.Legacy(id) =>
      val revision = PostgresFrozenTransferArchive.revision(c,id)
      if (revision.external) Some(Holder(id.session,revision.binding)) else None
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

  /** One key range of stored rows, read by seek, a page of at most CensusRows rows per checked unit. It ends only when a
    * seek after its last key returns no row, never because a page was short. The page it holds is dropped before the
    * next is asked for. */
  private final class Seek[K,A](tally: Tally, kind: Census, load: Option[K] => IO[Vector[A]], key: A => K) {
    private var buffer = Vector.empty[A]
    private var at = 0
    private var last = Option.empty[K]
    private var ended = false
    private def release(): Unit = { tally.holdRows(-buffer.size); buffer = Vector.empty; at = 0 }
    def next: IO[Option[A]] = IO.defer {
      if (at < buffer.size) {
        val row = buffer(at); at += 1
        IO.pure(Some(row))
      } else if (ended) IO.pure(None)
      else {
        release()
        load(last).flatMap { rows =>
          if (rows.isEmpty) { ended = true; IO.pure(None) }
          else { tally.census(kind,rows.size); buffer = rows; last = Some(key(rows.last)); next }
        }
      }
    }
    def requireEnd: IO[Unit] = next.flatMap {
      case None => IO.unit
      case Some(_) => mismatch(Kind.FileExtent)
    }
  }

  private def extentsOf(fence: PostgresTransferFence, frozen: Frozen, borrow: RootBorrow, extents: Stream, tally: Tally, tailCap: Int)
    (f: Record.File): IO[Unit] = {
    val length = f.length.length
    val binding = borrow.root.binding
    def unit[A](work: UnitRead => A): IO[A] = PostgresTransferClosureRead.checked(fence,frozen,Some(borrow)) { s =>
      layout(s)
      work(new UnitRead(s,Kind.FileExtent,frozen.header.placement))
    }
    def rows[A](c: UnitRead, q: Query)(read: java.sql.ResultSet => A): Vector[A] = Sql.rows(c.s.connection,q.sql,q.args*)(read).toVector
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
    // The generations of this file, each with the one tail that holds it or has an object that names it.
    val generations = new java.util.HashMap[GenerationKey,UUID]()
    def claim(key: GenerationKey, tail: UUID): IO[Unit] = IO.defer {
      val held = generations.putIfAbsent(key,tail)
      if (held == null) {
        if (generations.size > tailCap) refuse(Refusal.Limit,Kind.FileExtent) else IO(tally.fileGenerations(generations.size))
      } else if (held == tail) IO.unit
      else mismatch(Kind.FileExtent)
    }
    // Every object row of a tail that is read is claimed for that tail, in the order and at the time it is read.
    def objectsOf(tail: UUID) = new Seek[Long,ObjectRow](tally,Census.Objects,
      after => unit(c => rows(c,objectsQuery(c,tail,after.getOrElse(-1L)))(r =>
        {
          val id = ObjectId.fromBytes(r.getBytes(1)); val start = r.getLong(2); val length = r.getLong(3); val sha = c.digest(r,4)
          val ticketed = r.getBoolean(5); val erased = r.getBoolean(6); val shard = r.getInt(7); val known = !r.wasNull()
          val scope = try OwnerScope.valueOf(c.text(r,9)).ordinal catch { case _: IllegalArgumentException => c.fail(Refusal.ManifestMismatch) }
          ObjectRow(id,start,length,sha,ticketed,erased,Option.when(known)(shard),GenerationKey(scope,c.uuid(r,10),c.uuid(r,8)))
        })).flatTap(_.traverse_(o => claim(o.key,tail))),_.start)
    // The stored rows beside the chain. `segments` is every segment row of the file in start order; the chain takes the
    // next one each time it enters a segment. `objects` is every object row of the tail the chain is in, in start order;
    // the chain takes the next one for each extent and the tail's seek must end where the segment ends.
    def census(h: Holder): IO[Unit] = {
      val segments = new Seek[Long,Segment](tally,Census.Segments,
        after => unit(c => rows(c,segmentsQuery(c,h.source,h.physical,f.id.file,after.getOrElse(-1L)))(r =>
          Segment(r.getLong(1),r.getLong(2),c.uuid(r,3)))),_.start)
      def same(o: ObjectRow, e: Record.FileExtent): Boolean =
        o.id == e.objectId && o.start == e.offset && o.length == e.length && o.sha == e.sha256 && !o.ticketed && !o.erased
      def step(at: Long, previous: Option[Segment], objects: Option[Seek[Long,ObjectRow]]): IO[Unit] =
        if (at >= length) objects.traverse_(_.requireEnd) *> segments.requireEnd
        else unit(c => derive(c,binding,f.id,h,length,at,previous)).flatMap { derived =>
          val entering = previous.forall(_.end == at)
          val current: IO[Seek[Long,ObjectRow]] =
            if (!entering) IO.pure(objects.get)
            else objects.traverse_(_.requireEnd) *> segments.next.flatMap {
              case Some(row) if row == derived.segment => IO.pure(objectsOf(row.tail))
              case _ => mismatch(Kind.FileExtent)
            }
          current.flatMap { seek =>
            extents.next.flatMap {
              case Some(e: Record.FileExtent) if e == derived.extent =>
                seek.next.flatMap {
                  case Some(o) if same(o,e) =>
                    IO { tally.extents += 1 } *> read(e) *> step(at + e.length,Some(derived.segment),Some(seek))
                  case _ => mismatch(Kind.FileExtent)
                }
              case _ => mismatch(Kind.FileExtent)
            }
          }
        }
      step(0L,None,None)
    }
    // Every tail of the file the chain did not walk. A published tail with bytes is named by exactly one segment, and
    // every segment of the file was proved above to be on the chain. The two other states a writer leaves at a frozen
    // source hold no live byte: a published tail that ended where it began (a zero-byte publication), and a retired
    // tail every object of which was erased in order. A private tail and an unfinished erasure are refused by the freeze
    // itself; here they refuse too, and so does everything else.
    def leftovers(h: Holder): IO[Unit] = {
      def erasedRun(t: TailRow): IO[Unit] = {
        val objects = objectsOf(t.tail)
        def from(at: Long): IO[Unit] = objects.next.flatMap {
          case None => if (at == t.frontier) IO.unit else mismatch(Kind.FileExtent)
          // The object was named under a generation of this owner and file, and its id carries that generation's shard.
          case Some(o) if o.start == at && o.erased && o.ticketed && o.length > 0 && o.length <= t.frontier - at &&
            o.shard.contains(o.id.shard.value) => from(at + o.length)
          case Some(_) => mismatch(Kind.FileExtent)
        }
        from(t.base)
      }
      def named(t: TailRow): IO[Unit] = unit { c =>
        requireIndex(c.s,"ch_file_segments",SegmentByTail)
        c.one(tailSegmentQuery(c,t.tail))(r => (c.uuid(r,1),c.uuid(r,2),r.getInt(3),r.getLong(4),r.getLong(5)))
      }.flatMap {
        case Some((source,epoch,file,start,end)) if source == h.source && epoch == h.physical && file == f.id.file &&
          start == t.base && end == t.frontier && t.clean == t.base => IO.unit
        case _ => mismatch(Kind.FileExtent)
      }
      // No segment names a leftover, whatever file the segment is keyed by: the lookup is by tail.
      def unnamed(t: TailRow): IO[Unit] = unit { c =>
        requireIndex(c.s,"ch_file_segments",SegmentByTail)
        c.one(tailSegmentQuery(c,t.tail))(_ => ())
      }.flatMap(_.fold(IO.unit)(_ => mismatch(Kind.FileExtent)))
      // A tail starts at the epoch's frontier when it is reserved, and a frontier only moves by publication: its base is
      // zero or the end of a published segment of this file, and every segment of the file is on the chain by now.
      def boundary(base: Long): IO[Unit] =
        if (base == 0L) IO.unit
        else unit(c => c.one(segmentQuery(c,h.source,h.physical,f.id.file,base - 1))(_.getLong(2))).flatMap {
          case Some(end) if end == base => IO.unit
          case _ => mismatch(Kind.FileExtent)
        }
      def leftover(t: TailRow)(objects: IO[Unit]): IO[Unit] = unnamed(t) *> boundary(t.base) *> objects
      def classify(t: TailRow): IO[Unit] = t.state match {
        case "published" if t.frontier > t.base => named(t)
        case "published" if t.clean == t.base => leftover(t)(objectsOf(t.tail).requireEnd)
        case "retired" if t.clean == t.frontier => leftover(t)(erasedRun(t))
        case _ => mismatch(Kind.FileExtent)
      }
      val tails = new Seek[UUID,TailRow](tally,Census.Tails,
        after => unit { c =>
          requireIndex(c.s,"ch_file_tails",TailsBySource)
          rows(c,tailsQuery(c,h.source,after))(r => TailRow(c.uuid(r,1),c.uuid(r,2),r.getInt(3),c.text(r,4),r.getLong(5),r.getLong(6),r.getLong(7),
            try Some(GenerationKey(OwnerScope.valueOf(c.text(r,8)).ordinal,c.uuid(r,9),c.uuid(r,10))) catch { case _: IllegalArgumentException => None }))
        },_.tail)
      def admit(t: TailRow): IO[Unit] = t.key.fold(mismatch(Kind.FileExtent))(claim(_,t.tail))
      def loop: IO[Unit] = tails.next.flatMap {
        case None => IO.unit
        case Some(t) if t.epoch == h.physical && t.file == f.id.file => admit(t) *> classify(t) *> loop
        case Some(_) => loop
      }
      loop
    }
    unit(c => holder(c,f.id)).flatMap {
      case Some(h) => census(h) *> leftovers(h) *> IO(generations.clear())
      case None if length == 0 => IO.unit
      case None => refuse(Refusal.Placement,Kind.FileExtent)
    }
  }
}
