package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes, ObjectId, RootBinding, Sha256}
import chronicle.storage.transfer.{Backend, ExportWitness, NativeHead, Refusal, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.security.MessageDigest
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseEngine, ClickHouseFailure, Columns, Parameter, ReadView, Row, RuntimeInventory, SnapshotQuery, SnapshotTable}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

private[clickhouse] object ClickHouseTransferFileExtentsRead {
  import ClickHouseTransferArchiveValues.{check, checked, refuse}
  import ClickHouseFileRows.{Disposition, Owner, SliceProof, keyId}
  import ChronicleKinds.{FileObject, FileOwned, FileSpan, Rev, Seg, Source, Src, SrcBy}

  // Deliberately small, offline per-file envelope. No native names are consumed (additionalConsumed = 0).
  val MaxFileBytes: Long = 2L * RawFiles.BucketBytes
  private val MaxKeys = 32
  private val MaxRowBytes = 16L * 1024
  private val ScanRows = 65536L
  private val ScanBytes = 32L * BlockBytes
  private val ScanMemory = 64L * BlockBytes
  private val ReadLimitCodes = Set(158, 159, 241, 307)
  private val RootProbe = ObjectId(0L, 0L)

  final case class Cut(owner: String, revision: RevisionId, binding: UUID, file: FileId)
  final case class Census(extents: Int, proofs: Int, bytes: Long)

  /** The caller already owns and holds the offline root authority across each operation, including the final
    * witness check. In particular it excludes concurrent byte writers/reclaimers. This is only its read facet. */
  trait BoundReader {
    val binding: RootBinding
    def requireUnchanged(): Unit
    def read(id: ObjectId, offset: Long, length: Int): Array[Byte]
  }
  def borrowing(disk: DiskImmutableBytes): BoundReader = new BoundReader {
    val binding: RootBinding = disk.binding
    def read(id: ObjectId, offset: Long, length: Int): Array[Byte] = disk.read(id, offset, length)
    def requireUnchanged(): Unit = {
      // DiskImmutableBytes checks the live root, marker and objects directory before resolving a name. A
      // zero-byte point probe does that even without a selected file object; it never certifies object length.
      try { disk.read(RootProbe, 0L, 0); () }
      catch { case ByteFailure.Missing(id) if id == RootProbe => () }
    }
  }

  private final case class Extent(id: ObjectId, owner: Owner, proofs: Vector[SliceProof])
  private final case class Inventory(file: StoredFile, extents: Vector[Extent]) {
    def census: Census = Census(extents.size, extents.iterator.map(_.proofs.size).sum, file.bytes)
  }
  private def focus(cut: Cut): Key = extentKey(cut, 0L)
  private def extentKey(cut: Cut, offset: Long): Key = ClickHouseTransferArchiveFiles.fileKey(Logical.FileExtent, cut.file, Some(offset))

  private def room(answerBytes: Long, keys: Int): Long =
    ((answerBytes - 256L) / ((keys + 1L) * 8L) - 128L).max(0L).min(MaxRowBytes)

  /** Preflight the same text charge used by the largest keyed extent reads. */
  private[clickhouse] def readable(answerBytes: Long, row: Row): Boolean = {
    val c = row.columns
    val text = List(row.key, row.body, c.s1, c.s2).iterator.map(utf8(_).size.toLong).sum
    text + (c.a1.iterator ++ c.a2.iterator).map(s => utf8(s).size.toLong + 8L).sum <= room(answerBytes, MaxKeys)
  }

  /** Each snapshot query may read all versions under its prefixes, plus adjacent granules. LIMIT bounds
    * returned keys, not that physical scan. Apply both ceilings to every statement, also on point misses.
    * Variable-width rows are refused before transferring their bodies to this process. */
  private def rows(v: ReadView, k: Key, kind: Kind, prefixes: List[String],
      points: Boolean = false): Vector[Row] = {
    val names = if (points) prefixes.indices.map(i => s"{point$i:String}").mkString(",") else ""
    val where = if (points) s" WHERE key IN ($names)" else ""
    val limit = if (points) prefixes.size else MaxKeys
    val textRoom = room(v.maxAnswerBytes, limit)
    val args = List("room" -> Parameter.Whole(textRoom)) ++ Option.when(points)(prefixes.zipWithIndex.map((p, i) => s"point$i" -> Parameter.Text(p))).toList.flatten
    val charge = "length(key)+length(body)+length(s1)+length(s2)+arraySum(arrayMap(x -> length(x)+8,a1))+arraySum(arrayMap(x -> length(x)+8,a2))"
    // The snapshot CTE already projects t1 as integer microseconds, like the point decoder.
    val exclusive = if (prefixes == List("")) 1L else 0L // At a complement ceiling, refuse rather than answer clean.
    val sql = s"SELECT if(ok,key,'') AS locator,if(ok,body,'') AS payload,if(ok,s1,'') AS first,if(ok,s2,'') AS second, " +
      "n1,n2,t1,if(ok,a1,[]) AS a,if(ok,a2,[]) AS b,ok " +
      s"FROM (SELECT *,toUInt8($charge <= {room:UInt64}) AS ok FROM extent_rows$where ORDER BY key LIMIT ${limit + 1}) " +
      s"SETTINGS max_threads=1,max_rows_to_read=${ScanRows - exclusive},max_bytes_to_read=${ScanBytes - exclusive},max_memory_usage=${ScanMemory - exclusive},read_overflow_mode='throw'"
    val found = try {
      v.select(SnapshotQuery(sql, List(SnapshotTable.under("extent_rows", kind.name, prefixes)), args)) { row =>
        check(k, row.whole("ok") == 1, Refusal.Limit)
        Row(kind.name, row.text("locator"), row.text("payload"), Columns(row.text("first"), row.text("second"),
          row.whole("n1"), row.whole("n2"), row.whole("t1"), row.texts("a"), row.texts("b")))
      }
    } catch {
      case _: AnswerTooLarge => refuse(k, Refusal.Limit)
      case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes) => refuse(k, Refusal.Limit)
      case e: StorageFailure if e.failureClass == StorageFailureClass.UnitTooLong || e.failureClass == StorageFailureClass.UnitTooLarge =>
        refuse(k, Refusal.Limit)
    }
    check(k, found.size <= limit, Refusal.Limit)
    found
  }
  private def point(v: ReadView, k: Key, kind: Kind, key: String, missing: Refusal = Refusal.MissingLink): Row =
    rows(v, k, kind, List(key), points = true).headOption.getOrElse(refuse(k, missing))

  private def bytes[A](k: Key)(work: => A): A = try work catch {
    case _: ByteFailure.Binding => refuse(k, Refusal.RootAuthority)
    case _: ByteFailure => refuse(k, Refusal.InvalidBytes)
  }

  // Same native revision convention as on Store: a raw prefix state identifies an extendable epoch; otherwise
  // this revision is a legacy origin. On Files the binding is packed separately from that optional state.
  private def revision(k: Key, row: Row, root: RootBinding): (StoredRevision, ArchiveOrigin) = bytes(k) {
    val r = RevRow.value(row)
    val (bound, state) = RevRow.rawEncoding(r.rawState)
    check(k, bound.contains(root), Refusal.RootAuthority)
    check(k, row == RevRow.row(r) && r.segments >= 0)
    r -> (if (state.nonEmpty) ArchiveOrigin.Epoch(r.epoch) else ArchiveOrigin.Legacy(RevisionId(r.source, r.revision)))
  }

  private def segment(k: Key, row: Row, latest: StoredRevision): StoredSegment = {
    val seg = checked(k, Refusal.InvalidRecord)(SegRow.value(row))
    val rawStage = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Raw)
    check(k, seg.source == latest.source && seg.epoch == latest.epoch && seg.number < latest.segments && SegRow.row(seg) == row &&
      seg.stages(rawStage).isEmpty && seg.raw.map(_.file).distinct.size == seg.raw.size && seg.raw.forall { p =>
        latest.files.lift(p.file).exists(f => p.offset >= 0L && p.offset <= f.bytes && p.bytes > 0L && p.bytes <= f.bytes - p.offset)
      }, Refusal.InvalidDensity)
    seg
  }

  /** Joins the source-owned index, object points, the complete epoch's segment names and all buckets of the
    * selected file. The file prefix, unlike an enumerated list of occupied buckets, also sees extras after EOF.
    * Later native appends are checked against the latest retained cut of this epoch but never returned by an
    * earlier cut. No private upload/erase index is read, and unattached objects do not name a logical extent. */
  private def inventory(v: ReadView, cut: Cut, root: RootBinding): Inventory = {
    val k = focus(cut)
    val source = cut.revision.session
    check(k, cut.revision.revision > 0 && cut.file.file >= 0 && Keys.fits(cut.owner), Refusal.MissingLink)
    val sourceRow = point(v, k, Src, Src.key(source))
    val s = checked(k, Refusal.InvalidRecord)(SrcRow.value(sourceRow))
    check(k, sourceRow == SrcRow.row(s) && s.id == source && s.owner == cut.owner && !s.tombstone &&
      Keys.fits(s.key) && s.head >= cut.revision.revision, Refusal.MissingLink)
    check(k, point(v, k, Source, SourceRow.key(s.owner, s.key)) == SourceRow.row(s.owner, s.key, source), Refusal.MissingLink)
    val headRow = point(v, k, SrcBy, SrcBy.key(s.owner, source))
    val head = checked(k, Refusal.InvalidRecord)(SrcByRow.value(headRow))
    check(k, headRow == SrcByRow.row(head) && head.owner == s.owner && head.source == source && head.revision == s.head, Refusal.MissingLink)

    val revs = rows(v, k, Rev, List(Rev.prefix(source))).map(r => checked(k, Refusal.InvalidRecord)(revision(k, r, root)))
    check(k, revs.size == s.head && revs.zipWithIndex.forall { case ((r, _), i) => r.source == source && r.revision == i + 1 } &&
      revs.last._1.epoch == s.epoch, Refusal.InvalidDensity)
    val (r, origin) = revs(cut.revision.revision - 1)
    check(k, r.binding == cut.binding && origin == cut.file.origin, Refusal.MissingLink)
    val file = r.files.lift(cut.file.file).getOrElse(refuse(k, Refusal.MissingLink))
    check(k, file.bytes >= 0, Refusal.InvalidDensity)
    check(k, file.bytes <= MaxFileBytes, Refusal.Limit)
    val epochs = revs.map { case cut @ (rev, _) => rev.epoch -> cut }.toMap
    val (latest, latestOrigin) = epochs(r.epoch)
    val end = latest.files.lift(cut.file.file).getOrElse(refuse(k, Refusal.MissingLink))
    check(k, latestOrigin == origin && latest.segments >= r.segments && end.path == file.path && end.bytes >= file.bytes, Refusal.MissingLink)

    val indexed = rows(v, k, FileOwned, List(FileOwned.prefix(source))).map(row => checked(k, Refusal.InvalidRecord)(ClickHouseFileRows.ownedId(source, row)))
    val entries = if (indexed.isEmpty) Vector.empty else rows(v, k, FileObject, indexed.map(id => FileObject.key(keyId(id))).toList, points = true)
    val owners = entries.map { row =>
      val entry = checked(k, Refusal.InvalidRecord)(bytes(k)(ClickHouseFileRows.entry(root, row)))
      val o = entry.owner.filter(_.source == source).getOrElse(refuse(k, Refusal.MissingLink))
      check(k, entry.disposition == Disposition.Named && entry.id.shard.value == (o.generation.value.getMostSignificantBits >>> 56).toInt &&
        row == ClickHouseFileRows.objectRow(root, entry), Refusal.InvalidBytes)
      entry.id -> o
    }.toMap
    check(k, owners.keySet == indexed.toSet, Refusal.MissingLink)
    check(k, owners.valuesIterator.map(o => (o.epoch, o.segment, o.file)).toSet.size == owners.size, Refusal.InvalidDensity)
    val (here, elsewhere) = owners.toVector.partition((_, o) => o.epoch == r.epoch && o.file == cut.file.file)
    val matching = here.map { case pair @ (_, o) => (o.segment, o.start, o.length) -> pair }.toMap
    // An owner prefix covers other files/epochs too. Do not ignore a posting unless it actually names
    // a range in a retained segment there. Their file-proof censuses belong to their own cuts.
    if (elsewhere.nonEmpty) {
      val keys = elsewhere.map((_, o) => Seg.key(source, o.epoch, o.segment)).distinct.toList
      val other = rows(v, k, Seg, keys, points = true).map(row => row.key -> row).toMap
      elsewhere.foreach { (_, o) =>
        val row = other.getOrElse(Seg.key(source, o.epoch, o.segment), refuse(k, Refusal.MissingLink))
        val (retained, _) = epochs.getOrElse(o.epoch, refuse(k, Refusal.MissingLink))
        check(k, segment(k, row, retained).raw.contains(RawRange(o.file, o.start, o.length)), Refusal.MissingLink)
      }
    }

    val segments = rows(v, k, Seg, List(Seg.prefix(source, r.epoch)))
    check(k, segments.size == latest.segments, Refusal.InvalidDensity)
    var covered = 0L
    val named = segments.zipWithIndex.flatMap { (row, number) =>
      val seg = segment(k, row, latest)
      check(k, seg.number == number, Refusal.InvalidDensity)
      seg.raw.find(_.file == cut.file.file).map { part =>
        check(k, part.offset == covered && part.bytes <= end.bytes - covered, Refusal.InvalidDensity)
        covered += part.bytes
        matching.getOrElse((number, part.offset, part.bytes), refuse(extentKey(cut, part.offset), Refusal.MissingLink))
      }
    }
    check(k, covered == end.bytes && matching.size == named.size, Refusal.InvalidDensity)
    val selected = named.takeWhile(_._2.segment < r.segments)
    check(k, selected.lastOption.fold(0L)(_._2.end) == file.bytes, Refusal.InvalidDensity)

    val expected = named.iterator.flatMap { (id, o) =>
      ClickHouseFilePlacement.proofCuts(o.start, o.length).map((from, length) => (id, from, length))
    }.take(MaxKeys + 1).toVector
    check(k, expected.size <= MaxKeys, Refusal.Limit)
    val allProofs = rows(v, k, FileSpan, List(FileSpan.prefix(source, r.epoch, cut.file.file))).map { row =>
      val proof = checked(k, Refusal.InvalidBytes)(ClickHouseFileRows.sliceProof(source, r.epoch, cut.file.file, row.key, row.columns.s1, row.columns.n1, row.body))
      check(k, row == ClickHouseFileRows.span(source, r.epoch, cut.file.file, proof), Refusal.InvalidBytes)
      proof
    }
    check(k, allProofs.map(p => (p.id, p.from, p.length)) == expected, Refusal.InvalidDensity)
    val byObject = allProofs.groupBy(_.id)
    Inventory(file, selected.map((id, o) => Extent(id, o, byObject(id))))
  }
}

