package chronicle.storage.clickhouse

import chronicle.{EpochWriter, UploadAttempt, Uploads, Wire}
import chronicle.api.{IngestReceipt, UploadOpen, UploadPhase}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{HexFormat, UUID}
import ponygirls.clickhouse.{AnswerTooLarge, Columns, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}

/** An attempt's private frontier is independent of the public revision and of any other attempt at its source. */
private[clickhouse] final case class UploadFrontier(parts: Int, messages: Int, rawBytes: Long, messageEnd: Int, rawEnd: Long, recordEnd: Int,
  messageBytes: Long, fragments: Long, segments: Int, indexRows: Long, rawState: Option[String], chain: String, maxRecordIndex: Int,
  lastPart: Option[String], messageTime: Option[String], pending: Set[String])

private[clickhouse] final case class StoredUpload(id: UUID, owner: String, key: String, source: UUID, epoch: UUID, serial: Int, declaration: UploadOpen,
  phase: UploadPhase, frontier: UploadFrontier, lease: Long, terminal: Option[Long], cleaned: Boolean,
  receipt: Option[IngestReceipt], failure: Option[String], observed: Long) extends UploadAttempt {
  def requestId: UUID = declaration.requestId
  def parts: Int = frontier.parts
  def messages: Int = frontier.messages
  def rawBytes: Long = frontier.rawBytes
  def messageEnd: Int = frontier.messageEnd
  def rawEnd: Long = frontier.rawEnd
  def recordEnd: Long = frontier.recordEnd.toLong
  def rawState: Array[Byte] = Content.unhex(frontier.rawState.getOrElse(Stored.broken(ChronicleKinds.Upload)))
  def chain: Array[Byte] = Content.unhex(frontier.chain)
  def maxRecordIndex: Int = frontier.maxRecordIndex
  def lastPart: Option[String] = frontier.lastPart
  def expiresIn: Int = Math.toIntExact(Math.ceilDiv(math.max(0L, lease - observed), ClickHouseUploadRows.MillisPerSecond))
}

/** While the part is private it is the sole keeper of every stage it names. After promotion or cleanup only its
  * ordinal and digest remain here; a promotion names the stages in the segment in the very same block. */
private[clickhouse] final case class StoredUploadPart(upload: UUID, ordinal: Int, digest: String, segment: Option[StoredSegment], lengths: Vector[Int]) {
  def released: StoredUploadPart = copy(segment = None, lengths = Vector.empty)
}

