package chronicle.storage.clickhouse

import chronicle.{EpochWriter, UploadAttempt, Uploads, Wire}
import chronicle.storage.files.{ObjectId, RootBinding}
import chronicle.storage.transfer.{Manifest as M, Refusal}
import chronicle.storage.transfer.Manifest.Bytes
import ClickHouseTransferUploadsChecks.{Dependencies, Ends, Values}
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
  receipt: Option[IngestReceipt], failure: Option[String], observed: Long, history: Option[UploadHistory], root: Option[RootBinding] = None) extends UploadAttempt {
  def expiresMicros: Long = history.fold(ClickHouseUploadRows.micros(lease))(_.expires)
  def endedMicros: Option[Long] = history.map(_.ended).orElse(terminal.map(ClickHouseUploadRows.micros))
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

/** Source-retained terminal bytes are not a writer's frontier. Neither diagnostics nor public upload answers use them. */
private[clickhouse] final case class UploadHistory(expires: Long, ended: Long, base: Option[UploadBaseMeasures], retained: Option[Bytes]) {
  override def toString: String = "UploadHistory(<redacted>)"
}
private[clickhouse] final case class UploadBaseMeasures(records: Option[Int], messageBytes: Option[Long], fragments: Option[Long])

/** A private part is the sole keeper of every stage it names. Releasing it leaves the marker but not its authority. */
private[clickhouse] final case class StoredUploadPart(upload: UUID, ordinal: Int, digest: String, segment: Option[StoredSegment], lengths: Vector[Int], ends: Option[Ends],
  file: Option[ObjectId] = None) {
  def released(keepEnds: Boolean): StoredUploadPart = copy(segment = None, lengths = Vector.empty, ends = ends.filter(_ => keepEnds), file = None)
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

  def attemptRow(a: StoredUpload): Row = {
    val body = Json.obj("key" -> Json.fromString(a.key), "epoch" -> Json.fromString(a.epoch.toString), "serial" -> Json.fromInt(a.serial),
      "declaration" -> Wire.encode(UploadOpen.codecJson, a.declaration), "phase" -> Json.fromString(a.phase.toString), "frontier" -> state(a.frontier),
      "lease" -> Json.fromLong(a.history.fold(a.lease)(_.expires)), "terminal" -> a.history.map(_.ended).orElse(a.terminal).fold(Json.Null)(Json.fromLong),
      "failure" -> maybe(a.failure), "receipt" -> a.receipt.fold(Json.Null)(Wire.encode(IngestReceipt.codecJson, _)))
    val json = a.history.fold(body) { history =>
      val base = history.base.fold(Json.Null)(b => Json.obj("records" -> b.records.fold(Json.Null)(Json.fromInt),
        "messageBytes" -> b.messageBytes.fold(Json.Null)(Json.fromLong), "fragments" -> b.fragments.fold(Json.Null)(Json.fromLong)))
      body.deepMerge(Json.obj("history" -> Json.obj("base" -> base, "retained" -> maybe(history.retained.map(bytes => Content.hex(bytes.toArray))))))
    }
    val placed = a.root.fold(json)(r => json.mapObject(_.add("rawRoot", Json.fromString(ClickHouseFileRows.rootText(r)))))
    Row(Upload.name, Upload.key(a.id), placed.noSpaces,
      Columns.empty.copy(s1 = a.owner, s2 = a.source.toString, n1 = phase(a.phase), n2 = if (a.cleaned) 1L else 0L,
        t1 = a.endedMicros.getOrElse(a.expiresMicros)))
  }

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
    val upload = id(Upload, row.key)
    val expires = a.whole(Upload, "lease")
    val ended = a.maybeWhole(Upload, "terminal")
    val history = a("history").map { member =>
      val h = member.asObject.getOrElse(broken(Upload))
      val base = Option.unless(h.json(Upload, "base").isNull) {
        val b = h.json(Upload, "base").asObject.getOrElse(broken(Upload))
        val records = b.maybeWhole(Upload, "records").map(n => if (n.isValidInt) n.toInt else broken(Upload))
        UploadBaseMeasures(records, b.maybeWhole(Upload, "messageBytes"), b.maybeWhole(Upload, "fragments"))
      }
      val retained = h.maybeText(Upload, "retained").map { text =>
        val bytes = try HexFormat.of().parseHex(text).toVector catch { case _: IllegalArgumentException => broken(Upload) }
        val at = M.Key(M.Kind.TerminalUpload, Vector(M.Part.Id(upload)))
        try ClickHouseTransferUploadsChecks.sha(bytes, frontier.rawEnd, at) catch { case _: chronicle.storage.transfer.TransferFailure => broken(Upload) }
        if (Content.hex(bytes.toArray) != text) broken(Upload)
        bytes
      }
      UploadHistory(expires, ended.getOrElse(broken(Upload)), base, retained)
    }
    def stampOf(value: Long): Long = if (history.isEmpty) value else value / MicrosPerMillis
    val value = StoredUpload(upload, row.columns.s1, a.text(Upload, "key"), id(Upload, row.columns.s2), a.id(Upload, "epoch"), a.number(Upload, "serial"),
      declaration, status, frontier, stampOf(expires), ended.map(stampOf), row.columns.n2 == 1L, receipt, a.maybeText(Upload, "failure"), stamp, history,
      a("rawRoot").map(r => ClickHouseFileRows.rootValue(r.asString.getOrElse(broken(Upload)))))
    if (row.columns.n1 != phase(status) || (row.columns.n2 != 0L && row.columns.n2 != 1L) || row.columns.t1 != value.endedMicros.getOrElse(value.expiresMicros) ||
      value.terminal.isDefined == (status == UploadPhase.Open) || frontier.rawState.isDefined != (status == UploadPhase.Open) ||
      receipt.isDefined != (status == UploadPhase.Committed) || (status == UploadPhase.Open && value.cleaned) ||
      (status == UploadPhase.Committed && !value.cleaned) || value.root.exists(_ => status != UploadPhase.Open || !frontier.rawState.exists(ClickHouseFilePlacement.validMidstate(_, frontier.rawEnd))) ||
      pending.size != frontier.pending.size || frontier.parts < 0 ||
      frontier.lastPart.isDefined != (history.isEmpty && frontier.parts > 0) || value.serial <= 0 || value.owner.isEmpty ||
      value.key != Uploads.sourceKey(declaration.source)) broken(Upload)
    history.foreach { h =>
      val base = declaration.base.fold(0 -> 0L)(b => b.messageCount -> b.rawBytes)
      val actualRawBase = try Math.subtractExact(frontier.rawEnd, frontier.rawBytes) catch { case _: ArithmeticException => broken(Upload) }
      val actualBase = (frontier.messageEnd.toLong - frontier.messages.toLong, actualRawBase)
      if (!value.cleaned || status == UploadPhase.Open || h.expires < 0L || h.ended < 0L || frontier.pending.nonEmpty ||
        row.columns.a1.nonEmpty || row.columns.a2.nonEmpty || frontier.segments != 0 || frontier.indexRows != 0L ||
        frontier.parts > ClickHouseTransferUploadsChecks.MaxMarkers || frontier.messages < 0 || frontier.messageEnd < frontier.messages ||
        frontier.rawBytes < 0L || frontier.rawEnd < frontier.rawBytes || actualBase != (base._1.toLong -> base._2) ||
        frontier.recordEnd < 0 || frontier.messageBytes < 0L || frontier.fragments < 0L || frontier.maxRecordIndex < -1 ||
        !ClickHouseTransferUploadsChecks.digest(frontier.chain) || receipt.exists(r => r.requestId != declaration.requestId || r.sessionId != value.source ||
          r.revision.toLong != declaration.expectedRevision.toLong + 1L) ||
        h.base.exists(b => declaration.base.isEmpty || b.records.exists(n => n < 0 || n > frontier.recordEnd) ||
          b.messageBytes.exists(n => n < 0L || n > frontier.messageBytes) || b.fragments.exists(n => n < 0L || n > frontier.fragments)) ||
        a.json(Upload, "declaration") != Wire.encode(UploadOpen.codecJson, declaration) ||
        a.json(Upload, "receipt") != receipt.fold(Json.Null)(Wire.encode(IngestReceipt.codecJson, _))) broken(Upload)
    }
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
  private[clickhouse] def sliced(view: ReadView, key: String): Row = {
    val tables = List(SnapshotTable("attempt_row", Upload.name, key))
    val fields = List("wanted" -> Parameter.Text(key))
    val where = "FROM attempt_row WHERE key = {wanted:String}"
    val (size, columns) = view.select(SnapshotQuery(s"SELECT length(body) AS bytes, s1, s2, n1, n2, t1, " +
      s"if(JSONHas(body, 'history'), length(a1) + length(a2), 0) AS history_bindings $where", tables, fields)) { row =>
      if (row.whole("history_bindings") != 0L) broken(Upload)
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
      cleaned = as == UploadPhase.Committed, root = None)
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
  def binding(row: Row): Binding = Binding(number(Intent, parts(Intent, row.key)(3), 10), row.columns.s1, id(Intent, row.body))
  def intentKey(a: StoredUpload): String = Intent.key(a.owner, a.key, a.requestId, a.serial)
  def intended(a: StoredUpload): Binding = Binding(a.serial, Uploads.declarationDigest(a.declaration), a.id)
  private[clickhouse] def intentRow(a: StoredUpload, digest: String): Row =
    Row(Intent.name, intentKey(a), a.id.toString, Columns.empty.copy(s1 = digest))
  def latest(view: ReadView, owner: String, key: String, request: UUID): Option[Binding] =
    view.range(Intent.page(owner, key, request)(None, 1).copy(reverse = true)).headOption.map(binding)
  def begin(view: WriteView, a: StoredUpload, digest: String): Unit = {
    putOpen(view, a)
    view.put(intentRow(a, digest))
    view.put(Row(UploadPurge.name, purgeKey(a), "", Columns.empty))
  }

  private def purgeKey(a: StoredUpload): String = UploadPurge.key(a.owner, a.key, a.id)
  def dropPurgeCursor(view: WriteView, a: StoredUpload): Unit = view.delete(UploadPurge.name, purgeKey(a))

  /** The returned rows are the exact product changes to charge in preflight and write on promotion. No open,
    * pending-parent, purge or stage naming keys are built by these codecs. */
  def terminalRows(record: M.Record.TerminalUpload, values: Values, related: Dependencies): Vector[Row] = {
    import ClickHouseTransferUploadsChecks as check
    val c = check.terminal(record, values, related)
    val b = record.base
    val e = record.end
    val history = UploadHistory(c.expires, c.ended, c.retainedBase, Option.unless(c.derivesState)(e.rawState))
    val frontier = UploadFrontier(record.parts, Math.subtractExact(e.messageCount, b.messageCount), Math.subtractExact(e.rawBytes, b.rawBytes),
      e.messageCount, e.rawBytes, e.recordCount, e.messageBytes, e.fragmentCount, 0, 0L, None, Content.hex(e.messageChain.bytes.toArray),
      record.maxRecordIndex, None, e.messageTime.map(_.toString), Set.empty)
    val a = StoredUpload(record.upload, record.owner, record.sourceKey, record.session, record.epoch, record.attempt, c.declaration,
      check.phase(record.terminal), frontier, c.expires / MicrosPerMillis, Some(c.ended / MicrosPerMillis), cleaned = true,
      c.receipt, record.failure, 0L, Some(history))
    val row = attemptRow(a)
    check.need(Measure.of(row) <= check.MaxRenderBytes, M.key(record), Refusal.Limit)
    Vector(row, intentRow(a, record.declarationDigest))
  }

  /** [[terminalRows]] for a directory archive. Its terminal frontier holds the compact hash state; the row keeps a state
    * of its own only where that is the whole state (the stream ends on a block boundary), and otherwise derives it from
    * the committed revision at every read. The ordinary decoder is not widened: what is written is what it already reads. */
  def filesTerminalRows(record: M.Record.TerminalUpload, values: Values, related: Dependencies): Vector[Row] = {
    import ClickHouseTransferUploadsChecks as check
    val c = check.filesTerminal(record, values, related)
    val b = record.base
    val e = record.end
    val history = UploadHistory(c.expires, c.ended, c.retainedBase, Option.unless(c.derivesState)(e.rawState))
    val frontier = UploadFrontier(record.parts, Math.subtractExact(e.messageCount, b.messageCount), Math.subtractExact(e.rawBytes, b.rawBytes),
      e.messageCount, e.rawBytes, e.recordCount, e.messageBytes, e.fragmentCount, 0, 0L, None, Content.hex(e.messageChain.bytes.toArray),
      record.maxRecordIndex, None, e.messageTime.map(_.toString), Set.empty)
    val a = StoredUpload(record.upload, record.owner, record.sourceKey, record.session, record.epoch, record.attempt, c.declaration,
      check.phase(record.terminal), frontier, c.expires / MicrosPerMillis, Some(c.ended / MicrosPerMillis), cleaned = true,
      c.receipt, record.failure, 0L, Some(history))
    val row = attemptRow(a)
    check.need(Measure.of(row) <= check.MaxRenderBytes, M.key(record), Refusal.Limit)
    Vector(row, intentRow(a, record.declarationDigest))
  }

  def terminalPartRow(parent: M.Record.TerminalUpload, marker: M.Record.UploadPart): Row = {
    import ClickHouseTransferUploadsChecks as check
    terminalPartRow(parent.upload, parent.parts, check.ends(parent.base), check.ends(parent.end), marker)
  }

  def terminalPartRow(a: StoredUpload, marker: M.Record.UploadPart): Row = {
    import ClickHouseTransferUploadsChecks as check
    val at = M.key(marker)
    check.need(a.history.nonEmpty && a.cleaned && a.phase != UploadPhase.Open, at, Refusal.MissingLink)
    val f = a.frontier
    val baseRecords = a.history.flatMap(_.base).flatMap(_.records).getOrElse(0)
    terminalPartRow(a.id, a.parts, Ends(f.messageEnd - f.messages, f.rawEnd - f.rawBytes, baseRecords), check.ends(a), marker)
  }

  private def terminalPartRow(upload: UUID, parts: Int, base: Ends, end: Ends, marker: M.Record.UploadPart): Row = {
    import ClickHouseTransferUploadsChecks as check
    val at = M.key(marker)
    val current = check.ends(marker)
    check.need(marker.upload == upload, at, Refusal.MissingLink)
    check.need(marker.position >= 0 && marker.position < parts, at, Refusal.InvalidDensity)
    check.need(check.digest(marker.sha256) && base.precedes(current) && current.precedes(end) &&
      (marker.position != parts - 1 || current == end), at)
    partRow(StoredUploadPart(marker.upload, marker.position, marker.sha256, None, Vector.empty, Option.when(parts > 1)(current)))
  }

  def partRow(p: StoredUploadPart): Row = {
    val segment = p.segment.map(SegRow.row)
    val body = Json.obj("digest" -> Json.fromString(p.digest),
      "segmentKey" -> maybe(segment.map(_.key)), "segment" -> maybe(segment.map(_.body)),
      "first" -> segment.fold(Json.Null)(s => Json.fromLong(s.columns.n1)), "messages" -> segment.fold(Json.Null)(s => Json.fromLong(s.columns.n2)),
      "lengths" -> Json.fromValues(p.lengths.map(Json.fromInt)), "ends" -> p.ends.fold(Json.Null)(e =>
        Json.obj("messages" -> Json.fromInt(e.messages), "raw" -> Json.fromLong(e.raw), "records" -> Json.fromInt(e.records))))
    val placed = p.file.fold(body)(id => body.mapObject(_.add("file", Json.fromString(ClickHouseFileRows.keyId(id).toString))))
    Row(Part.name, Part.key(p.upload, p.ordinal), placed.noSpaces, Columns.empty.copy(a1 = segment.toVector.flatMap(_.columns.a1)))
  }
  /** The part can be fetched with a bounded page regardless of the declaration or payload sizes. */
  val PartRowBytes = 4096L
  private val PartPageRows = 64
  def partsOf(view: ReadView, a: StoredUpload): Vector[StoredUploadPart] = {
    val width = (ReadLimits.of(view.maxAnswerBytes).answerBytes / PartRowBytes).max(1L).min(PartPageRows).toInt
    def page(after: Option[String]): Vector[Row] = view.range(Part.page(a.id)(after, width))
    val rows = Iterator.iterate(page(None))(prev => if (prev.size == width) page(prev.lastOption.map(_.key)) else Vector.empty)
      .takeWhile(_.nonEmpty).flatten.take(a.parts + 1)
    if (a.history.isEmpty) {
      val parts = rows.map(part).toVector
      if (parts.size != a.parts || parts.iterator.zipWithIndex.exists { (part, ordinal) => part.ordinal != ordinal }) broken(Part)
      parts
    } else {
      val parts = rows.map(protectedPart).toVector
      var last = -1
      val f = a.frontier
      var previous = Ends(f.messageEnd - f.messages, f.rawEnd - f.rawBytes, a.history.flatMap(_.base).flatMap(_.records).getOrElse(0))
      val end = ClickHouseTransferUploadsChecks.ends(a)
      parts.foreach { p =>
        val current = p.ends.orElse(Option.when(a.parts == 1)(end)).getOrElse(broken(Part))
        if (p.upload != a.id || p.ordinal <= last || p.ordinal >= a.parts || !previous.precedes(current) || !current.precedes(end) ||
          (p.ordinal == a.parts - 1 && current != end)) broken(Part)
        last = p.ordinal
        previous = current
      }
      parts
    }
  }

  private[clickhouse] def protectedPart(row: Row): StoredUploadPart = {
    val p = part(row)
    if (p.segment.nonEmpty || p.file.nonEmpty || !ClickHouseTransferUploadsChecks.digest(p.digest) || partRow(p) != row) broken(Part)
    p
  }
  def part(row: Row): StoredUploadPart = {
    val key = parts(Part, row.key)
    val p = fields(Part, row.body)
    val segment = p.maybeText(Part, "segmentKey").map { id =>
      SegRow.value(Row(Seg.name, id, p.text(Part, "segment"), row.columns.copy(n1 = p.whole(Part, "first"), n2 = p.whole(Part, "messages"))))
    }
    val lengths = decoded(Part, p.json(Part, "lengths").as[Vector[Int]])
    if (segment.isEmpty && (lengths.nonEmpty || row.columns.a1.nonEmpty)) broken(Part)
    val ends = p("ends").filterNot(_.isNull).map { value =>
      val e = value.asObject.getOrElse(broken(Part))
      val end = Ends(e.number(Part, "messages"), e.whole(Part, "raw"), e.number(Part, "records"))
      if (end.messages < 0 || end.raw < 0L || end.records < 0) broken(Part)
      end
    }
    val file = p("file").map(value => ClickHouseFileRows.objectId(value.asString.getOrElse(broken(Part))))
    if (file.nonEmpty && (lengths.nonEmpty || !segment.exists(_.raw.nonEmpty))) broken(Part)
    StoredUploadPart(id(Part, key(0)), number(Part, key(1), 10), p.text(Part, "digest"), segment, lengths, ends, file)
  }
}
