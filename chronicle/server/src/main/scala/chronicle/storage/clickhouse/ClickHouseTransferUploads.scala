package chronicle.storage.clickhouse

import chronicle.{ResumableSha256, StorageFailure, Uploads, Wire}
import chronicle.api.{IngestReceipt, UploadOpen, UploadPhase}
import chronicle.storage.transfer.{ExportWitness, Manifest as M, Refusal, TransferFailure}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.{Kind as Logical, Part as Component, *}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.{HexFormat, UUID}
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, KeyRange, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable}

/** The upload family at the caller's checked native head. This reader never opens its own snapshot or uses transfer
  * staging, the journal, current source heads or private upload stages.
  *
  * A seek reads the remainder of its selected key prefixes: LIMIT does not stop that native scan early. On the
  * owned population at 80,000 per kind, clustered at 512 uploads/1,024 markers per hot prefix, the early seek
  * examined 40,530 physical rows / 35,993,742 bytes for uploads and 24,577 / 5,890,218 for markers. Ordinary
  * marker reads are under their upload's key. `census` admits only the measured population and prefix skew.
  */
private[clickhouse] object ClickHouseTransferUploads {
  import ChronicleKinds.{Part as Markers, *}
  import ClickHouseTransferUploadsChecks as check
  import ClickHouseUploadRows.{attempt, binding, intended, intentKey, part, receiptDigest, sliced}

  private def forUpload(id: UUID): Key = Key(Logical.TerminalUpload, Vector(Component.Id(id)))
  private def forPart(id: UUID, ordinal: Int): Key = Key(Logical.UploadPart, Vector(Component.Id(id), Component.Num(ordinal)))
  private def fixed(view: ReadView, at: ExportWitness.Target): Unit = {
    if (view.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
    if (at.reservation.placement != Placement.Store) throw TransferFailure(Refusal.Placement)
  }
  /** The Files entrances: a directory reservation and the parents built for exactly it; nothing else gets in. */
  private def fixedFiles(view: ReadView, at: ExportWitness.Target, parents: ClickHouseTransferArchiveParents): Unit = {
    if (view.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
    check.filesScope(at.reservation.placement, parents, None, None)
  }
  private def space(kind: Logical): chronicle.storage.clickhouse.Kind = kind match {
    case Logical.TerminalUpload => Upload
    case Logical.UploadPart => Markers
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }
  private def native(key: Key): String = key.parts match {
    case Vector(Component.Id(id)) if key.kind == Logical.TerminalUpload => Upload.key(id)
    case Vector(Component.Id(id), Component.Num(n)) if key.kind == Logical.UploadPart && n >= 0L && n.isValidInt => Markers.key(id, n.toInt)
    case _ => check.refuse(key, Refusal.InvalidCursor)
  }
  private def logical(kind: Logical, raw: String): Key = try {
    if (kind == Logical.TerminalUpload) forUpload(Stored.id(Upload, raw))
    else {
      val p = Stored.parts(Markers, raw)
      forPart(Stored.id(Markers, p(0)), Stored.number(Markers, p(1), 10))
    }
  } catch { case _: chronicle.StorageFailure => throw TransferFailure(Refusal.InvalidRecord, Some(kind)) }

  private val MaxLocatorVersions = 262144
  private val TooManyRows = 158
  private val LocatorRowBytes = 512L
  private val PrefixBatch = 16
  private val Prefixes = 0 until 256
  private def prefixOf(number: Int): String = Integer.toHexString(number | 256).substring(1)
  private def onPrefix(key: String): Int = Integer.parseInt(key.take(check.PrefixDigits), 16)
  private def physicalLimit[A](kind: Logical, range: Int)(read: => A): A = try read catch {
    case ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(TooManyRows)) => throw TransferFailure(Refusal.Limit, Some(kind), Some(range))
  }
  private[clickhouse] def locators(view: ReadView, kind: Logical, after: Option[String], limit: Int): Vector[String] = {
    val table = space(kind)
    val start = after.fold(0)(onPrefix)
    val out = Vector.newBuilder[String]
    var left = limit
    val remaining = Prefixes.drop(start).grouped(PrefixBatch)
    while (left > 0 && remaining.hasNext) {
      val batch = remaining.next()
      val ranges = batch.map(n => KeyRange(table.name, prefixOf(n), after, left, reverse = false)).toList
      val where = after.fold("")(_ => " WHERE key > {after:String}")
      val params = List("limit" -> Parameter.Whole(left.toLong)) ++ after.toList.map("after" -> Parameter.Text(_))
      // The reader scans the remainder of these prefixes. It does not claim that LIMIT stops a native seek early.
      val keys = physicalLimit(kind, batch.head) {
        view.select(SnapshotQuery(s"SELECT key FROM upload_locators$where ORDER BY key LIMIT {limit:UInt64} SETTINGS max_rows_to_read = $MaxLocatorVersions",
          List(SnapshotTable.under("upload_locators", table.name, ranges.map(_.prefix))), params))(_.text("key"))
      }
      out ++= keys
      left -= keys.size
    }
    out.result()
  }

  private def row(view: ReadView, table: chronicle.storage.clickhouse.Kind, wanted: String, at: Key, limit: Long): Option[Row] = {
    // Charge before fetching or parsing a wide product body. Point prefixes hold no neighboring logical key.
    val meta = view.select(SnapshotQuery("SELECT length(body) + length(s1) + length(s2) AS bytes FROM upload_product WHERE key = {wanted:String}",
      List(SnapshotTable("upload_product", table.name, wanted)), List("wanted" -> Parameter.Text(wanted))))(_.whole("bytes")).headOption
    meta.flatMap { bytes =>
      check.need(bytes >= 0L && bytes <= limit, at, Refusal.Limit)
      try view.getAll(Vector(table.name -> wanted), Nil).rows.head
      catch {
        case _: AnswerTooLarge if table == Upload =>
          try Some(sliced(view, wanted)) catch { case f: StorageFailure if f.state.contains("stored-row") => check.refuse(at, Refusal.InvalidRecord) }
        case _: AnswerTooLarge => check.refuse(at, Refusal.Limit)
      }
    }
  }
  private def byId(view: ReadView, id: UUID, at: Key): StoredUpload = {
    val loaded = row(view, Upload, Upload.key(id), at, check.MaxRenderBytes).getOrElse(check.refuse(at, Refusal.MissingLink))
    val a = check.checked(at, Refusal.InvalidRecord)(attempt(loaded, view.stamp))
    if (a.history.nonEmpty) check.need(ClickHouseUploadRows.attemptRow(a) == loaded, at)
    a
  }

  // A cut's only wide member is its one file path, already bounded by the matching declaration. The remainder
  // is fixed identifiers, counters, digests and timestamp, independent of the revision envelope or its answer size.
  private val MaxCutBytes = check.MaxRenderBytes + 1024
  private val CutFrameBytes = 512L
  private val CutFields = Vector("epoch", "messages", "records", "messageBytes", "fragments", "files", "chain", "rawState", "messageTime")
  private val CutProjection = CutFields.map(n => s"ifNull(nullIf(JSONExtractRaw(body, '$n'), ''), 'null')")
    .mkString("concat('[', arrayStringConcat([", ", ", "], ','), ']')")
  private def cut(view: ReadView, session: UUID, owner: String, source: String, rev: Int, key: Key): Option[check.Cut] = if (rev <= 0) None else {
    val wanted = Rev.key(session, rev)
    val tables = List(SnapshotTable("upload_cut", Rev.name, wanted))
    val parameters = List("wanted" -> Parameter.Text(wanted))
    val from = "FROM upload_cut WHERE key = {wanted:String}"
    val meta = view.select(SnapshotQuery(s"SELECT length($CutProjection) AS bytes, JSONHas(body, 'rawRoot') AS placed $from", tables, parameters)) {
      r => r.whole("bytes") -> r.whole("placed")
    }.headOption
    meta.map { (size, placed) =>
      check.need(placed == 0L && size > 0L, key)
      check.need(size <= MaxCutBytes, key, Refusal.Limit)
      val width = math.min(size, (view.maxAnswerBytes - CutFrameBytes) / 2L).toInt
      check.need(width > 0, key, Refusal.Limit)
      val bytes = new Array[Byte](size.toInt)
      var offset = 0
      while (offset < bytes.length) {
        val length = math.min(width, bytes.length - offset)
        val windows = view.select(SnapshotQuery(s"SELECT hex(substring($CutProjection, {start:UInt64}, {length:UInt64})) AS slice $from", tables,
          parameters ++ List("start" -> Parameter.Whole(offset.toLong + 1L), "length" -> Parameter.Whole(length.toLong))))(_.text("slice"))
        val window = check.checked(key, Refusal.InvalidRecord)(HexFormat.of().parseHex(windows.head))
        check.need(window.length == length, key)
        System.arraycopy(window, 0, bytes, offset, length)
        offset += length
      }
      val fields = io.circe.parser.parse(new String(bytes, UTF_8)).toOption.flatMap(_.asArray).filter(_.size == CutFields.size)
        .getOrElse(check.refuse(key, Refusal.InvalidRecord))
      val cut = io.circe.JsonObject.fromIterable(CutFields.zip(fields))
      import Stored.*
      check.checked(key, Refusal.InvalidRecord) {
        val file = cut.json(Rev, "files").asArray.filter(_.size == 1).flatMap(_.head.asObject).getOrElse(broken(Rev))
        val length = file.whole(Rev, "bytes")
        val proof = M.Prefix(cut.number(Rev, "messages"), cut.number(Rev, "records"), length, cut.whole(Rev, "messageBytes"), cut.whole(Rev, "fragments"),
          Content.unhex(cut.text(Rev, "rawState")).toVector, Digest(Content.unhex(cut.text(Rev, "chain")).toVector), cut.maybeText(Rev, "messageTime").map(Instant.parse))
        check.Cut(owner, source, RevisionId(session, rev), cut.id(Rev, "epoch"), file.text(Rev, "path"), file.text(Rev, "sha256"), proof)
      }
    }
  }
  /** The same dependency evidence for a directory archive: the parents say what the revision is, at the checked
    * snapshot of this view; a revision of a source that carries a tombstone is absent there. */
  private def parentCut(view: ReadView, parents: ClickHouseTransferArchiveParents, session: UUID, owner: String, source: String, epoch: UUID,
    rev: Int, key: Key): Option[check.Cut] = if (rev <= 0) None else {
    val id = RevisionId(session, rev)
    parents.revision(view, id).map((revision, held) => check.cutOf(owner, source, id, epoch, revision, held, key))
  }
  private def mapped(view: ReadView, a: StoredUpload): Boolean =
    view.get(Source.name, SourceRow.key(a.owner, a.key)).exists(r => SourceRow.source(r) == a.source)

  private def ownValues(a: StoredUpload): check.Values =
    check.Values(Wire.encode(UploadOpen.codecJson, a.declaration), a.receipt.map(Wire.encode(IngestReceipt.codecJson, _)))
  private def wireValue(json: Json): Value = {
    val bytes = canonicalJson(json)
    if (bytes.size <= BlockBytes) Value.SemanticJson(json)
    else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes)))
  }

  private def header(view: ReadView, a: StoredUpload, files: Option[ClickHouseTransferArchiveParents]): Record.TerminalUpload = {
    val at = forUpload(a.id)
    def cutAt(n: Int): Option[check.Cut] = files.fold(cut(view, a.source, a.owner, a.key, n, at))(parentCut(view, _, a.source, a.owner, a.key, a.epoch, n, at))
    val terminal = check.terminal(a.phase, at)
    check.need(a.cleaned, at, Refusal.UnrepresentableStaging)
    val f = a.frontier
    check.need(f.parts <= check.MaxMarkers, at, Refusal.Limit)
    checkIntent(view, a, at)
    val related = a.declaration.base.flatMap(_ => cutAt(a.declaration.expectedRevision))
    val revision = a.receipt.flatMap(r => cutAt(r.revision))
    if (related.nonEmpty || revision.nonEmpty || a.receipt.nonEmpty) check.need(mapped(view, a), at, Refusal.MissingLink)
    val baseMessages = check.checked(at, Refusal.InvalidRecord)(Math.subtractExact(f.messageEnd, f.messages))
    val baseRaw = check.checked(at, Refusal.InvalidRecord)(Math.subtractExact(f.rawEnd, f.rawBytes))
    val retainedBase = a.history.flatMap(_.base)
    def measure[A](inverse: Option[A], retained: Option[A]): A = {
      for (known <- inverse; stored <- retained) check.need(known == stored, at)
      inverse.orElse(retained).getOrElse(check.refuse(at, Refusal.InvalidRecord))
    }
    val base = if (a.declaration.base.isEmpty) {
      check.need(baseMessages == 0 && baseRaw == 0L, at)
      check.Zero
    } else {
      val bound = related.map(_.measures)
      check.need(bound.forall(b => b.messageCount == baseMessages && b.rawBytes == baseRaw), at)
      UploadBase(baseMessages, baseRaw,
        measure(bound.map(_.recordCount).orElse(Option.when(f.rawBytes == 0L)(f.recordEnd)).orElse(Option.when(baseRaw == 0L)(0)), retainedBase.flatMap(_.records)),
        measure(bound.map(_.messageBytes).orElse(Option.when(f.messages == 0)(f.messageBytes)).orElse(Option.when(baseMessages == 0)(0L)), retainedBase.flatMap(_.messageBytes)),
        measure(bound.map(_.fragmentCount).orElse(Option.when(f.messages == 0)(f.fragments)).orElse(Option.when(baseMessages == 0)(0L)), retainedBase.flatMap(_.fragments)))
    }
    check.need(base.messageCount == baseMessages && base.rawBytes == baseRaw, at)
    val retainedSha = a.history.flatMap(_.retained)
    // A directory archive's frontier is compact: only the compact part of the stored whole state is compared and exported.
    def form(state: Bytes): Bytes = if (files.nonEmpty) check.compact(state) else state
    for (c <- revision; bytes <- retainedSha) check.need(form(c.prefix.rawState) == form(bytes), at, Refusal.InvalidBytes)
    val raw = revision.map(c => form(c.prefix.rawState)).orElse(retainedSha.map(form))
      .orElse(Option.when(f.rawEnd == 0L)(ResumableSha256().state.toVector)).getOrElse(check.refuse(at, Refusal.InvalidBytes))
    val end = check.checked(at, Refusal.InvalidBytes)(M.Prefix(f.messageEnd, f.recordEnd, f.rawEnd, f.messageBytes, f.fragments, raw,
      Digest(Content.unhex(f.chain).toVector), f.messageTime.map(Instant.parse)))
    val values = ownValues(a)
    val record: Record.TerminalUpload = Record.TerminalUpload(a.id, a.owner, a.key, a.requestId, a.serial, a.source, a.epoch, a.declaration.base.nonEmpty,
      wireValue(values.declaration), Uploads.declarationDigest(a.declaration), base, end, a.parts, a.maxRecordIndex,
      terminal, values.receipt.map(wireValue), a.failure, check.instant(a.expiresMicros), check.instant(a.endedMicros.getOrElse(check.refuse(at, Refusal.InvalidRecord))))
    val receipt = a.receipt.map { expected =>
      check.need(ClickHouseTransferArchiveProducts.boundIntent(view, at, a.owner, a.key, a.requestId).contains(intended(a)), at, Refusal.MissingLink)
      val fetched = row(view, Receipt, Receipt.key(a.source, a.requestId), at, check.MaxRenderBytes).getOrElse(check.refuse(at, Refusal.MissingLink))
      val (digest, result) = check.checked(at, Refusal.InvalidRecord)(ReceiptRow.value(fetched))
      check.need(digest == receiptDigest(record.declarationDigest) && result == expected, at, Refusal.MissingLink)
      check.ReceiptBinding(a.owner, a.key, a.requestId, record.declarationDigest, result)
    }
    val dependencies = check.Dependencies(related, revision, receipt)
    if (files.isEmpty) check.terminal(record, values, dependencies) else check.filesTerminal(record, values, dependencies)
    record
  }

  private def marker(at: Key, a: StoredUpload, p: StoredUploadPart): Record.UploadPart = {
    check.need(p.upload == a.id && p.ordinal >= 0 && p.ordinal < a.parts && p.segment.isEmpty && a.cleaned && at == forPart(p.upload, p.ordinal),
      at, Refusal.InvalidDensity)
    val end = p.ends.orElse(Option.when(a.parts == 1)(check.ends(a))).getOrElse(check.refuse(at, Refusal.InvalidRecord))
    check.need(check.digest(p.digest) && end.precedes(check.ends(a)) && (p.ordinal != a.parts - 1 || end == check.ends(a)), at)
    Record.UploadPart(p.upload, p.ordinal, p.digest, end.messages, end.raw, end.records)
  }
  private def marker(view: ReadView, at: Key, a: StoredUpload): Record.UploadPart = {
    val loaded = row(view, Markers, native(at), at, ClickHouseUploadRows.PartRowBytes).getOrElse(check.refuse(at, Refusal.MissingLink))
    marker(at, a, check.checked(at, Refusal.InvalidRecord)(
      if (a.history.nonEmpty) ClickHouseUploadRows.protectedPart(loaded) else part(loaded)))
  }

  private def checkIntent(view: ReadView, a: StoredUpload, at: Key): Unit = {
    val held = row(view, Intent, intentKey(a), at, check.MaxRenderBytes).getOrElse(check.refuse(at, Refusal.MissingLink))
    val expected = intended(a)
    check.need(check.checked(at, Refusal.InvalidRecord)(binding(held)) == expected, at, Refusal.MissingLink)
    if (a.history.nonEmpty) check.need(held == ClickHouseUploadRows.intentRow(a, expected.digest), at)
  }

  def installedDependencies(view: ReadView, r: Record.TerminalUpload, v: check.Values): check.Dependencies = installedDependenciesIn(view, r, v, None)
  /** The Files entrance: the same checks with the parents' view of the revisions. */
  def installedDependencies(view: ReadView, r: Record.TerminalUpload, v: check.Values, parents: ClickHouseTransferArchiveParents): check.Dependencies =
    installedDependenciesIn(view, r, v, Some(parents))
  private def installedDependenciesIn(view: ReadView, r: Record.TerminalUpload, v: check.Values, files: Option[ClickHouseTransferArchiveParents]): check.Dependencies = {
    val at = key(r)
    val open = check.declaration(r, v.declaration)
    val result = v.receipt.map(check.result(r, _))
    def revision(n: Int): Option[check.Cut] = {
      check.need(view.get(Source.name, SourceRow.key(r.owner, r.sourceKey)).exists(SourceRow.source(_) == r.session), at, Refusal.MissingLink)
      val observed = files.fold(cut(view, r.session, r.owner, r.sourceKey, n, at))(parentCut(view, _, r.session, r.owner, r.sourceKey, r.epoch, n, at))
      val tombstone = view.get(Tombstone.name, Tombstone.key(r.session))
      check.need(n > 0 && (observed.isDefined != tombstone.isDefined) && tombstone.forall(_.body == r.owner), at, Refusal.MissingLink)
      observed
    }
    val ingest = result.map { expected =>
      val receipt = row(view, Receipt, Receipt.key(r.session, r.request), at, check.MaxRenderBytes).getOrElse(check.refuse(at, Refusal.MissingLink))
      check.need(receipt == ReceiptRow.row(receiptDigest(r.declarationDigest), expected), at, Refusal.MissingLink)
      check.ReceiptBinding(r.owner, r.sourceKey, r.request, r.declarationDigest, expected)
    }
    check.Dependencies(open.base.flatMap(_ => revision(open.expectedRevision)), result.flatMap(a => revision(a.revision)), ingest)
  }

  def installedMarker(view: ReadView, p: Record.UploadPart): Row = {
    val a = byId(view, p.upload, key(p))
    ClickHouseUploadRows.terminalPartRow(a, p)
  }

  def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    fixed(view, at)
    pageIn(view, at, kind, after, bounds, None)
  }
  def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds, parents: ClickHouseTransferArchiveParents): Page = {
    fixedFiles(view, at, parents)
    pageIn(view, at, kind, after, bounds, Some(parents))
  }
  private def pageIn(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds,
    files: Option[ClickHouseTransferArchiveParents]): Page = {
    space(kind)
    after.foreach(_.check(kind, at.snapshot))
    val seek = after.map(_.position match {
      case CursorPosition.Keyset(last) => native(last)
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    })
    val width = math.min(bounds.records, math.max(1L, view.maxAnswerBytes / LocatorRowBytes).toInt)
    val keys = locators(view, kind, seek, width + 1)
    val records = Vector.newBuilder[Record]
    var count = 0
    var left = bounds.bytes
    var more = false
    val next = keys.iterator
    var last: Option[Key] = None
    while (!more && count < width && next.hasNext) {
      val k = logical(kind, next.next())
      val id = k.parts.head.asInstanceOf[Component.Id].value
      val a = byId(view, id, k)
      val r = if (kind == Logical.TerminalUpload) header(view, a, files) else marker(view, k, a)
      val measured = check.checked(k, Refusal.Limit)(M.encode(r).size.toLong)
      if (measured > left) {
        check.need(count != 0, k, Refusal.Limit)
        more = true
      } else {
        records += r
        left -= measured
        count += 1
        last = Some(k)
      }
    }
    Page(records.result(), Option.when(more || next.hasNext)(Cursor(kind, at.snapshot, CursorPosition.Keyset(last.get))))
  }

  private val Reverse = Vector(Logical.TerminalUpload, Logical.UploadPart)
  private val UuidPattern = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
  private def census(view: ReadView, table: chronicle.storage.clickhouse.Kind, kind: Logical, suffix: String): Long = physicalLimit(kind, 0) {
    val params = List("syntax" -> Parameter.Text("^" + UuidPattern + suffix + "$"))
    val bad = if (table == Intent) "0" else "countIf(NOT match(key, {syntax:String}))"
    val (count, malformed) = view.select(SnapshotQuery(s"SELECT count() AS total, $bad AS malformed FROM upload_census SETTINGS max_rows_to_read = $MaxLocatorVersions",
      List(SnapshotTable("upload_census", table.name, "")), if (table == Intent) Nil else params))(r => r.whole("total") -> r.whole("malformed")).head
    if (count > check.MaxPopulation) throw TransferFailure(Refusal.Limit, Some(kind))
    if (malformed != 0L) throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    count
  }
  private def position(at: ExportWitness.Target, index: Int, key: String): Bytes =
    at.snapshot.bytes ++ Vector(index.toByte) ++ key.getBytes(UTF_8).toVector
  private def resume(at: ExportWitness.Target, previous: Option[Bytes]): (Int, Option[String]) = previous.fold(0 -> Option.empty[String]) { bytes =>
    val prefix = at.snapshot.bytes
    def bad(): Nothing = throw TransferFailure(Refusal.InvalidCursor, Some(Logical.TerminalUpload))
    if (!bytes.startsWith(prefix) || bytes.size <= prefix.size + 1 || bytes.size > Keys.AlwaysFits * 4) bad()
    val index = bytes(prefix.size).toInt
    if (!Reverse.indices.contains(index)) bad()
    val key = new String(bytes.drop(prefix.size + 1).toArray, UTF_8)
    if (position(at, index, key) != bytes) bad()
    try logical(Reverse(index), key) catch { case _: TransferFailure => bad() }
    index -> Some(key)
  }

  private[clickhouse] def checkPrivateBindings(view: ReadView, maxVersions: Int): Unit = {
    require(maxVersions > 0)
    val live = Vector(UploadBy, UploadSrc, UploadPurge).exists { kind =>
      physicalLimit(Logical.TerminalUpload, 0) {
        view.select(SnapshotQuery(s"SELECT 1 AS present FROM private_uploads LIMIT 1 SETTINGS max_rows_to_read = $maxVersions",
          List(SnapshotTable("private_uploads", kind.name, "")), Nil))(_.whole("present")).nonEmpty
      }
    }
    if (live) throw TransferFailure(Refusal.LiveWork, Some(Logical.TerminalUpload))
  }

  /** A reverse sweep is necessary even at an empty kind's EOF: a rogue marker or intent has no parent page. */
  def checkProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    fixed(view, at)
    audit(view, at, after, bounds, None, None)
  }
  def checkProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds, parents: ClickHouseTransferArchiveParents): Option[Bytes] = {
    fixedFiles(view, at, parents)
    audit(view, at, after, bounds, None, Some(parents))
  }

  def checkImportedProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds, maximum: Int): Option[Bytes] = {
    fixed(view, at)
    audit(view, at, after, bounds, Some(maximum), None)
  }
  def checkImportedProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds, maximum: Int,
    parents: ClickHouseTransferArchiveParents): Option[Bytes] = {
    fixedFiles(view, at, parents)
    audit(view, at, after, bounds, Some(maximum), Some(parents))
  }

  private def audit(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds, maximum: Option[Int],
    files: Option[ClickHouseTransferArchiveParents]): Option[Bytes] = {
    val (index, previous) = resume(at, after)
    if (after.isEmpty) {
      checkPrivateBindings(view, MaxLocatorVersions)
      val uploads = census(view, Upload, Logical.TerminalUpload, "")
      val intents = census(view, Intent, Logical.TerminalUpload, "")
      val markers = census(view, Markers, Logical.UploadPart, "/[0-9]{10}")
      // Every header must point to a distinct exact intent: its UUID is stored in that intent. Equal cardinality
      // then proves reverse coverage, including extra intents with alien prefixes and empty terminal histories.
      if (intents != uploads) throw TransferFailure(if (intents > uploads) Refusal.Duplicate else Refusal.MissingLink, Some(Logical.TerminalUpload))
      if (uploads == 0L && markers == 0L) return None
      maximum.foreach { limit =>
        if (uploads > limit) throw TransferFailure(Refusal.Limit, Some(Logical.TerminalUpload))
        if (markers > limit.toLong * check.MaxMarkers) throw TransferFailure(Refusal.Limit, Some(Logical.UploadPart))
        val headers = locators(view, Logical.TerminalUpload, None, limit + 1)
        if (headers.size.toLong != uploads) throw TransferFailure(Refusal.InvalidDensity, Some(Logical.TerminalUpload))
        ClickHouseTransferUploadsImportProof.ordered(headers.map { raw =>
          val k = logical(Logical.TerminalUpload, raw)
          val a = byId(view, k.parts.head.asInstanceOf[Component.Id].value, k)
          check.need(a.history.nonEmpty, k)
          check.IntentProof(a.owner, a.key, a.requestId, a.serial, a.id, intended(a).digest, a.phase == UploadPhase.Committed)
        })
      }
    }
    def scan(index: Int, previous: Option[String]): Option[Bytes] = if (index == Reverse.size) None else {
      val kind = Reverse(index)
      val width = math.min(bounds.records, math.max(1L, view.maxAnswerBytes / LocatorRowBytes).toInt)
      val keys = locators(view, kind, previous, width)
      keys.foreach { nativeKey =>
        val k = logical(kind, nativeKey)
        val id = k.parts.head.asInstanceOf[Component.Id].value
        val a = byId(view, id, k)
        if (kind == Logical.UploadPart) marker(view, k, a)
        else {
          val parent = header(view, a, files)
          val first = forPart(id, 0)
          val parts = check.checked(first, Refusal.InvalidDensity)(ClickHouseUploadRows.partsOf(view, a))
          val observed = parts.map(p => marker(forPart(id, p.ordinal), a, p))
          if (a.history.isEmpty) check.markers(parent, observed) else check.survivingMarkers(parent, observed)
        }
      }
      keys.lastOption match {
        case Some(last) => Some(position(at, index, last))
        case None => scan(index + 1, None)
      }
    }
    scan(index, previous)
  }

  def productBlock(view: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
    fixed(view, at)
    productBlockIn(at, obligation, offset)
  }
  def productBlock(view: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long, parents: ClickHouseTransferArchiveParents): Bytes = {
    fixedFiles(view, at, parents)
    productBlockIn(at, obligation, offset)
  }
  private def productBlockIn(at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
    val key = obligation.parent
    key.parts match {
      case Vector(Component.Id(_)) if key.kind == Logical.TerminalUpload => ()
      case _ => check.refuse(key, Refusal.InvalidBytes)
    }
    check.need(obligation.binding == at.reservation.binding && obligation.form == ValueForm.SemanticJson &&
      Set(ValueField.Declaration, ValueField.Receipt)(obligation.field) && offset >= 0L && offset % BlockBytes == 0L &&
      offset < obligation.ref.length, key, Refusal.InvalidBytes)
    // There is no blocked field under the admitted render limit. An inline field has no product block at any offset.
    if (obligation.ref.length > BlockBytes) check.refuse(key, Refusal.Limit)
    check.refuse(key, Refusal.InvalidBytes)
  }
}
