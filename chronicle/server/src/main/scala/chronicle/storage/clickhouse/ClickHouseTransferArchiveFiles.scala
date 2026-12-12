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
          .map(value => Digest.hash(value.getBytes(UTF_8).toVector)).distinct.sortBy(_.hex).toVector
      }
    }
    lines
  }
}
