package chronicle.storage.clickhouse

import chronicle.{EpochWriter, UploadValidation}
import chronicle.storage.files.{BoundedBlocks, LogicalView}
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.ReadView

private[clickhouse] object ClickHouseTransferArchiveFiles {
  import ClickHouseTransferArchiveValues.*

  def fileKey(kind: Kind, id: FileId, offset: Option[Long] = None): Key =
    Key(kind, Vector(Part.Archive(id.origin), Part.Num(id.file)) ++ offset.map(Part.Num.apply))

  /** A byte window may begin or end inside a scalar. Only the native storage rows, not their slices, are text. */
  def window(view: ReadView, owner: String, cut: StoredRevision, id: FileId, offset: Long, length: Int): Bytes = {
    val key = fileKey(Kind.File, id)
    val origin = ClickHouseTransferArchiveProducts.origin(cut)
    check(key, origin == id.origin && id.file >= 0 && id.file < cut.files.size, Refusal.MissingLink)
    val end = cut.files(id.file).bytes
    check(key, offset >= 0 && length >= 0 && length <= BlockBytes && offset <= end && length <= end - offset, Refusal.InvalidBytes)
    val native = RawFiles.NativeExtent(owner, LogicalView(cut.source, cut.epoch, id.file, end), cut.segments)
    if (length == 0) Vector.empty
    else {
      val cap = RawFiles.windowBytes(view.maxAnswerBytes)
      check(key, cap > 0, Refusal.Limit)
      checked(key, Refusal.InvalidBytes) {
        Iterator.iterate(0)(_ + cap).takeWhile(_ < length).flatMap { consumed =>
          val take = (length - consumed).min(cap)
          RawFiles.Native.window(view, native, offset + consumed, offset + consumed + take).iterator
        }.toVector
      }
    }
  }

  /** Call after validating the exact supplied grid. Cut a bounded batch of committed windows into native rows;
    * the caller chooses transfer slices at scalar boundaries (use at most three bytes of next-window lookahead).
    * This method never treats a wire block ending midway through a scalar as a valid native row. */
  def prepare(id: FileId, source: UUID, epoch: UUID, writer: UUID, offset: Long, firstOrdinal: Long,
    expectedBytes: Int, windows: Iterator[Bytes], maxPreparedBytes: Int): RawFiles.AtFile = {
    val key = fileKey(Kind.File, id)
    val bound = id.origin match {
      case ArchiveOrigin.Epoch(actual) => actual == epoch
      case ArchiveOrigin.Legacy(revision) => revision.session == source
    }
    check(key, bound, Refusal.MissingLink)
    check(key, expectedBytes > 0 && expectedBytes <= maxPreparedBytes, Refusal.Limit)
    check(key, offset >= 0 && offset <= Long.MaxValue - expectedBytes && firstOrdinal >= 0 && id.file >= 0, Refusal.InvalidBytes)
    val input = windows.flatMap(_.iterator)
    val chunks = new Iterator[Array[Byte]] {
      private var total = 0
      private val scalarBytes = new Array[Byte](4)
      private var pending = 0
      def hasNext: Boolean = pending > 0 || input.hasNext
      private def scalar(): Int = {
        val first = input.next()
        val b = first & 0xff
        val size = if (b < 0x80) 1 else if (b >= 0xc2 && b <= 0xdf) 2 else if (b >= 0xe0 && b <= 0xef) 3
          else if (b >= 0xf0 && b <= 0xf4) 4 else refuse(key, Refusal.InvalidBytes)
        check(key, size <= expectedBytes - total, Refusal.InvalidBytes)
        scalarBytes(0) = first
        var i = 1
        while (i < size) {
          check(key, input.hasNext, Refusal.InvalidBytes)
          scalarBytes(i) = input.next(); i += 1
        }
        total += size
        size
      }
      def next(): Array[Byte] = {
        val out = new ByteArrayOutputStream(math.min(EpochWriter.segmentBytes, expectedBytes))
        if (pending > 0) { out.write(scalarBytes, 0, pending); pending = 0 }
        while (pending == 0 && input.hasNext && out.size() < EpochWriter.segmentBytes) {
          val size = scalar()
          if (size > EpochWriter.segmentBytes - out.size()) pending = size else out.write(scalarBytes, 0, size)
        }
        out.toByteArray
      }
    }
    val token = RawFiles.token(source, epoch, writer)
    val plan = checked(key, Refusal.InvalidBytes)(RawFiles.Native.prepare(token, BoundedBlocks(expectedBytes.toLong, None, chunks)))
    RawFiles.AtFile(id.file, offset, firstOrdinal, plan)
  }

  /** Independent expected key rows from bounded raw windows. Keeps only one record (including across window
    * boundaries). Bare CR is also a terminator; the LF of CRLF cannot start a second nonempty record. */
  def recordDigests(key: Key, windows: Iterator[Bytes], maxLineBytes: Int): Iterator[Vector[Digest]] = {
    val input = windows.flatMap(_.iterator).buffered
    val lines = new Iterator[Vector[Digest]] {
      private def separator(b: Byte): Boolean = b == 10 || b == 13
      def hasNext: Boolean = {
        while (input.hasNext && separator(input.head)) input.next()
        input.hasNext
      }
      def next(): Vector[Digest] = {
        if (!hasNext) throw new NoSuchElementException("raw record")
        val out = new ByteArrayOutputStream
        while (input.hasNext && !separator(input.head)) {
          check(key, out.size() < maxLineBytes, Refusal.Limit)
          out.write(input.next().toInt)
        }
        val json = checked(key, Refusal.InvalidBytes) {
          val text = UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray)).toString
          io.circe.parser.parse(text).fold(_ => refuse(key, Refusal.InvalidBytes), identity)
        }
        UploadValidation.parentKeys(List("id", "uuid").flatMap(json.hcursor.get[String](_).toOption).distinct)
          .map(value => Digest.hash(value.getBytes(UTF_8).toVector)).sortBy(_.hex).toVector
      }
    }
    lines
  }
}