/** An unregistered per-file view, not a transfer entrance. The caller pairs an engine with the native
  * observer for its database, plus an already-bound reader. Obtain the raw snapshot through engine.read:
  * the runtime's implementation of a read view also implements WriteView, so its type cannot rule out
  * an uncommitted overlay. No snapshot or writer authority is held by this adapter between calls. */
private[clickhouse] final class ClickHouseTransferFileExtentsRead(engine: ClickHouseEngine, native: RuntimeInventory,
    reader: ClickHouseTransferFileExtentsRead.BoundReader) {
  import ClickHouseTransferFileExtentsRead.*
  import ClickHouseTransferArchiveValues.{check, digest, refuse}

  private def confirm(v: ReadView, at: ExportWitness.Target, k: Key): Unit = {
    check(k, v.head == at.head.generation, Refusal.TargetChanged)
    try reader.requireUnchanged() catch { case _: ByteFailure => refuse(k, Refusal.RootAuthority) }
    val target = TargetId(native.identity(), native.database, Backend.ClickHouse)
    val current = native.current().map(h => NativeHead(target, h.sequence, utf8(h.id)))
    check(k, at.reservation.target == target && current.contains(at.head), Refusal.TargetChanged)
  }
  private def checkedRoot[A](at: ExportWitness.Target, k: Key)(run: (ReadView, RootBinding) => A): IO[A] = engine.read { v =>
    val root = at.reservation.placement match {
      case Placement.Files(binding) => binding
      case _ => refuse(k, Refusal.Placement)
    }
    check(k, reader.binding == root && at.header.archive == root.archive, Refusal.RootAuthority)
    confirm(v, at, k)
    val row = point(v, k, ChronicleKinds.FileRoot, ClickHouseFileRows.RootKey, Refusal.RootAuthority)
    check(k, row == ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(root, ready = true)), Refusal.RootAuthority)
    val result = run(v, root)
    confirm(v, at, k)
    result
  }

  private def inspecting[A](at: ExportWitness.Target, cut: Cut)(run: Inventory => A): IO[A] =
    checkedRoot(at, focus(cut))((v, root) => run(inventory(v, cut, root)))

  /** Ruled whole-kind complement on a target reserved empty: a keyed read cannot see malformed or surplus keys
    * under unrelated prefixes. Cap physical rows, bytes and memory even when only a few keys are live. */
  private[clickhouse] def checkCoverage(at: ExportWitness.Target, binding: RootBinding, products: Vector[Row],
      directory: BoundReader => Unit): IO[Unit] = {
    val k = ClickHouseTransferArchiveFiles.fileKey(Logical.FileExtent, FileId(ArchiveOrigin.Epoch(binding.archive), 0), Some(0L))
    checkedRoot(at, k) { (v, root) =>
      check(k, root == binding, Refusal.RootAuthority)
      ClickHouseTransferExtentImport.requireReserved(v, k, at)
      val expected = products.groupBy(_.kind).withDefaultValue(Vector.empty)
      val revisions = expected(ChronicleKinds.Rev.name).map(row => RevRow.value(row) -> row)
      revisions.groupMap(_._1.source)(_._2).foreach { (source, saved) =>
        check(k, rows(v, k, ChronicleKinds.Rev, List(ChronicleKinds.Rev.prefix(source))) == saved.sortBy(_.key), Refusal.ManifestMismatch)
      }
      def shape(row: Row): Row = row.copy(columns = row.columns.copy(a1 = row.columns.a1.map(s => if (s.isEmpty) "" else "+")))
      revisions.map((r, _) => ChronicleKinds.Seg.prefix(r.source, r.epoch)).distinct.foreach { prefix =>
        val saved = expected(ChronicleKinds.Seg.name).filter(_.key.startsWith(prefix)).sortBy(_.key).map(shape)
        check(k, rows(v, k, ChronicleKinds.Seg, List(prefix)).map(shape) == saved, Refusal.ManifestMismatch)
      }
      ClickHouseTransferExtentImport.InventoryKinds.foreach { kind =>
        val actual = rows(v, k, kind, List(""))
        check(k, actual.size < MaxKeys, Refusal.Limit)
        check(k, actual.map(_.key).toSet == expected(kind.name).map(_.key).toSet, Refusal.ManifestMismatch)
      }
      directory(reader)
    }
  }

  /** Metadata-only admission for a future importer; the prefix census is complete but it certifies no bytes. */
  def census(at: ExportWitness.Target, cut: Cut): IO[Census] = inspecting(at, cut)(_.census)

  private def slice(k: Key, extent: Extent, p: ClickHouseFileRows.SliceProof): Array[Byte] = bytes(k) {
    val actual = reader.read(extent.id, p.from - extent.owner.start, p.length.toInt)
    check(k, actual.length == p.length && Sha256.fromBytes(MessageDigest.getInstance("SHA-256").digest(actual)) == p.sha,
      Refusal.InvalidBytes)
    actual
  }
  private def upperEnd(k: Key, extent: Extent): Unit = bytes(k) {
    // Reaching the advertised end is checked separately, by reading the whole extent or a zero-count lower
    // check. Reading one byte *after* that end must be Short, not missing and not a successful longer object.
    try { reader.read(extent.id, extent.owner.length, 1); refuse(k, Refusal.InvalidBytes) }
    catch { case ByteFailure.Short(id) if id == extent.id => () }
  }

  private def cursorIdentity(at: ExportWitness.Target, cut: Cut): Digest = Digest.hash(at.snapshot.bytes ++
    utf8(s"file-extents/${cut.revision.session}/${cut.revision.revision}/${cut.binding}/${cut.file.file}"))

  /** Stream the cut in proof-sized chunks and authenticate the file digest too, including on EOF. Per call
    * disk payload is capped by MaxFileBytes plus at most MaxKeys one-byte excess-length probes. A small page
    * or cursor does not lower the cost of checking the complement or the bytes before it. */
  def page(at: ExportWitness.Target, cut: Cut, after: Option[Cursor], bounds: Bounds): IO[Page] = inspecting(at, cut) { inv =>
    val k = focus(cut)
    val snapshot = cursorIdentity(at, cut)
    val start = after.fold(0) { cursor =>
      try cursor.check(Logical.FileExtent, snapshot) catch { case _: TransferFailure => refuse(k, Refusal.InvalidCursor) }
      cursor.position match {
        case CursorPosition.Keyset(last) =>
          val i = inv.extents.indexWhere(e => extentKey(cut, e.owner.start) == last)
          check(k, i >= 0, Refusal.InvalidCursor); i + 1
        case _ => refuse(k, Refusal.InvalidCursor)
      }
    }
    val fileHash = MessageDigest.getInstance("SHA-256")
    val records = inv.extents.map { extent =>
      val o = extent.owner
      val atExtent = extentKey(cut, o.start)
      val objectHash = MessageDigest.getInstance("SHA-256")
      extent.proofs.foreach { p =>
        val data = slice(atExtent, extent, p)
        objectHash.update(data)
        fileHash.update(data)
      }
      upperEnd(atExtent, extent)
      val sha = Digest(objectHash.digest().toVector)
      check(atExtent, sha.hex == o.sha.hex, Refusal.InvalidBytes)
      Record.FileExtent(cut.file, o.start, extent.id, 0L, o.length, sha, reader.binding)
    }
    check(k, Digest(fileHash.digest().toVector) == digest(k, inv.file.sha256), Refusal.InvalidBytes)
    var room = bounds.bytes
    val emitted = records.iterator.drop(start).take(bounds.records).takeWhile { record =>
      val size = encode(record).size
      val fits = size <= room
      if (fits) room -= size
      fits
    }.toVector
    val more = start + emitted.size < records.size
    check(k, !more || emitted.nonEmpty, Refusal.Limit)
    val result = Page(emitted, Option.when(more)(Cursor(Logical.FileExtent, snapshot, CursorPosition.Keyset(key(emitted.last)))))
    result.check(Logical.FileExtent, after, snapshot, bounds)
    result
  }

  def fileWindow(at: ExportWitness.Target, cut: Cut, offset: Long, length: Int): IO[Bytes] = inspecting(at, cut) { inv =>
    val k = focus(cut)
    check(k, offset >= 0L && offset <= inv.file.bytes && length >= 0 && length <= BlockBytes && length <= inv.file.bytes - offset,
      Refusal.InvalidBytes)
    val until = offset + length
    val result = new Array[Byte](length)
    if (length > 0) inv.extents.filter(e => e.owner.start < until && e.owner.end > offset).foreach { extent =>
      val atExtent = extentKey(cut, extent.owner.start)
      bytes(atExtent)(reader.read(extent.id, extent.owner.length, 0))
      upperEnd(atExtent, extent)
      val touched = extent.proofs.filter(p => p.from < until && p.until > offset)
      // A slice read returns the whole proof range. Check the independent object digest when those
      // reads already cover the object; never expand a partial proof set just to hash the object.
      val objectHash = Option.when(touched.size == extent.proofs.size)(MessageDigest.getInstance("SHA-256"))
      touched.foreach { p =>
        val data = slice(atExtent, extent, p)
        objectHash.foreach(_.update(data))
        val from = p.from.max(offset)
        System.arraycopy(data, (from - p.from).toInt, result, (from - offset).toInt, (p.until.min(until) - from).toInt)
      }
      objectHash.foreach(h => check(atExtent, Sha256.fromBytes(h.digest()) == extent.owner.sha, Refusal.InvalidBytes))
    }
    if (offset == 0L && length.toLong == inv.file.bytes) {
      val actual = Digest(MessageDigest.getInstance("SHA-256").digest(result).toVector)
      check(k, actual == digest(k, inv.file.sha256), Refusal.InvalidBytes)
    }
    result.toVector
  }
}
