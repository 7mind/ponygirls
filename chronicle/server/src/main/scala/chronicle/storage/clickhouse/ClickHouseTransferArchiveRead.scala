package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, ResumableSha256, Wire}
import chronicle.storage.transfer.{Backend, ExportWitness, NativeHead, Refusal, TargetId, TransferFailure}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.clickhouse.{Parameter, ReadView, RuntimeInventory, SnapshotQuery, SnapshotTable, StagedRow, StagedValue}

/** Dark reader over a caller-owned short unit. The order directory is an independently prepared,
  * payload-free census; none of these methods keeps a ReadView or reads an importer stage. */
private[clickhouse] final class ClickHouseTransferArchiveRead(native: RuntimeInventory,
  catalogue: ClickHouseTransferArchiveOrder.Catalogue, limits: StorageLimits, maxValueBytes: Long,
  maxProductCheckBytes: Long, maxLineBytes: Int, maxRawRows: Int, files: Option[ClickHouseTransferFilesDirectory] = None)
    extends ClickHouseTransferKindSeam.FileWindows {
  import ClickHouseTransferArchiveOrder.*
  import ClickHouseTransferArchiveProducts.*
  import ClickHouseTransferArchiveValues.*
  import ClickHouseTransferArchiveFiles.fileKey

  private def bind(view: ReadView, at: ExportWitness.Target): Unit = {
    catalogue.verify(at)
    files match {
      case None => placement(at.reservation.placement)
      case Some(d) => if (at.reservation.placement != Placement.Files(d.root)) throw TransferFailure(Refusal.Placement, Some(Kind.FileExtent))
    }
    val id = TargetId(native.identity(), native.database, Backend.ClickHouse)
    val observed = native.current().fold(NativeHead(id, 0L, utf8(id.instance.toString)))(event => NativeHead(id, event.sequence, utf8(event.id)))
    if (at.reservation.target != id || at.head != observed || view.head != observed.generation) throw TransferFailure(Refusal.TargetChanged)
  }
  private def originKey(kind: Kind, id: ArchiveOrigin): Key = Key(kind, Vector(Part.Archive(id)))

  private[clickhouse] def cut(view: ReadView, address: RevisionAddress): StoredRevision = {
    val key = revisionKey(address.id)
    val k = RevRow.key(address.id.session, address.id.revision)
    checked(key, Refusal.InvalidRecord) {
      val held = boundedRow(view, key, ChronicleKinds.Rev.name, k, Vector("envelope"), maxValueBytes).getOrElse(refuse(key, Refusal.MissingLink))
      val value = RevRow.value(held)
      canonicalSize(key, value.envelope, maxValueBytes)
      val c = held.columns
      check(key, RevRow.extent(k, c.s1, c.s2, c.n1) == value.extent && c.n2 == value.described && held.key == k &&
        value.revision == address.id.revision && value.source == address.id.session && origin(value, files.map(_.root)) == address.origin &&
        value.epoch == address.epoch && value.segments == address.segments && value.messages == address.messages && value.records == address.records &&
        value.files.map(_.bytes).toVector == address.files, Refusal.MissingLink)
      value
    }
  }

  private[clickhouse] def revisionRecord(address: RevisionAddress, revision: StoredRevision): Record.Revision = {
    val key = revisionKey(address.id)
    portableRevision(address, revision, revision.rawState.map(state => checked(key, Refusal.InvalidBytes)(java.util.HexFormat.of().parseHex(state).toVector)), maxValueBytes)
  }
  /** The same for either placement: a directory cut's whole resumable state is rebuilt from its authenticated bytes. */
  private[clickhouse] def revisionRecord(view: ReadView, address: RevisionAddress, revision: StoredRevision): Record.Revision =
    files.fold(revisionRecord(address, revision)) { d =>
      portableRevision(address, revision, d.state(view, revisionKey(address.id), revision), maxValueBytes)
    }
  private[clickhouse] def revisionFile(address: RevisionAddress, revision: StoredRevision, index: Int): Record.RevisionFile =
    portableFile(address, revision, index)
  private[clickhouse] def segment(view: ReadView, epoch: OriginAddress, address: SegmentAddress): StoredSegment = {
    val k = originKey(Kind.Origin, epoch.head.origin)
    val native = ChronicleKinds.Seg.key(epoch.head.id.session, epoch.head.epoch, address.number)
    checked(k, Refusal.InvalidRecord) {
      val held = view.get(ChronicleKinds.Seg.name, native).getOrElse(refuse(k, Refusal.MissingLink))
      val s = SegRow.value(held)
      check(k, held.key == native && s.source == epoch.head.id.session && s.epoch == epoch.head.epoch &&
        (s.number, s.first, s.messages, s.firstRecord, s.records, s.stages(2).nonEmpty) ==
          ((address.number, address.first, address.messages, address.firstRecord, address.records, address.sparse)), Refusal.MissingLink)
      s
    }
  }

  private[clickhouse] def message(view: ReadView, o: OriginAddress, s: SegmentAddress, index: Int): (Record.Message, MessageProduct, io.circe.Json) = {
    val address = o.head
    val key = Key(Kind.Message, Vector(Part.Archive(address.origin), Part.Num(index)))
    val seg = segment(view, o, s)
    check(key, index >= s.first && index.toLong < s.first.toLong + s.messages && seg.stages.head.nonEmpty, Refusal.MissingLink)
    // Limit memory before materializing the nested JSON as service data. Length(value), not its held size
    // projection, is the admission measurement. Leave room for escaped JSON on the engine reply line.
    val cap = maxValueBytes.min((view.maxAnswerBytes - 1024) / 8)
    val nativeKey = ChronicleKinds.Seg.key(seg.source, seg.epoch, seg.number)
    val wireBytes = "length(value) + length(fold) + length(message_id) + length(size) + length(cost)"
    val found = view.select(SnapshotQuery(s"SELECT length(value) AS actual, $wireBytes AS wire_bytes, " +
      "actual > 0 AND actual <= {cap:UInt64} AND wire_bytes <= {wire:UInt64} AS admitted, " +
      "if(admitted,message_id,'') AS id, if(admitted,value,'') AS body, if(admitted,fold,'') AS folded, " +
      "if(admitted,size,'') AS saved_size, if(admitted,cost,'') AS saved_cost " +
      s"FROM ${ChronicleTables.Messages.name} WHERE namespace = {owner:String} AND source = {source:String} AND stage = {stage:String} AND ordinal = {index:UInt32} " +
      "AND stage IN (SELECT a1[1] FROM segment WHERE key = {segment:String}) LIMIT 2",
      List(SnapshotTable("segment", ChronicleKinds.Seg.name, nativeKey)), List("owner" -> Parameter.Text(address.owner),
        "source" -> Parameter.Text(seg.source.toString), "stage" -> Parameter.Text(seg.stages.head), "index" -> Parameter.Whole(index.toLong),
        "segment" -> Parameter.Text(nativeKey), "cap" -> Parameter.Whole(cap), "wire" -> Parameter.Whole((view.maxAnswerBytes - 1024) / 8)), Some(limits.admittedStatement))) { row =>
      (row.text("id"), row.whole("actual"), row.whole("wire_bytes"), row.text("body"), row.text("folded"), row.text("saved_size"), row.text("saved_cost"))
    }
    check(key, found.size == 1, Refusal.InvalidDensity)
    val (id, actual, returnedBytes, value, fold, size, cost) = found.head
    check(key, actual > 0 && actual <= cap && returnedBytes <= (view.maxAnswerBytes - 1024) / 8, Refusal.Limit)
    val json = checked(key, Refusal.InvalidRecord)(Wire.parse(value))
    val record = new Record.Message(address.origin, index, id, semantic(key, json, maxValueBytes))
    val product = messageRow(record, json, limits.stagedRowBytes - Measure.json(address.owner), maxValueBytes)
    check(key, product.bytes == actual && product.bytes.toString == size && product.cost.toString == cost &&
      product.row.values(2) == StagedValue.Text(fold))
    (record, product, json)
  }

  private[clickhouse] def messageCoverage(view: ReadView, o: OriginAddress, address: SegmentAddress): Unit = {
    val s = segment(view, o, address)
    val k = originKey(Kind.Origin, o.head.origin)
    check(k, s.stages.head.nonEmpty == (address.messages > 0), Refusal.InvalidDensity)
    if (address.messages > 0) {
      val nativeKey = ChronicleKinds.Seg.key(s.source, s.epoch, s.number)
      val rows = view.select(SnapshotQuery(s"SELECT count() AS total, min(ordinal) AS first, max(ordinal) AS last " +
        s"FROM ${ChronicleTables.Messages.name} WHERE namespace = {owner:String} AND source = {source:String} AND stage = {stage:String} " +
        "AND stage IN (SELECT a1[1] FROM segment WHERE key = {segment:String})",
        List(SnapshotTable("segment", ChronicleKinds.Seg.name, nativeKey)), List("owner" -> Parameter.Text(o.head.owner),
          "source" -> Parameter.Text(s.source.toString), "stage" -> Parameter.Text(s.stages.head),
          "segment" -> Parameter.Text(nativeKey)), Some(limits.admittedStatement))) { row =>
        (row.whole("total"), row.whole("first"), row.whole("last"))
      }
      check(k, rows == Vector((address.messages.toLong, address.first.toLong, address.first.toLong + address.messages - 1)), Refusal.InvalidDensity)
    }
  }

  /** Read the names in the reverse direction as well. A raw stage cannot hide an extra row merely
    * because no RawSpan refers to it; every actual row must tile the segment's declared file ranges. */
  private[clickhouse] def rawCoverage(view: ReadView, o: OriginAddress, address: SegmentAddress, cap: Int): Long = {
    val s = segment(view, o, address)
    val k = originKey(Kind.Origin, o.head.origin)
    check(k, s.stages(1).nonEmpty == s.raw.nonEmpty, Refusal.InvalidDensity)
    if (s.raw.isEmpty) 0L
    else {
      val nativeKey = ChronicleKinds.Seg.key(s.source, s.epoch, s.number)
      val rows = view.select(SnapshotQuery(s"SELECT ordinal, file, byte_offset, length(content) AS bytes " +
        s"FROM ${ChronicleTables.Raw.name} WHERE namespace = {owner:String} AND source = {source:String} AND stage = {stage:String} " +
        "AND stage IN (SELECT a1[2] FROM segment WHERE key = {segment:String}) ORDER BY ordinal LIMIT {count:UInt64}",
        List(SnapshotTable("segment", ChronicleKinds.Seg.name, nativeKey)), List("owner" -> Parameter.Text(o.head.owner),
          "source" -> Parameter.Text(s.source.toString), "stage" -> Parameter.Text(s.stages(1)),
          "segment" -> Parameter.Text(nativeKey), "count" -> Parameter.Whole(cap.toLong + 1L)), Some(limits.admittedStatement))) { row =>
        (row.whole("ordinal"), row.text("file").toIntOption, row.text("byte_offset").toLongOption, row.whole("bytes"))
      }
      check(k, rows.size <= cap, Refusal.Limit)
      check(k, s.raw.map(_.file).distinct.size == s.raw.size && s.raw.forall(r => r.file >= 0 && r.file < o.head.files.size &&
        r.offset >= 0 && r.bytes > 0 && r.bytes <= o.head.files(r.file) - r.offset), Refusal.InvalidDensity)
      val ends = s.raw.map(r => r.file -> (r.offset, r.offset + r.bytes)).toMap
      val cuts = scala.collection.mutable.Map.from(s.raw.map(r => r.file -> r.offset))
      var spans = 0L
      rows.zipWithIndex.foreach { case ((ordinal, f, start, bytes), index) =>
        val file = f.getOrElse(refuse(k, Refusal.InvalidDensity))
        val offset = cuts.getOrElse(file, refuse(k, Refusal.InvalidDensity))
        val stop = ends(file)._2
        check(k, ordinal == index && start.contains(offset) && bytes > 0 && bytes <= stop - offset && bytes <= chronicle.EpochWriter.segmentBytes,
          Refusal.InvalidDensity)
        cuts.update(file, offset + bytes)
        spans = Math.addExact(spans, (offset + bytes - 1L) / RawFiles.BucketBytes - offset / RawFiles.BucketBytes + 1L)
      }
      check(k, ends.forall { (file, ends) => cuts(file) == ends._2 }, Refusal.InvalidDensity)
      spans
    }
  }

  private[clickhouse] def rawSpanCoverage(view: ReadView, address: RevisionAddress, expected: Long): Unit = {
    val key = originKey(Kind.Origin, address.origin)
    val prefix = ChronicleKinds.RawSpan.prefix(address.id.session, address.epoch)
    val actual = view.select(SnapshotQuery("SELECT count() AS total FROM spans", List(SnapshotTable("spans", ChronicleKinds.RawSpan.name, prefix)),
      Nil, Some(limits.admittedStatement)))(_.whole("total"))
    check(key, actual == Vector(expected), Refusal.InvalidDensity)
  }

  /** All named stage queries share the exact owner, source, stage and segment predicate. */
  private def named[A](view: ReadView, owner: String, seg: StoredSegment, slot: Int, table: String,
    projection: String, suffix: String, extra: List[(String, Parameter)])(decode: ponygirls.clickhouse.Record => A): Vector[A] = {
    val key = ChronicleKinds.Seg.key(seg.source, seg.epoch, seg.number)
    view.select(SnapshotQuery(s"SELECT $projection FROM $table WHERE namespace = {owner:String} AND source = {source:String} " +
      s"AND stage = {stage:String} AND stage IN (SELECT a1[${slot + 1}] FROM naming WHERE key = {segment:String}) $suffix",
      List(SnapshotTable("naming", ChronicleKinds.Seg.name, key)), List("owner" -> Parameter.Text(owner),
        "source" -> Parameter.Text(seg.source.toString), "stage" -> Parameter.Text(seg.stages(slot)), "segment" -> Parameter.Text(key)) ++ extra,
      Some(limits.admittedStatement)))(decode)
  }

  private def extent(view: ReadView, owner: String, seg: StoredSegment, slot: Int, table: String): (Long, Long, Long) =
    named(view, owner, seg, slot, table, "count() AS total, min(ordinal) AS first, max(ordinal) AS last", "", Nil)(r =>
      (r.whole("total"), r.whole("first"), r.whole("last"))).head

  private[clickhouse] def recordCoverage(view: ReadView, owner: OriginAddress, address: SegmentAddress): Unit = {
    val seg = segment(view, owner, address)
    if (seg.stages(2).nonEmpty) {
      val (count, min, max) = extent(view, owner.head.owner, seg, 2, ChronicleTables.Records.name)
      val k = Key(Kind.RecordKey, Vector(Part.Archive(owner.head.origin), Part.Num(seg.firstRecord.toLong)))
      check(k, count > 0 && count <= seg.records && min >= seg.firstRecord && max < seg.firstRecord.toLong + seg.records,
        Refusal.InvalidDensity)
    }
  }

  private[clickhouse] def fragmentRows(view: ReadView, owner: OriginAddress, address: SegmentAddress): (Long, Iterator[StagedRow]) = {
    val s = segment(view, owner, address)
    val key = Key(Kind.Message, Vector(Part.Archive(owner.head.origin), Part.Num(s.first.toLong)))
    check(key, s.fragments >= 0 && s.stages(3).nonEmpty == (s.fragments > 0), Refusal.InvalidDensity)
    if (s.fragments == 0) 0L -> Iterator.empty
    else {
      val (count, min, max) = extent(view, owner.head.owner, s, 3, ChronicleTables.Fragments.name)
      check(key, count == s.fragments && min == 0 && max == count - 1L, Refusal.InvalidDensity)
      val cap = ArchiveProjection.fragmentBytes.toLong
      val batch = (view.maxAnswerBytes / (8 * (cap + 128))).min(16L)
      check(key, batch > 0, Refusal.Limit)
      val rows = Iterator.unfold(0L) { from =>
        if (from >= count) None
        else {
          val take = batch.min(count - from)
          val staged = named(view, owner.head.owner, s, 3, ChronicleTables.Fragments.name,
            "ordinal, length(value) AS bytes, if(bytes <= {cap:UInt64},value,'') AS text",
            "AND ordinal >= {from:UInt32} ORDER BY ordinal LIMIT {take:UInt64}",
            List("from" -> Parameter.Whole(from), "take" -> Parameter.Whole(take), "cap" -> Parameter.Whole(cap))) { r =>
            check(key, r.whole("bytes") <= cap, Refusal.Limit)
            StagedRow(r.whole("ordinal"), List(StagedValue.Text(r.text("text"))))
          }
          check(key, staged.size == take && staged.zipWithIndex.forall((r, i) => r.ordinal == from + i), Refusal.InvalidDensity)
          Some(staged -> (from + take))
        }
      }.flatten
      count -> rows
    }
  }

  private[clickhouse] def keys(view: ReadView, o: OriginAddress, s: SegmentAddress, after: Option[Key]): Iterator[Record] = {
    val archive = o.head.origin
    val anchor = Key(Kind.RecordKey, Vector(Part.Archive(archive), Part.Num(s.firstRecord.toLong)))
    val prior = after.filter(_.parts.head == Part.Archive(archive))
    val index = prior.collect { case Key(_, Vector(_, Part.Num(n), _)) => n }.getOrElse(0L)
    val start = index.max(s.firstRecord.toLong)
    val end = s.firstRecord.toLong + s.records
    if (!s.sparse || start >= end) Iterator.empty
    else {
      val seg = segment(view, o, s)
      def read(from: Long) = {
        val found = named(view, o.head.owner, seg, 2, ChronicleTables.Records.name,
          "ordinal, length(keys) AS bytes, if(bytes <= 129,keys,'') AS hashes",
          "AND ordinal >= {from:UInt32} ORDER BY ordinal LIMIT 2", List("from" -> Parameter.Whole(from))) { r =>
          val ordinal = r.whole("ordinal")
          check(anchor, r.whole("bytes") <= 129, Refusal.Limit)
          check(anchor, ordinal >= from && ordinal < end, Refusal.InvalidDensity)
          StagedRow(ordinal, List(StagedValue.Text(r.text("hashes"))))
        }
        check(anchor, (from != s.firstRecord.toLong || found.nonEmpty) &&
          (found.size != 2 || found(0).ordinal < found(1).ordinal), Refusal.InvalidDensity)
        found.headOption
      }
      Iterator.unfold(start) { from =>
        if (from >= end) None
        else read(from).map { row =>
          check(anchor, row.ordinal >= from && row.ordinal < end, Refusal.InvalidDensity)
          val digests = row.values match {
            case List(StagedValue.Text(text)) if text.length <= 129 => text.split(" ", -1).toVector.map(digest(anchor, _)).sortBy(_.hex)
            case _ => refuse(anchor, Refusal.InvalidRecord)
          }
          check(anchor, digests.nonEmpty && digests.distinct.size == digests.size && digests.size <= 2)
          digests.map(d => Record.RecordKey(archive, row.ordinal.toInt, d)) -> (row.ordinal + 1L)
        }
      }.flatten.filter(r => prior.forall(keyOrder.lt(_, key(r))))
    }
  }

  private def seek(view: ReadView, kind: Kind, after: Option[Key]): Iterator[Record] = {
    def beginning(a: ArchiveOrigin, part: Int): Long = after.filter(_.parts.head == Part.Archive(a)).flatMap(_.parts.lift(part)).collect {
      case Part.Num(n) => n + 1L
    }.getOrElse(0L)
    def eligible(key: Key): Boolean = after.forall(keyOrder.lt(_, key))
    kind match {
      case Kind.Revision => catalogue.revisionRanges(kind, after).filter(a => eligible(revisionKey(a.id))).map(a => revisionRecord(view, a, cut(view, a)))
      case Kind.RevisionFile => catalogue.revisionRanges(kind, after).flatMap { a =>
        val first = after.filter(revisionOf(_) == a.id).map(_.parts.last).collect { case Part.Num(n) => n + 1L }.getOrElse(0L)
        lazy val held = cut(view, a)
        (first until a.files.size.toLong).iterator.map(i => revisionFile(a, held, i.toInt))
      }
      case Kind.Origin => catalogue.originRanges(kind, after).filter(o => eligible(originKey(kind, o.head.origin))).map { o =>
        val a = o.head
        val revision = cut(view, a)
        val path = a.origin match {
          case _: ArchiveOrigin.Epoch => Some(revision.files.head.path)
          case _: ArchiveOrigin.Legacy => None
        }
        Record.Origin(a.origin, a.id.session, path, a.messages, path.fold(0)(_ => a.records))
      }
      case Kind.Message => catalogue.originRanges(kind, after).flatMap { o =>
        val first = beginning(o.head.origin, 1)
        o.messagesFrom(first).flatMap { s =>
          (first.max(s.first.toLong) until s.first.toLong + s.messages).iterator.map(i => message(view, o, s, i.toInt)._1)
        }
      }
      case Kind.RecordKey => catalogue.originRanges(kind, after).flatMap { o =>
        val first = (beginning(o.head.origin, 1) - 1L).max(0L)
        o.recordsFrom(first).flatMap(keys(view, o, _, after))
      }
      // A directory archive has no wire byte: its bytes are its extents, once for each origin's final file, in key order.
      case Kind.FileBlock if files.nonEmpty => Iterator.empty
      case Kind.FileExtent if files.nonEmpty => catalogue.originRanges(Kind.File, after).flatMap { o =>
        files.get.records(view, fileKey(Kind.FileExtent, FileId(o.head.origin, 0)), o.head.origin, cut(view, o.head))
      }.filter(r => after.forall(keyOrder.lt(_, key(r))))
      case Kind.File | Kind.FileBlock => catalogue.originRanges(kind, after).flatMap { o =>
        val a = o.head
        val start = (beginning(a.origin, 1) - (if (kind == Kind.FileBlock) 1L else 0L)).max(0L)
        lazy val held = cut(view, a)
        (start until a.files.size.toLong).iterator.flatMap { i =>
          val id = FileId(a.origin, i.toInt)
          if (kind == Kind.File) Iterator.single(Record.File(id, revisionFile(a, held, i.toInt).prefix))
          else {
            val bytes = a.files(i.toInt)
            val offset = after.filter(k => k.parts.take(2) == fileKey(Kind.FileBlock, id).parts).map(_.parts.last).collect {
              case Part.Num(p) => if (p <= Long.MaxValue - BlockBytes) p + BlockBytes else Long.MaxValue
            }.getOrElse(0L)
            Iterator.unfold(offset) { p =>
              Option.when(p < bytes) {
                val length = (bytes - p).min(BlockBytes.toLong).toInt
                Record.FileBlock(id, p, ClickHouseTransferArchiveFiles.window(view, a.owner, held, id, p, length)) -> (p + length)
              }
            }
          }
        }
      }
      case Kind.IngestReceipt => catalogue.receiptRanges(after).map { a =>
        readReceipt(view, a.owner, a.sourceKey, a.request, a.session, maxValueBytes).getOrElse(refuse(a.key, Refusal.MissingLink))
      }
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
  }

  def page(view: ReadView, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    bind(view, at)
    after.foreach(_.check(kind, at.snapshot))
    val predecessor = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
    if (kind == Kind.FileBlock) predecessor.foreach { k =>
      k.parts match {
        case Vector(Part.Archive(id), Part.Num(file), Part.Num(offset)) =>
          val length = catalogue.origin(id).flatMap(o => Option.when(file >= 0 && file.isValidInt)(file.toInt).flatMap(o.head.files.lift))
          check(k, offset >= 0 && offset % BlockBytes == 0 && length.exists(offset < _), Refusal.InvalidCursor)
        case _ => refuse(k, Refusal.InvalidCursor)
      }
    }
    val input = seek(view, kind, predecessor).buffered
    val rows = Vector.newBuilder[Record]
    var count = 0
    var bytes = 0L
    var last = Option.empty[Key]
    var truncated = false
    while (!truncated && count < bounds.records && input.hasNext) {
      val row = input.next()
      val k = key(row)
      val size = encode(row).size.toLong
      if (size > bounds.bytes - bytes) {
        check(k, count > 0, Refusal.Limit)
        truncated = true
      } else {
        rows += row; count += 1; bytes += size; last = Some(k)
      }
    }
    // A full record-count page needs no payload lookahead: the following call proves EOF, if any.
    val next = if (truncated || count == bounds.records) last.map(k => Cursor(kind, at.snapshot, CursorPosition.Keyset(k))) else None
    val page = Page(rows.result(), next)
    page.check(kind, after, at.snapshot, bounds)
    bind(view, at)
    page
  }

  def fileWindow(view: ReadView, at: ExportWitness.Target, file: FileId, offset: Long, length: Int): Bytes = {
    bind(view, at)
    val o = catalogue.origin(file.origin).getOrElse(refuse(fileKey(Kind.File, file), Refusal.MissingLink))
    val held = cut(view, o.head)
    val bytes = files.fold(ClickHouseTransferArchiveFiles.window(view, o.head.owner, held, file, offset, length)) { d =>
      d.window(view, fileKey(Kind.File, file), held, file.file, offset, length)
    }
    bind(view, at)
    bytes
  }

  /** The catalogue must come from the independent native census, which also verifies reverse coverage of
    * source mappings, segments and receipt/upload bindings. This walk checks each retained cut, not only
    * the origin's greatest cut. A resumable position names a complete revision proof. */
  def checkProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    bind(view, at)
    if (after.isEmpty) files.foreach(d => ClickHouseTransferArchiveFilesChecks.complement(this, d, view, catalogue))
    val position = after.map(bytes => decodeCursor(checked(Key(Kind.Revision, Vector.empty), Refusal.InvalidCursor)(
      UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes.toArray)).toString)))
    position.foreach { c =>
      if (c.kind != Kind.Revision && c.kind != Kind.IngestReceipt) throw TransferFailure(Refusal.InvalidCursor, Some(c.kind))
      c.check(c.kind, at.snapshot)
    }
    val last = position.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
    val next = if (last.exists(_.kind == Kind.IngestReceipt)) None
      else catalogue.revisionRanges(Kind.Revision, last).find(a => last.forall(keyOrder.lt(_, revisionKey(a.id))))
    val result = next.map { a =>
      val k = revisionKey(a.id)
      val o = catalogue.origin(a.origin).getOrElse(refuse(k, Refusal.MissingLink))
      files.fold(ClickHouseTransferArchiveChecks.revision(this, view, a, o, maxProductCheckBytes, maxLineBytes, maxValueBytes, maxRawRows)) { d =>
        ClickHouseTransferArchiveFilesChecks.revision(this, d, view, a, o, maxProductCheckBytes, maxLineBytes, maxValueBytes)
      }
      k
    }.orElse {
      catalogue.receiptRanges(last.filter(_.kind == Kind.IngestReceipt)).nextOption().map { a =>
        readReceipt(view, a.owner, a.sourceKey, a.request, a.session, maxValueBytes).getOrElse(refuse(a.key, Refusal.MissingLink))
        a.key
      }
    }
    bind(view, at)
    result.map(k => utf8(encodeCursor(Cursor(k.kind, at.snapshot, CursorPosition.Keyset(k)))))
  }

  def productBlock(view: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
    bind(view, at)
    val k = obligation.parent
    check(k, obligation.binding == at.reservation.binding && obligation.form == ValueForm.SemanticJson && obligation.ref.length > BlockBytes &&
      offset >= 0 && offset < obligation.ref.length && offset % BlockBytes == 0, Refusal.InvalidBytes)
    val body = (k.kind, obligation.field, k.parts) match {
      case (Kind.Revision, ValueField.Envelope, _) =>
        val a = catalogue.revision(revisionOf(k)).getOrElse(refuse(k, Refusal.MissingLink))
        val held = cut(view, a)
        revisionRecord(view, a, held)
        held.envelope
      case (Kind.Message, ValueField.Message, Vector(Part.Archive(id), Part.Num(n))) if n >= 0 && n.isValidInt =>
        val o = catalogue.origin(id).getOrElse(refuse(k, Refusal.MissingLink))
        val s = o.messagesFrom(n).nextOption().filter(_.first <= n).getOrElse(refuse(k, Refusal.MissingLink))
        message(view, o, s, n.toInt)._3
      case (Kind.IngestReceipt, ValueField.Result, _) =>
        val a = catalogue.receipts.getOrElse(k, refuse(k, Refusal.MissingLink))
        readReceiptWithBody(view, a.owner, a.sourceKey, a.request, a.session, maxValueBytes).getOrElse(refuse(k, Refusal.MissingLink))._2
      case _ => refuse(k, Refusal.InvalidBytes)
    }
    val bytes = canonicalJson(body)
    check(k, bytes.size == obligation.ref.length && Digest.hash(bytes) == obligation.ref.sha256, Refusal.InvalidBytes)
    bind(view, at)
    bytes.slice(offset.toInt, (offset + BlockBytes).min(bytes.size.toLong).toInt)
  }
}