/** The bound physical facet of one held root, as the Files readback and the parents interface see it: authenticated
  * windows of a cut's file, the extents that name them, and the resumable state of an epoch cut rebuilt from the
  * bytes. It enters no engine: every row comes from the view it is given, every byte through the borrowed reader and
  * through an extent's own proof slices, each compared with its stored digest. No byte of a prefix is kept in a native
  * row; the last `length % 64` bytes of a cut are read here from the directory.
  *
  * Reads are keyed by the prefixes the Files rows are written under (segments of the epoch, objects owned by the
  * source, spans of the epoch's file); the whole-kind reads of `complement` are capped, and refuse beyond the cap. */
private[clickhouse] final class ClickHouseTransferFilesDirectory(val root: chronicle.storage.files.RootBinding,
    reader: ClickHouseTransferFileExtentsRead.BoundReader) {
  import chronicle.ResumableSha256
  import chronicle.storage.files.{ByteFailure, ObjectId, Sha256}
  import java.security.MessageDigest
  import ponygirls.clickhouse.KeyRange
  import ChronicleKinds.{FileObject, FileOwned, FileSpan, Seg}
  import ClickHouseFileRows.{Disposition, Owner, SliceProof, keyId}
  import ClickHouseTransferArchiveValues.*
  import ClickHouseTransferFilesDirectory.*

  private def disk[A](k: Key)(work: => A): A = try work catch {
    case _: ByteFailure.Binding => refuse(k, Refusal.RootAuthority)
    case _: ByteFailure => refuse(k, Refusal.InvalidBytes)
  }
  def requireUnchanged(k: Key): Unit = {
    check(k, reader.binding == root, Refusal.RootAuthority)
    disk(k)(reader.requireUnchanged())
  }
  private def sha(bytes: Array[Byte]): Array[Byte] = MessageDigest.getInstance("SHA-256").digest(bytes)

  /** The extents that name `file` at this cut, in file order: the epoch's retained segments name the ranges, the
    * source's owned objects name the objects, the epoch's spans name the proofs. Every row must be exactly the
    * row the importer writes; a range without its object, an object without its range, or a proof set that is
    * not the cut grid of its object is a refusal. */
  def extents(view: ReadView, k: Key, cut: StoredRevision, file: Int): Vector[Named] = {
    check(k, file >= 0 && file < cut.files.size, Refusal.MissingLink)
    check(k, cut.segments >= 0 && cut.segments <= MaxNamed, Refusal.Limit)
    val end = cut.files(file).bytes
    val rawSlot = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Raw)
    val source = cut.source
    val held = view.range(KeyRange(Seg.name, Seg.prefix(source, cut.epoch), None, cut.segments + 1, reverse = false))
    check(k, held.size >= cut.segments, Refusal.InvalidDensity)
    var covered = 0L
    val ranges = held.take(cut.segments).zipWithIndex.flatMap { (row, number) =>
      val seg = checked(k, Refusal.InvalidRecord)(SegRow.value(row))
      check(k, SegRow.row(seg) == row && seg.source == source && seg.epoch == cut.epoch && seg.number == number &&
        seg.stages(rawSlot).isEmpty && seg.raw.map(_.file).distinct.size == seg.raw.size, Refusal.InvalidDensity)
      seg.raw.find(_.file == file).map { part =>
        check(k, part.offset == covered && part.bytes > 0L && part.bytes <= end - covered, Refusal.InvalidDensity)
        covered += part.bytes
        number -> part
      }
    }
    check(k, covered == end, Refusal.InvalidDensity)
    if (ranges.isEmpty) Vector.empty
    else {
      val indexed = view.range(KeyRange(FileOwned.name, FileOwned.prefix(source), None, MaxNamed + 1, reverse = false))
      check(k, indexed.size <= MaxNamed, Refusal.Limit)
      val entries = indexed.map { row =>
        val id = checked(k, Refusal.InvalidRecord)(ClickHouseFileRows.ownedId(source, row))
        val stored = view.get(FileObject.name, FileObject.key(keyId(id))).getOrElse(refuse(k, Refusal.MissingLink))
        val entry = checked(k, Refusal.InvalidRecord)(disk(k)(ClickHouseFileRows.entry(root, stored)))
        check(k, entry.id == id && stored == ClickHouseFileRows.objectRow(root, entry), Refusal.InvalidBytes)
        entry
      }
      val owners = entries.flatMap(e => e.owner.filter(_.source == source).map(o => (o.epoch, o.segment, o.file, o.start, o.length) -> (e, o))).toMap
      val named = ranges.map { (number, part) =>
        val (entry, o) = owners.getOrElse((cut.epoch, number, file, part.offset, part.bytes), refuse(k, Refusal.MissingLink))
        check(k, entry.disposition == Disposition.Named && entry.id.shard.value == (o.generation.value.getMostSignificantBits >>> 56).toInt,
          Refusal.InvalidBytes)
        entry.id -> o
      }
      val spans = view.range(KeyRange(FileSpan.name, FileSpan.prefix(source, cut.epoch, file), None, MaxNamed + 1, reverse = false))
      check(k, spans.size <= MaxNamed, Refusal.Limit)
      val proofs = spans.map { row =>
        val p = checked(k, Refusal.InvalidBytes)(ClickHouseFileRows.sliceProof(source, cut.epoch, file, row.key, row.columns.s1, row.columns.n1, row.body))
        check(k, row == ClickHouseFileRows.span(source, cut.epoch, file, p), Refusal.InvalidBytes)
        p
      }.groupBy(_.id)
      named.map { (id, o) =>
        val mine = proofs.getOrElse(id, Vector.empty)
        check(k, mine.map(p => (p.from, p.length)) == ClickHouseFilePlacement.proofCuts(o.start, o.length).toVector, Refusal.InvalidDensity)
        Named(id, o, mine)
      }
    }
  }

  private def slice(k: Key, e: Named, p: SliceProof): Array[Byte] = disk(k) {
    val actual = reader.read(e.id, p.from - e.owner.start, p.length.toInt)
    check(k, actual.length == p.length && Sha256.fromBytes(sha(actual)) == p.sha, Refusal.InvalidBytes)
    actual
  }
  /** The exact physical end: reading at the advertised length gives nothing, one byte further is short. */
  private def closed(k: Key, e: Named): Unit = disk(k) {
    reader.read(e.id, e.owner.length, 0)
    try { reader.read(e.id, e.owner.length, 1); refuse(k, Refusal.InvalidBytes) }
    catch { case ByteFailure.Short(id) if id == e.id => () }
  }

  /** Bytes [offset, offset + length) of `file` at this cut, each slice authenticated, and the whole file against
    * the cut's digest when the window is the whole file. */
  def window(view: ReadView, k: Key, cut: StoredRevision, file: Int, offset: Long, length: Int): Bytes = {
    val named = extents(view, k, cut, file)
    val end = cut.files(file).bytes
    check(k, offset >= 0L && length >= 0 && offset <= end && length <= end - offset, Refusal.InvalidBytes)
    val until = offset + length
    val out = new Array[Byte](length)
    if (length > 0) named.filter(e => e.owner.start < until && e.owner.end > offset).foreach { e =>
      closed(k, e)
      val touched = e.proofs.filter(p => p.from < until && p.until > offset)
      val whole = Option.when(touched.size == e.proofs.size)(MessageDigest.getInstance("SHA-256"))
      touched.foreach { p =>
        val data = slice(k, e, p)
        whole.foreach(_.update(data))
        val from = p.from.max(offset)
        System.arraycopy(data, (from - p.from).toInt, out, (from - offset).toInt, (p.until.min(until) - from).toInt)
      }
      whole.foreach(h => check(k, Sha256.fromBytes(h.digest()) == e.owner.sha, Refusal.InvalidBytes))
    }
    if (offset == 0L && length.toLong == end) check(k, Digest(sha(out).toVector).hex == cut.files(file).sha256, Refusal.InvalidBytes)
    out.toVector
  }

  /** The resumable state of an epoch cut, whole: the stored midstate plus the pending tail read from the directory. */
  def state(view: ReadView, k: Key, cut: StoredRevision): Option[Bytes] = {
    val (bound, midstate) = checked(k, Refusal.InvalidRecord)(RevRow.rawEncoding(cut.rawState))
    check(k, bound.contains(root), Refusal.RootAuthority)
    midstate.map { text =>
      check(k, cut.files.size == 1, Refusal.InvalidDensity)
      val length = cut.files.head.bytes
      check(k, ClickHouseFilePlacement.validMidstate(text, length), Refusal.InvalidBytes)
      val pending = ClickHouseFilePlacement.pendingBytes(length)
      val tail = if (pending == 0) Vector.empty[Byte] else window(view, k, cut, 0, length - pending, pending)
      val resumed = checked(k, Refusal.InvalidBytes)(ResumableSha256.resume(Content.unhex(text) ++ tail.toArray))
      check(k, resumed.length == length && Content.hex(resumed.digest) == cut.files.head.sha256, Refusal.InvalidBytes)
      resumed.state.toVector
    }
  }

  /** The final extents of an origin's greatest cut, each read whole: every proof slice, the object digest and the
    * physical end. */
  def records(view: ReadView, k: Key, origin: ArchiveOrigin, cut: StoredRevision): Vector[Record.FileExtent] =
    cut.files.indices.flatMap { file =>
      extents(view, k, cut, file).map { e =>
        closed(k, e)
        val h = MessageDigest.getInstance("SHA-256")
        e.proofs.foreach(p => h.update(slice(k, e, p)))
        val digest = h.digest()
        check(k, Sha256.fromBytes(digest) == e.owner.sha, Refusal.InvalidBytes)
        new Record.FileExtent(FileId(origin, file), e.owner.start, e.id, 0L, e.owner.length, Digest(digest.toVector), root)
      }
    }.toVector

  /** Whole-kind complement of the file rows: the root, and every object, owner and span row the cuts name and
    * no other. A keyed read cannot see a stray row under an unrelated prefix. */
  def complement(view: ReadView, k: Key, named: Vector[(java.util.UUID, java.util.UUID, Int, Vector[Named])]): Unit = {
    check(k, view.get(ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey).contains(ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(root, ready = true))),
      Refusal.RootAuthority)
    def held(kind: chronicle.storage.clickhouse.Kind): Set[String] = {
      val rows = view.range(KeyRange(kind.name, "", None, MaxNamed + 1, reverse = false))
      check(k, rows.size <= MaxNamed, Refusal.Limit)
      rows.map(_.key).toSet
    }
    val expected = named.flatMap { (source, epoch, file, extents) =>
      extents.map(e => (FileObject.key(keyId(e.id)), FileOwned.key(source, keyId(e.id)),
        e.proofs.map(p => ClickHouseFileRows.span(source, epoch, file, p).key)))
    }
    check(k, held(FileObject) == expected.map(_._1).toSet, Refusal.ManifestMismatch)
    check(k, held(FileOwned) == expected.map(_._2).toSet, Refusal.ManifestMismatch)
    check(k, held(FileSpan) == expected.flatMap(_._3).toSet, Refusal.ManifestMismatch)
  }
}
private[clickhouse] object ClickHouseTransferFilesDirectory {
  final case class Named(id: chronicle.storage.files.ObjectId, owner: ClickHouseFileRows.Owner, proofs: Vector[ClickHouseFileRows.SliceProof])
  /** The dark envelope's walks: no archive here names more objects or proofs than the extent importer admits. */
  val MaxNamed = 32
}