private[clickhouse] object ClickHouseUploadRows {
  import ChronicleKinds.*
  import Stored.*

  val MillisPerSecond = 1000L
  private val MicrosPerMillis = 1000L
  def micros(stamp: Long): Long = Math.multiplyExact(stamp, MicrosPerMillis)
  private def millis(value: Long): Long = {
    if (value % MicrosPerMillis != 0L) broken(UploadSrc)
    value / MicrosPerMillis
  }
  private val UploadReceiptPrefix = "upload:"
  def receiptDigest(digest: String): String = UploadReceiptPrefix + digest

  def phase(of: UploadPhase): Long = of match {
    case UploadPhase.Open => 0L
    case UploadPhase.Committed => 1L
    case UploadPhase.Aborted => 2L
    case UploadPhase.Expired => 3L
    case UploadPhase.Failed => 4L
  }

  private def state(f: UploadFrontier): Json = Json.obj("parts" -> Json.fromInt(f.parts), "messages" -> Json.fromInt(f.messages), "rawBytes" -> Json.fromLong(f.rawBytes),
    "messageEnd" -> Json.fromInt(f.messageEnd), "rawEnd" -> Json.fromLong(f.rawEnd), "recordEnd" -> Json.fromInt(f.recordEnd), "messageBytes" -> Json.fromLong(f.messageBytes),
    "fragments" -> Json.fromLong(f.fragments), "segments" -> Json.fromInt(f.segments), "indexRows" -> Json.fromLong(f.indexRows), "rawState" -> maybe(f.rawState),
    "chain" -> Json.fromString(f.chain), "maxRecordIndex" -> Json.fromInt(f.maxRecordIndex), "lastPart" -> maybe(f.lastPart), "messageTime" -> maybe(f.messageTime),
    "pending" -> Json.fromValues(f.pending.toVector.sorted.map(Json.fromString)))

  def attemptRow(a: StoredUpload): Row = Row(Upload.name, Upload.key(a.id), Json.obj(
    "key" -> Json.fromString(a.key), "epoch" -> Json.fromString(a.epoch.toString), "serial" -> Json.fromInt(a.serial),
    "declaration" -> Wire.encode(UploadOpen.codecJson, a.declaration), "phase" -> Json.fromString(a.phase.toString), "frontier" -> state(a.frontier),
    "lease" -> Json.fromLong(a.lease), "terminal" -> a.terminal.fold(Json.Null)(Json.fromLong), "failure" -> maybe(a.failure),
    "receipt" -> a.receipt.fold(Json.Null)(Wire.encode(IngestReceipt.codecJson, _))).noSpaces,
    Columns.empty.copy(s1 = a.owner, s2 = a.source.toString, n1 = phase(a.phase), n2 = if (a.cleaned) 1L else 0L, t1 = micros(a.terminal.getOrElse(a.lease))))

  private def decoded[A](kind: Kind, value: Either[?, A]): A = value.fold(_ => broken(kind), identity)

  def attempt(row: Row, stamp: Long): StoredUpload = {
    val a = fields(Upload, row.body)
    val f = a.json(Upload, "frontier").asObject.getOrElse(broken(Upload))
    val pending = decoded(Upload, f.json(Upload, "pending").as[Vector[String]])
    val frontier = UploadFrontier(f.number(Upload, "parts"), f.number(Upload, "messages"), f.whole(Upload, "rawBytes"), f.number(Upload, "messageEnd"),
      f.whole(Upload, "rawEnd"), f.number(Upload, "recordEnd"), f.whole(Upload, "messageBytes"), f.whole(Upload, "fragments"), f.number(Upload, "segments"),
      f.whole(Upload, "indexRows"), f.maybeText(Upload, "rawState"), f.text(Upload, "chain"), f.number(Upload, "maxRecordIndex"), f.maybeText(Upload, "lastPart"),
      f.maybeText(Upload, "messageTime"), pending.toSet)
    val status = UploadPhase.parse(a.text(Upload, "phase")).getOrElse(broken(Upload))
    val declaration = decoded(Upload, UploadOpen.codecJson.decode(Wire.ctx, a.json(Upload, "declaration")))
    val receipt = Option.unless(a.json(Upload, "receipt").isNull)(decoded(Upload, IngestReceipt.codecJson.decode(Wire.ctx, a.json(Upload, "receipt"))))
    val value = StoredUpload(id(Upload, row.key), row.columns.s1, a.text(Upload, "key"), id(Upload, row.columns.s2), a.id(Upload, "epoch"), a.number(Upload, "serial"),
      declaration, status, frontier, a.whole(Upload, "lease"), a.maybeWhole(Upload, "terminal"), row.columns.n2 == 1L, receipt, a.maybeText(Upload, "failure"), stamp)
    if (row.columns.n1 != phase(status) || (row.columns.n2 != 0L && row.columns.n2 != 1L) || row.columns.t1 != micros(value.terminal.getOrElse(value.lease)) ||
      value.terminal.isDefined == (status == UploadPhase.Open) || frontier.rawState.isDefined != (status == UploadPhase.Open) ||
      receipt.isDefined != (status == UploadPhase.Committed) || (status == UploadPhase.Open && value.cleaned) ||
      (status == UploadPhase.Committed && !value.cleaned) || pending.size != frontier.pending.size || frontier.parts < 0 || frontier.lastPart.isDefined != (frontier.parts > 0) ||
      value.serial <= 0 || value.owner.isEmpty || value.key != Uploads.sourceKey(declaration.source)) broken(Upload)
    value
  }

  def get(view: ReadView, upload: UUID): Option[StoredUpload] = {
    val key = Upload.key(upload)
    val found = try view.getAll(Vector(Upload.name -> key), Nil).rows.head
    catch { case _: AnswerTooLarge => Some(sliced(view, key)) }
    found.map(attempt(_, view.stamp))
  }

  /** A bounded point read can decline a wide row without failing the unit. Read its columns and byte windows in
    * the same snapshot instead, so the wire bound does not become a declaration limit. */
  private def sliced(view: ReadView, key: String): Row = {
    val tables = List(SnapshotTable("attempt_row", Upload.name, key))
    val fields = List("wanted" -> Parameter.Text(key))
    val where = "FROM attempt_row WHERE key = {wanted:String}"
    val (size, columns) = view.select(SnapshotQuery(s"SELECT length(body) AS bytes, s1, s2, n1, n2, t1 $where", tables, fields)) { row =>
      val length = row.whole("bytes")
      if (length <= 0L || !length.isValidInt) broken(Upload)
      length.toInt -> Columns.empty.copy(s1 = row.text("s1"), s2 = row.text("s2"), n1 = row.whole("n1"), n2 = row.whole("n2"), t1 = row.whole("t1"))
    }.headOption.getOrElse(broken(Upload))
    val bytes = new Array[Byte](size)
    val framing = 512L
    // Hex takes two JSON characters per byte, even when the server escapes forward slashes.
    val batch = math.min(EpochWriter.segmentBytes.toLong, (view.maxAnswerBytes - framing) / 2L).toInt
    var offset = 0
    while (offset < size) {
      val length = math.min(size - offset, batch)
      val encoded = view.select(SnapshotQuery(s"SELECT hex(substring(body, {start:UInt64}, {bytes:UInt64})) AS slice $where", tables,
        fields ++ List("start" -> Parameter.Whole(offset.toLong + 1L), "bytes" -> Parameter.Whole(length.toLong))))(_.text("slice")).headOption.getOrElse(broken(Upload))
      val slice = try HexFormat.of().parseHex(encoded) catch { case _: IllegalArgumentException => broken(Upload) }
      if (slice.length != length) broken(Upload)
      System.arraycopy(slice, 0, bytes, offset, length)
      offset += length
    }
    Row(Upload.name, key, new String(bytes, UTF_8), columns)
  }
  def required(view: ReadView, upload: UUID): StoredUpload = get(view, upload).getOrElse(broken(Upload))

  final case class Pointer(id: UUID, lease: Long) {
    def live(view: ReadView): Boolean = lease > view.stamp
  }
  def pointer(row: Row): Pointer = Pointer(id(UploadSrc, row.body), millis(row.columns.t1))
  def active(view: ReadView, owner: String, key: String): Option[Pointer] = view.get(UploadSrc.name, UploadSrc.key(owner, key)).map(pointer)
  private def withLease(a: StoredUpload): Columns = Columns.empty.copy(t1 = micros(a.lease))
  def putOpen(view: WriteView, a: StoredUpload): Unit = {
    view.put(attemptRow(a))
    view.put(Row(UploadBy.name, UploadBy.key(a.owner, a.id), "", withLease(a)))
    view.put(Row(UploadSrc.name, UploadSrc.key(a.owner, a.key), a.id.toString, withLease(a)))
  }
  def end(view: WriteView, a: StoredUpload, as: UploadPhase, failure: Option[String], receipt: Option[IngestReceipt]): StoredUpload = {
    if (a.phase != UploadPhase.Open || as == UploadPhase.Open) broken(Upload)
    // The resumable state includes literal raw bytes. Only an Open attempt can need them.
    val next = a.copy(phase = as, frontier = a.frontier.copy(rawState = None), terminal = Some(view.stamp), failure = failure, receipt = receipt,
      cleaned = as == UploadPhase.Committed)
    view.put(attemptRow(next))
    view.delete(UploadBy.name, UploadBy.key(a.owner, a.id))
    view.delete(UploadSrc.name, UploadSrc.key(a.owner, a.key))
    if (next.cleaned) dropPurgeCursor(view, a)
    next
  }
  def expire(view: WriteView, owner: String, key: String, pointer: Pointer): Unit = {
    val a = required(view, pointer.id)
    if (pointer.live(view) || a.lease != pointer.lease || a.owner != owner || a.key != key) broken(UploadSrc)
    end(view, a, UploadPhase.Expired, None, None)
    ()
  }

  final case class Binding(serial: Int, digest: String, upload: UUID)
  def latest(view: ReadView, owner: String, key: String, request: UUID): Option[Binding] =
    view.range(Intent.page(owner, key, request)(None, 1).copy(reverse = true)).headOption.map { row =>
      Binding(number(Intent, parts(Intent, row.key)(3), 10), row.columns.s1, id(Intent, row.body))
    }
  def begin(view: WriteView, a: StoredUpload, digest: String): Unit = {
    putOpen(view, a)
    view.put(Row(Intent.name, Intent.key(a.owner, a.key, a.requestId, a.serial), a.id.toString, Columns.empty.copy(s1 = digest)))
    view.put(Row(UploadPurge.name, purgeKey(a), "", Columns.empty))
  }

  private def purgeKey(a: StoredUpload): String = UploadPurge.key(a.owner, a.key, a.id)
  def dropPurgeCursor(view: WriteView, a: StoredUpload): Unit = view.delete(UploadPurge.name, purgeKey(a))

  def partRow(p: StoredUploadPart): Row = {
    val segment = p.segment.map(SegRow.row)
    Row(Part.name, Part.key(p.upload, p.ordinal), Json.obj("digest" -> Json.fromString(p.digest),
      "segmentKey" -> maybe(segment.map(_.key)), "segment" -> maybe(segment.map(_.body)),
      "first" -> segment.fold(Json.Null)(s => Json.fromLong(s.columns.n1)), "messages" -> segment.fold(Json.Null)(s => Json.fromLong(s.columns.n2)),
      "lengths" -> Json.fromValues(p.lengths.map(Json.fromInt))).noSpaces, Columns.empty.copy(a1 = segment.toVector.flatMap(_.columns.a1)))
  }
  /** The part can be fetched with a bounded page regardless of the declaration or payload sizes. */
  val PartRowBytes = 4096L
  private val PartPageRows = 64
  def partsOf(view: ReadView, a: StoredUpload): Vector[StoredUploadPart] = {
    val width = (ReadLimits.of(view.maxAnswerBytes).answerBytes / PartRowBytes).max(1L).min(PartPageRows).toInt
    def page(after: Option[String]): Vector[Row] = view.range(Part.page(a.id)(after, width))
    val parts = Iterator.iterate(page(None))(prev => if (prev.size == width) page(prev.lastOption.map(_.key)) else Vector.empty)
      .takeWhile(_.nonEmpty).flatten.take(a.parts + 1).map(part).toVector
    if (parts.size != a.parts || parts.iterator.zipWithIndex.exists { (part, ordinal) => part.ordinal != ordinal }) broken(Part)
    parts
  }
  def part(row: Row): StoredUploadPart = {
    val key = parts(Part, row.key)
    val p = fields(Part, row.body)
    val segment = p.maybeText(Part, "segmentKey").map { id =>
      SegRow.value(Row(Seg.name, id, p.text(Part, "segment"), row.columns.copy(n1 = p.whole(Part, "first"), n2 = p.whole(Part, "messages"))))
    }
    val lengths = decoded(Part, p.json(Part, "lengths").as[Vector[Int]])
    if (segment.isEmpty && (lengths.nonEmpty || row.columns.a1.nonEmpty)) broken(Part)
    StoredUploadPart(id(Part, key(0)), number(Part, key(1), 10), p.text(Part, "digest"), segment, lengths)
  }
}
