package chronicle.storage.clickhouse

import chronicle.{AccountReading, Check, DomainError, EpochWriter, RawStore, StorageFailure, StorageFailureClass}
import chronicle.api.{RawFile, RawFileInfo, RawManifest, RawResult}
import chronicle.storage.files.{BoundedBlocks, ExtentOwner, ExtentPlacement, LogicalView, OwnerIdentity, OwnerScope, Shard, WriterGeneration, WriterToken}
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{Base64, UUID}
import ponygirls.clickhouse.{Columns, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable, Stage, StagedRow, StagedValue, Staging, WriteView}
import scala.collection.mutable

private[clickhouse] object RawFiles {
  import ChronicleKinds.{PurgeQ, RawSpan, Rev, Seg}

  val MaxIngestBytes: Long = 128L * 1024 * 1024
  val BucketBytes: Long = 64L * 1024
  private val PageRows = 32
  private val WireRowRoom = 512L
  private val StageIdBytes = 13 + 1 + 36
  val StageWidthPlaceholder: String = "a" * StageIdBytes
  private val RawSlot = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Raw)

  def oversized(state: String, detail: String): Nothing =
    throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(state), new IllegalArgumentException(detail))
  private def consistent(ok: Boolean): Unit = Check(ok, "internal", "inconsistent native raw coverage")
  private def broken(): Nothing = throw DomainError("internal", "inconsistent native raw coverage")
  private def scalarBytes(code: Int): Int = if (code < 0x80) 1 else if (code < 0x800) 2 else if (code < 0x10000) 3 else 4
  def utf8Bytes(text: String, from: Int): Long = utf8Bytes(text, from, text.length)
  private def utf8Bytes(text: String, from: Int, until: Int): Long = {
    var (at, bytes) = (from, 0L)
    while (at < until) {
      val code = text.codePointAt(at)
      at += Character.charCount(code)
      bytes += scalarBytes(code)
    }
    bytes
  }
  /** Keep ordinary lines intact as before. Break a long line only where it cannot fit an empty row; the next
    * row begins at its continuation, never in the middle of a scalar. */
  def blocks(text: String, from: Int, bytes: Long): BoundedBlocks = BoundedBlocks(bytes, None, new Iterator[Array[Byte]] {
    private var at = from
    private var lineEnd = at
    private var remaining = 0L
    def hasNext: Boolean = at < text.length
    def next(): Array[Byte] = {
      if (!hasNext) throw new NoSuchElementException("raw blocks")
      val start = at
      val cap = EpochWriter.segmentBytes
      var bytes = 0
      var finished = false
      while (hasNext && !finished) {
        if (at == lineEnd) {
          val newline = text.indexOf('\n', at)
          lineEnd = if (newline < 0) text.length else newline + 1
          remaining = utf8Bytes(text, at, lineEnd)
        }
        if (remaining <= cap - bytes) {
          bytes += remaining.toInt
          at = lineEnd
        } else {
          if (at == start) {
            var width = scalarBytes(text.codePointAt(at))
            while (bytes + width <= cap) {
              bytes += width
              at += Character.charCount(text.codePointAt(at))
              width = scalarBytes(text.codePointAt(at))
            }
            remaining -= bytes
          }
          finished = true
        }
      }
      text.substring(start, at).getBytes(UTF_8)
    }
  })

  final case class Chunk(text: String, length: Int)
  final case class FilePlan(token: WriterToken, length: Long, lengths: Vector[Int], data: Vector[String])
  final case class AtFile(file: Int, offset: Long, firstOrdinal: Long, plan: FilePlan) {
    /** The queued naming unit needs offsets and lengths only, never the staged strings. */
    def indexOnly: AtFile = copy(plan = plan.copy(data = Vector.empty))
    def rows: Iterator[StagedRow] = {
      var start = offset
      consistent(plan.data.size == plan.lengths.size)
      plan.data.iterator.zip(plan.lengths.iterator).zipWithIndex.map { case ((text, length), index) =>
        val row = StagedRow(firstOrdinal + index, List(file.toString, start.toString, text).map(StagedValue.Text(_)))
        start += length
        row
      }
    }
    def index(number: Int, stage: String): Iterator[Row] = {
      var start = offset
      val identity = plan.token.owner
      plan.lengths.iterator.zipWithIndex.flatMap { (length, index) =>
        val from = start
        start += length
        ((from / BucketBytes) to ((start - 1) / BucketBytes)).iterator.map { bucket =>
          Row(RawSpan.name, RawSpan.key(identity.source, identity.scopeId, file, bucket, from), "",
            Columns.empty.copy(s1 = stage, s2 = number.toString, n1 = length.toLong, n2 = firstOrdinal + index))
        }
      }
    }
  }
  final case class Naming(view: WriteView, segment: StoredSegment, file: AtFile)
  final case class NativeExtent(owner: String, logical: LogicalView, segments: Int)

  object Native extends ExtentPlacement[ReadView, Naming] {
    type Prepared = FilePlan
    type Extent = NativeExtent
    def prepare(token: WriterToken, blocks: BoundedBlocks): Prepared = {
      val digest = blocks.expectedSha256.map(_ => MessageDigest.getInstance("SHA-256"))
      var length = 0L
      val chunks = blocks.blocks.map { bytes =>
        consistent(bytes.nonEmpty && bytes.length <= EpochWriter.segmentBytes && bytes.length <= blocks.length - length)
        digest.foreach(_.update(bytes))
        length += bytes.length
        val text = new String(bytes, UTF_8)
        consistent(java.util.Arrays.equals(text.getBytes(UTF_8), bytes))
        Chunk(text, bytes.length)
      }.toVector
      consistent(length == blocks.length)
      blocks.expectedSha256.foreach(sha => consistent(Content.hex(digest.get.digest()) == sha.hex))
      FilePlan(token, length, chunks.map(_.length), chunks.map(_.text))
    }
    def name(w: Naming, owner: ExtentOwner, logicalOffset: Long, prepared: Prepared): Unit = {
      val file = w.file
      consistent(file.plan == prepared && prepared.token.owner == owner.identity && file.file == owner.fileIndex && file.offset == logicalOffset)
      val segment = w.segment
      consistent(owner.identity == OwnerIdentity(segment.source, OwnerScope.Epoch, segment.epoch) &&
        segment.raw.contains(RawRange(file.file, file.offset, prepared.length)))
      val stage = segment.stages(RawSlot)
      consistent(stage.nonEmpty)
      file.index(segment.number, stage).foreach(w.view.put)
    }
    def window(r: ReadView, extent: Extent, from: Long, until: Long): Array[Byte] = readWindow(r, extent, from, until)
    // Native retirement work is source-wide and already recorded by the tombstone's purge queue.
    def retire(w: Naming, owner: ExtentOwner): Unit =
      consistent(w.view.get(PurgeQ.name, PurgeQ.key(owner.identity.source)).nonEmpty)
  }

  def token(source: UUID, epoch: UUID, writer: UUID): WriterToken =
    WriterToken(OwnerIdentity(source, OwnerScope.Epoch, epoch), WriterGeneration(writer), Shard((writer.getMostSignificantBits >>> 56).toInt))

  // Match Stage's compact JSONEachRow fields. The ids are fixed width before a stage exists.
  private val StageFixedBytes = "{\"namespace\":,\"source\":,\"stage\":,\"ordinal\":,\"file\":,\"byte_offset\":,\"content\":}\n".length
  private val MaxStageBatchBytes = 16L * 1024 * 1024
  private def encoded(owner: String, source: UUID, row: StagedRow): Long =
    StageFixedBytes + Measure.json(owner) + Measure.json(source.toString) + Measure.json(StageWidthPlaceholder) + row.ordinal.toString.length +
      row.values.iterator.collect { case StagedValue.Text(value) => Measure.json(value) }.sum

  def payload(owner: String, source: UUID, files: List[AtFile], rowBytes: Long): Vector[(StagedRow, Long)] =
    files.iterator.flatMap(_.rows).map { row =>
      val bytes = encoded(owner, source, row)
      if (bytes > rowBytes) oversized("staged-row", s"a raw staged row needs $bytes bytes; one staged row takes $rowBytes")
      row -> bytes
    }.toVector

  def stage(staging: Staging, owner: String, source: UUID, payload: Vector[(StagedRow, Long)]): Option[Stage] = Option.when(payload.nonEmpty) {
    val stage = staging.open(ChronicleTables.Raw, owner, source.toString)
    val batch = mutable.ArrayBuffer.empty[StagedRow]
    var bytes = 0L
    def flush(): Unit = {
      stage.insert(batch.toVector)
      batch.clear(); bytes = 0L
    }
    payload.foreach { (row, size) =>
      if (batch.nonEmpty && (bytes + size > MaxStageBatchBytes || batch.size >= Content.BatchRows)) flush()
      batch += row; bytes += size
    }
    flush()
    stage
  }

  def indexRows(files: List[AtFile], segment: Int): Iterator[Row] = files.iterator.flatMap(_.index(segment, StageWidthPlaceholder))

  def maxControlLine(row: Row): Long = {
    // Bound the engine's fixed JSON fields, two 128-byte ASCII ids and up to 20 digits per number.
    val framing = 768L
    val values = List(row.kind, row.key, row.body, row.columns.s1, row.columns.s2)
    framing + values.iterator.map(Measure.json).sum + (row.columns.a1 ++ row.columns.a2).iterator.map(Measure.json(_) + 1).sum
  }

  def size(files: List[AtFile], segment: Int, rowJson: Int): (Long, Long) = {
    var (rows, bytes) = (0L, 0L)
    indexRows(files, segment).foreach { row =>
      if (maxControlLine(row) > rowJson) oversized("raw-index", s"the offset row can exceed the $rowJson byte control row bound")
      rows += 1
      bytes += Measure.of(row)
    }
    (rows, bytes)
  }

  /** Leave room for base64 expansion independently of the size of the raw result across statements. */
  def windowBytes(answer: Long): Int = math.min(EpochWriter.segmentBytes.toLong, (answer - WireRowRoom) / 4).toInt

  private final case class Span(start: Long, length: Long, stage: String, segment: Int, ordinal: Long) {
    def end: Long = start + length
  }
  private final case class Slice(span: Span, from: Long, until: Long)

  /** A byte window visits only its bucket prefixes. An index row crossing buckets is checked in each bucket and
    * its adjacent slices are coalesced before fetching bytes. Later append rows start at or beyond this pin's end. */
  private def spans(view: ReadView, extent: NativeExtent, from: Long, until: Long): Iterator[Slice] = {
    val logical = extent.logical
    val pageSize = math.min(PageRows.toLong, view.maxAnswerBytes / WireRowRoom).toInt
    val first = from / BucketBytes
    val last = (until - 1) / BucketBytes
    val prefixes = (first to last).toList.map(RawSpan.prefix(logical.source, logical.epoch, logical.fileIndex, _))
    val table = SnapshotTable.under("spans", RawSpan.name, prefixes)
    val startAt = prefixes.head.length + 1L
    var next = from
    def page(after: String): Vector[(String, Long, Span)] = view.select(SnapshotQuery(
      "SELECT key, toUInt64OrZero(substring(key, {keyStart:UInt64})) AS start, n1 AS bytes, s1 AS stage, s2 AS segment, n2 AS ordinal FROM spans " +
        "WHERE key > {after:String} AND start < {end:UInt64} AND (start >= {begin:UInt64} OR n1 > {begin:UInt64} - start) " +
        "ORDER BY key LIMIT {page:UInt32}", List(table), List("keyStart" -> Parameter.Whole(startAt), "after" -> Parameter.Text(after),
        "begin" -> Parameter.Whole(from), "end" -> Parameter.Whole(until), "page" -> Parameter.Whole(pageSize.toLong)))) { row =>
      val key = row.text("key")
      val bucket = key.split('/').lift(3).flatMap(_.toLongOption).getOrElse(broken())
      val start = row.whole("start")
      val length = row.whole("bytes")
      val segment = row.text("segment").toIntOption.getOrElse(broken())
      val ordinal = row.whole("ordinal")
      val stage = row.text("stage")
      consistent(bucket >= first && bucket <= last && start >= 0 && length > 0 && length <= EpochWriter.segmentBytes && start <= logical.committedEnd - length &&
        segment >= 0 && segment < extent.segments && ordinal >= 0 && ordinal <= 0xffffffffL && stage.length == StageIdBytes)
      consistent(key == RawSpan.key(logical.source, logical.epoch, logical.fileIndex, bucket, start))
      (key, bucket, Span(start, length, stage, segment, ordinal))
    }
    val found = Iterator.iterate(page(prefixes.head))(rows => if (rows.size == pageSize) page(rows.last._1) else Vector.empty).takeWhile(_.nonEmpty).flatten
    found.map { (_, bucket, span) =>
      val bucketStart = bucket * BucketBytes
      val bucketEnd = bucketStart + (Long.MaxValue - bucketStart).min(BucketBytes)
      val slice = Slice(span, span.start.max(from).max(bucketStart), span.end.min(until).min(bucketEnd))
      consistent(slice.from == next && slice.until > next)
      next = slice.until
      slice
    } ++ Iterator.single(()).flatMap { _ => consistent(next == until); Iterator.empty }
  }

  private def readWindow(view: ReadView, extent: NativeExtent, from: Long, until: Long): Array[Byte] = {
    val logical = extent.logical
    consistent(from >= 0 && until > from && until <= logical.committedEnd && until - from <= windowBytes(view.maxAnswerBytes))
    val bytes = new Array[Byte]((until - from).toInt)
    val input = spans(view, extent, from, until).buffered
    val joined = new Iterator[Slice] {
      def hasNext: Boolean = input.hasNext
      def next(): Slice = {
        val first = input.next()
        var end = first.until
        while (input.hasNext && input.head.span == first.span && input.head.from == end) end = input.next().until
        first.copy(until = end)
      }
    }
    // Extra per-row JSON fields cannot consume the margin reserved for base64, even with one-byte slices.
    val batchSize = math.min(PageRows.toLong, view.maxAnswerBytes / (WireRowRoom * 4)).toInt
    joined.grouped(batchSize).foreach { group =>
      val keys = group.map(s => Seg.key(logical.source, logical.epoch, s.span.segment)).distinct.toVector
      val table = SnapshotTable.under("owners", Seg.name, keys.toList)
      val entries = group.zipWithIndex
      def exact(i: Int): String = s"(stage = {stage$i:String} AND ordinal = {ord$i:UInt32})"
      val offsets = entries.map((_, i) => s"${exact(i)}, {offset$i:UInt32}").mkString(", ")
      val lengths = entries.map((_, i) => s"${exact(i)}, {take$i:UInt32}").mkString(", ")
      val params = List("owner" -> Parameter.Text(extent.owner), "source" -> Parameter.Text(logical.source.toString),
        "rows" -> Parameter.Whole(group.size + 1L), "fileIndex" -> Parameter.Whole(logical.fileIndex.toLong)) ++
        entries.toList.flatMap { (slice, i) => List(s"stage$i" -> Parameter.Text(slice.span.stage), s"ord$i" -> Parameter.Whole(slice.span.ordinal),
          s"offset$i" -> Parameter.Whole(slice.from - slice.span.start + 1), s"take$i" -> Parameter.Whole(slice.until - slice.from),
          s"key$i" -> Parameter.Text(Seg.key(logical.source, logical.epoch, slice.span.segment)),
          s"start$i" -> Parameter.Whole(slice.span.start), s"end$i" -> Parameter.Whole(slice.span.end)) }
      val named = entries.map((_, i) => s"tuple({key$i:String}, {ord$i:UInt32}, {stage$i:String}, {start$i:Int64}, {end$i:Int64})").mkString(", ")
      val matches = entries.map((_, i) => exact(i)).mkString(" OR ")
      val found = view.select(SnapshotQuery(
        s"SELECT stage, ordinal, file, byte_offset, length(content) AS bytes, base64Encode(substring(content, multiIf($offsets, 1), multiIf($lengths, 0))) AS data " +
          s"FROM ${ChronicleTables.Raw.name} WHERE namespace = {owner:String} AND source = {source:String} AND ($matches) " +
          s"AND (stage, ordinal) IN (SELECT tuple(a1[${RawSlot + 1}], wanted.2) FROM owners ARRAY JOIN [$named] AS wanted " +
          s"WHERE key = wanted.1 AND a1[${RawSlot + 1}] = wanted.3 AND arrayExists(r -> r.1 = {fileIndex:Int64} AND r.2 >= 0 AND r.3 > 0 " +
          "AND wanted.4 >= r.2 AND wanted.5 - r.2 <= r.3, JSONExtract(body, 'raw', 'Array(Tuple(Int64, Int64, Int64))'))) " +
          "LIMIT {rows:UInt64}", List(table), params)) { row =>
        (row.text("stage"), row.whole("ordinal"), row.text("file"), row.text("byte_offset"), row.whole("bytes"), row.text("data"))
      }
      consistent(found.size == group.size)
      val actual = found.map(row => (row._1, row._2) -> row).toMap
      consistent(actual.size == group.size)
      group.foreach { slice =>
        val span = slice.span
        val (_, _, file, start, length, data) = actual.getOrElse((span.stage, span.ordinal), broken())
        consistent(file == logical.fileIndex.toString && start == span.start.toString && length == span.length)
        val decoded = try Base64.getDecoder.decode(data) catch { case _: IllegalArgumentException => broken() }
        consistent(decoded.length == slice.until - slice.from)
        System.arraycopy(decoded, 0, bytes, (slice.from - from).toInt, decoded.length)
      }
    }
    bytes
  }

  final case class Manifest(id: UUID, revision: Int, binding: UUID, epoch: UUID, segments: Int, files: List[RawFileInfo], root: Option[chronicle.storage.files.RootBinding] = None) {
    def extent(owner: String, file: RawFileInfo): NativeExtent = NativeExtent(owner, LogicalView(id, epoch, file.index, file.bytes), segments)
  }
  private def noRevision(): Nothing = throw DomainError("not-found", "content view not found")
  private given io.circe.Decoder[StoredFile] = io.circe.Decoder.forProduct3("path", "sha256", "bytes")(StoredFile.apply)
  def metadata(view: ReadView, id: UUID, revision: Int): Manifest = {
    if (revision < 1) noRevision()
    val key = RevRow.key(id, revision)
    val columns = "SELECT JSONExtractString(body, 'binding') AS binding, JSONExtractString(body, 'epoch') AS bound_epoch, " +
      "JSONExtractRaw(body, 'segments') AS bound_segments, s1 AS epoch, s2 AS segments, JSONExtractRaw(body, 'files') AS files, " +
      "JSONExtractRaw(body, 'rawRoot') AS raw_root " +
      "FROM raw_revision WHERE key = {held:String}"
    val projected = view.select(SnapshotQuery(columns, List(SnapshotTable("raw_revision", Rev.name, key)), List("held" -> Parameter.Text(key)))) { record =>
      (record.text("binding"), record.text("bound_epoch"), record.text("bound_segments"), record.text("epoch"), record.text("segments"), record.text("files"), record.text("raw_root"))
    }.headOption.getOrElse(noRevision())
    val (binding, boundEpoch, boundSegments, epoch, segmentText, fileText, rootText) = projected
    // A pin cannot bind the metadata and digest of one revision to another revision's bytes, even on its first read.
    consistent(epoch == boundEpoch && segmentText == boundSegments)
    def uuid(text: String): UUID = try UUID.fromString(text) catch { case _: IllegalArgumentException => broken() }
    val segments = segmentText.toIntOption.filter(_ >= 0).getOrElse(broken())
    val files = io.circe.parser.parse(fileText).flatMap(_.as[List[StoredFile]]).getOrElse(broken())
    consistent(files.forall(_.bytes >= 0))
    val root = Option.when(rootText.nonEmpty) {
      val text = io.circe.parser.parse(rootText).toOption.flatMap(_.asString).getOrElse(ClickHouseFileRows.bindingFailure())
      ClickHouseFileRows.rootValue(text)
    }
    Manifest(id, revision, uuid(binding), uuid(epoch), segments, files.zipWithIndex.map((file, i) => RawFileInfo(i, file.path, file.sha256, file.bytes)), root)
  }

  def file(view: ReadView, extent: NativeExtent, entry: RawFileInfo): RawFile =
    assemble(view, entry)((from, until) => Native.window(view, extent, from, until))

  private def assemble(view: ReadView, entry: RawFileInfo)(window: (Long, Long) => Array[Byte]): RawFile = {
    val bytes = new Array[Byte](Math.toIntExact(entry.bytes))
    val cap = windowBytes(view.maxAnswerBytes)
    var from = 0L
    while (from < entry.bytes) {
      val until = from + (entry.bytes - from).min(cap.toLong)
      val slice = window(from, until)
      System.arraycopy(slice, 0, bytes, from.toInt, slice.length)
      from = until
    }
    RawFile(entry.path, entry.sha256, new String(bytes, UTF_8))
  }

  private final case class Pinned(store: Store, manifest: Manifest, file: RawFileInfo, windowBytes: Int) extends RawStore.Pin {
    def id: UUID = manifest.id
    def revision: Int = manifest.revision
  }
  final class Store(storage: ClickHouseStorage, maxRaw: Long, cap: Int) extends RawStore {
    require(cap > 0, "a raw window holds at least one byte")
    private def browser[A](reader: String, judged: AccountReading => Unit, id: UUID)(read: (ReadView, StoredSource) => A): A = storage.reading { view =>
      storage.accountUnits.joinReading(view)(judged)
      read(view, Reads.rawSource(view, reader, id))
    }
    private def placement(view: ReadView, held: Manifest): Option[ClickHouseFilePlacement] = {
      val fs = storage.filePlacement
      if (fs.map(_.binding) != held.root) ClickHouseFileRows.bindingFailure()
      fs.foreach(p => ClickHouseFileRows.checkRoot(view, p.binding))
      fs
    }
    def raw(reader: String, id: UUID, revision: Option[Int]): RawResult = storage.reading { view =>
      val source = Reads.rawSource(view, reader, id)
      val number = revision.getOrElse(source.head)
      Check(number > 0, "invalid", "content revision must be positive")
      val manifest = metadata(view, id, number)
      val fs = placement(view, manifest)
      val bytes = manifest.files.foldLeft(BigInt(0))((sum, file) => sum + file.bytes)
      Check(bytes <= maxRaw, "too-large", s"raw revision of $bytes bytes exceeds the raw read bound of $maxRaw bytes")
      RawResult(manifest.files.map { entry => fs match {
        case None => file(view, manifest.extent(source.owner, entry), entry)
        case Some(placed) => assemble(view, entry)((from, until) => placed.window(view, manifest, entry.index, from, until))
      } }, number)
    }
    def manifest(reader: String, judged: AccountReading => Unit, id: UUID, revision: Option[Int]): RawManifest = browser(reader, judged, id) { (view, source) =>
      val result = metadata(view, id, revision.getOrElse(source.head))
      placement(view, result)
      RawManifest(id, result.revision, result.files)
    }
    def pin(reader: String, judged: AccountReading => Unit, id: UUID, revision: Int, file: Int): RawStore.Pin = browser(reader, judged, id) { (view, _) =>
      val held = metadata(view, id, revision)
      placement(view, held)
      val entry = held.files.lift(file).getOrElse(throw DomainError("not-found", "raw file not found"))
      Pinned(this, held, entry, cap.min(windowBytes(view.maxAnswerBytes)))
    }
    def window(reader: String, judged: AccountReading => Unit, pin: RawStore.Pin, from: Long, until: Long): Array[Byte] = {
      val ours = pin match {
        case value: Pinned if value.store eq this => value
        case _ => throw new IllegalArgumentException("a raw window of a pin that this store did not answer")
      }
      browser(reader, judged, ours.id) { (view, source) =>
        val held = metadata(view, ours.id, ours.revision)
        val selected = placement(view, held)
        if (held != ours.manifest) noRevision()
        consistent(from >= 0 && until > from && until <= ours.file.bytes && until - from <= ours.windowBytes)
        selected match {
          case None => Native.window(view, held.extent(source.owner, ours.file), from, until)
          case Some(placed) => placed.window(view, held, ours.file.index, from, until)
        }
      }
    }
  }
}
