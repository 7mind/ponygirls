package chronicle.storage.clickhouse

import chronicle.storage.transfer.{ExportWitness, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import scala.collection.immutable.SortedMap
import ponygirls.clickhouse.{Parameter, ReadView, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

/** Payload-free product addresses. An address declares a cut, not permission to read unrelated stages. */
private[clickhouse] object ClickHouseTransferArchiveOrder {
  import ClickHouseTransferArchiveProducts.{receiptKey, revisionKey}
  import ClickHouseTransferArchiveValues.*

  final case class RevisionAddress(id: RevisionId, owner: String, epoch: UUID, origin: ArchiveOrigin,
    segments: Int, messages: Int, records: Int, files: Vector[Long])
  final case class SegmentAddress(number: Int, first: Int, messages: Int, firstRecord: Int, records: Int, sparse: Boolean)
  final case class OriginAddress(head: RevisionAddress, segments: Vector[SegmentAddress]) {
    private lazy val messageSegments = segments.filter(_.messages > 0)
    private lazy val recordSegments = segments.filter(_.sparse)
    def messagesFrom(index: Long): Iterator[SegmentAddress] = seek(messageSegments, index)(s => s.first.toLong + s.messages)
    def recordsFrom(index: Long): Iterator[SegmentAddress] = seek(recordSegments, index)(s => s.firstRecord.toLong + s.records)
    private def seek(rows: Vector[SegmentAddress], index: Long)(end: SegmentAddress => Long): Iterator[SegmentAddress] = {
      var left = 0
      var right = rows.size
      while (left < right) {
        val middle = left + (right - left) / 2
        if (end(rows(middle)) <= index) left = middle + 1 else right = middle
      }
      (left until rows.size).iterator.map(rows)
    }
  }
  final case class ReceiptAddress(owner: String, sourceKey: String, request: UUID, session: UUID) {
    def key: Key = receiptKey(owner, sourceKey, request)
  }
  private def originKey(kind: Kind, id: ArchiveOrigin): Key = Key(kind, Vector(Part.Archive(id)))
  private def revisionAnchor(kind: Kind, id: RevisionId): Key = Key(kind, Vector(Part.Id(id.session), Part.Num(id.revision)))

  /** The caller feeds an independent product census (not source manifest expectations). The cap is charged
    * before retaining each locator, and no payload, stage handle, read unit or byte window is retained. */
  final class Catalogue private[ClickHouseTransferArchiveOrder] (val witness: ExportWitness.Target, val revisions: SortedMap[Key, RevisionAddress],
    val origins: SortedMap[Key, OriginAddress], val receipts: SortedMap[Key, ReceiptAddress]) {
    private val byRevision = Map(Kind.Revision -> revisions, Kind.RevisionFile -> revisions.filter(_._2.files.nonEmpty))
    private val byOrigin = Map(Kind.Origin -> origins,
      Kind.Message -> origins.filter(_._2.head.messages > 0),
      Kind.RecordKey -> origins.filter { (_, a) => a.recordsFrom(0).hasNext && a.head.origin.isInstanceOf[ArchiveOrigin.Epoch] },
      Kind.File -> origins.filter(_._2.head.files.nonEmpty), Kind.FileBlock -> origins.filter(_._2.head.files.exists(_ > 0)))

    def revision(id: RevisionId): Option[RevisionAddress] = revisions.get(revisionKey(id))
    def origin(id: ArchiveOrigin): Option[OriginAddress] = origins.get(originKey(Kind.Origin, id))
    def verify(at: ExportWitness.Target): Unit = if (at != witness) throw TransferFailure(Refusal.TargetChanged)

    /** The component anchors have the same ordering as full keys. At a continuation the anchor's range can
      * still contain the successor. The caller seeks within that range, never from its beginning. */
    def revisionRanges(kind: Kind, after: Option[Key]): Iterator[RevisionAddress] = {
      val seek = after.map(a => revisionAnchor(Kind.Revision, revisionOf(a)))
      val tree = byRevision(kind)
      seek.fold(tree)(tree.rangeFrom).valuesIterator
    }
    def originRanges(kind: Kind, after: Option[Key]): Iterator[OriginAddress] = {
      val seek = after.map { a => a.parts.head match {
        case Part.Archive(id) => originKey(Kind.Origin, id)
        case _ => refuse(a, Refusal.InvalidCursor)
      }}
      val tree = byOrigin(kind)
      seek.fold(tree)(tree.rangeFrom).valuesIterator
    }
    def receiptRanges(after: Option[Key]): Iterator[ReceiptAddress] =
      after.fold(receipts)(receipts.rangeFrom).iterator.collect { case (k, r) if after.forall(keyOrder.lt(_, k)) => r }
  }
  def revisionOf(key: Key): RevisionId = key.parts.take(2) match {
    case Vector(Part.Id(session), Part.Num(revision)) if revision > 0 && revision.isValidInt => RevisionId(session, revision.toInt)
    case _ => refuse(key, Refusal.InvalidCursor)
  }

  /** Decode native metadata for callers preparing the catalogue in short, head-checked census units.
    * Only the typed addresses survive. A prefix is a native prefix; it never comes from a manifest payload. */
  final case class CensusBounds(rows: Int, nativeRows: Long, nativeBytes: Long, statement: FiniteDuration) {
    require(rows > 0 && rows <= Bounds.Production.records && nativeRows > 0 && nativeBytes > 0)
  }
  final case class SourceAddress(owner: String, key: String, session: UUID)
  final case class SpanAddress(native: String, source: UUID, epoch: UUID, file: Int, bucket: Long, start: Long)

  final class ErasureProof private[ClickHouseTransferArchiveOrder] (val source: UUID, val at: ExportWitness.Target)

  /** A session identifier is not enough to excuse an unexplained product row. The caller supplies the
    * checked census unit; no code can construct the exemption without the native purge authorities. */
  def erasureProof(view: ReadView, at: ExportWitness.Target, source: SourceAddress): Option[ErasureProof] = {
    if (view.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
    val id = source.session
    Option.when(
      view.get(ChronicleKinds.Tombstone.name, ChronicleKinds.Tombstone.key(id)).exists(_.body == source.owner) &&
      view.get(ChronicleKinds.PurgeQ.name, ChronicleKinds.PurgeQ.key(id)).exists(_.body == source.owner) &&
      view.get(ChronicleKinds.Src.name, ChronicleKinds.Src.key(id)).isEmpty &&
      view.get(ChronicleKinds.Source.name, SourceRow.key(source.owner, source.key)).exists(SourceRow.source(_) == id)
    )(new ErasureProof(id, at))
  }

  /** Call before retaining a census page, and reserve the additional grouping budget before assembly. */
  final class CensusBudget(maxBytes: Long) {
    private var remaining = maxBytes
    def left: Long = remaining
    def revision(r: RevisionAddress): Unit = charge(revisionKey(r.id), 768L + r.owner.length * 4L + r.files.size * 32L)
    def segment(native: String, epoch: UUID): Unit = charge(originKey(Kind.Origin, ArchiveOrigin.Epoch(epoch)), 512L + native.length * 4L)
    def receipt(a: ReceiptAddress): Unit = charge(a.key, 256L + (a.owner.length + a.sourceKey.length) * 4L)
    def span(a: SpanAddress): Unit = charge(Key(Kind.File, Vector(Part.Archive(ArchiveOrigin.Epoch(a.epoch)), Part.Num(a.file))), 256L + a.native.length * 4L)
    def charge(key: Key, bytes: Long): Unit = {
      check(key, bytes >= 0 && bytes <= remaining, Refusal.Limit)
      remaining -= bytes
    }
  }

  /** Independent census can walk flat UUID keys by these leading byte prefixes. Their concatenation
    * orders canonical lowercase UUIDs as unsigned 128-bit IDs, without ordering escaped owner text. */
  val uuidPrefixes: Vector[String] = "0123456789abcdef".iterator.map(_.toString).toVector

  /** Single native locator seek. SnapshotTable may read all earlier versions under a parent prefix.
    * Frozen admission, not LIMIT, bounds the supported product population. */
  private def seek[A](view: ReadView, kind: chronicle.storage.clickhouse.Kind, fields: String, filter: String,
    prefix: String, after: Option[String], bounds: CensusBounds)(decode: ponygirls.clickhouse.Record => A): Vector[A] = {
    require(prefix.nonEmpty && after.forall(_.startsWith(prefix)), "census seek must name a native prefix")
    view.select(SnapshotQuery(s"SELECT key, $fields FROM inventory WHERE key > {after:String} $filter ORDER BY key ASC LIMIT {count:UInt64} " +
      s"SETTINGS max_rows_to_read = ${bounds.nativeRows}, max_bytes_to_read = ${bounds.nativeBytes}, read_overflow_mode = 'throw'",
      List(SnapshotTable("inventory", kind.name, prefix)), List("after" -> Parameter.Text(after.getOrElse("")),
        "count" -> Parameter.Whole(bounds.rows.toLong)), Some(bounds.statement)))(decode)
  }
  def sources(view: ReadView, prefix: String, after: Option[String], bounds: CensusBounds): Vector[(String, SourceAddress)] = {
    seek(view, ChronicleKinds.Source, "body", "", prefix, after, bounds) { r =>
      val key = r.text("key")
      val parts = Stored.parts(ChronicleKinds.Source, key)
      val owner = Keys.textOf(parts(0)); val source = Keys.textOf(parts(1))
      val session = Stored.id(ChronicleKinds.Source, r.text("body"))
      val address = SourceAddress(owner, source, session)
      if (SourceRow.key(owner, source) != key) throw TransferFailure(Refusal.InvalidRecord, Some(Kind.IngestReceipt))
      key -> address
    }
  }
  def revisions(view: ReadView, prefix: String, after: Option[String], bounds: CensusBounds, maxFiles: Int,
    resolve: UUID => Option[SourceAddress], files: Boolean = false): Vector[(String, Option[RevisionAddress])] = {
    val fields = "s1, s2, n1, JSONExtractInt(body,'records') AS records, JSONHas(body,'rawRoot') AS fs, " +
      "JSONExtractString(body,'rawState') != '' AS epoch_state, JSONLength(body,'files') AS files, " +
      s"if(files <= $maxFiles, toString(arrayMap(f -> JSONExtractInt(f,'bytes'), JSONExtractArrayRaw(body,'files'))), '') AS ends"
    seek(view, ChronicleKinds.Rev, fields, "", prefix, after, bounds) { r =>
      val key = r.text("key")
      val parts = Stored.parts(ChronicleKinds.Rev, key)
      val id = RevisionId(Stored.id(ChronicleKinds.Rev, parts(0)), Stored.number(ChronicleKinds.Rev, parts(1), 10))
      val logical = revisionKey(id)
      val owner = resolve(id.session).getOrElse(refuse(logical, Refusal.MissingLink)).owner
      val value = view.get(ChronicleKinds.Tombstone.name, ChronicleKinds.Tombstone.key(id.session)) match {
        case Some(tombstone) =>
          val purge = view.get(ChronicleKinds.PurgeQ.name, ChronicleKinds.PurgeQ.key(id.session))
          check(logical, tombstone.body == owner && purge.exists(_.body == owner), Refusal.MissingLink)
          None
        case None =>
          check(logical, r.whole("fs") == (if (files) 1L else 0L), Refusal.Placement)
          check(logical, r.whole("files") <= maxFiles, Refusal.Limit)
          val extent = RevRow.extent(key, r.text("s1"), r.text("s2"), r.whole("n1"))
          val raw = checked(logical, Refusal.InvalidRecord)(io.circe.parser.parse(r.text("ends")).flatMap(_.as[Vector[Long]]).toOption)
            .getOrElse(refuse(logical, Refusal.InvalidRecord))
          check(logical, raw.size.toLong == r.whole("files") && r.whole("records").isValidInt)
          val origin = if (r.whole("epoch_state") == 0L) ArchiveOrigin.Legacy(id) else ArchiveOrigin.Epoch(extent.epoch)
          Some(RevisionAddress(id, owner, extent.epoch, origin, extent.segments, extent.messages, r.whole("records").toInt, raw))
      }
      key -> value
    }
  }
  def segments(view: ReadView, prefix: String, after: Option[String], bounds: CensusBounds): Vector[(String, UUID, UUID, SegmentAddress)] = {
    val fields = "n1, n2, notEmpty(a1[3]) AS sparse, JSONExtractInt(body,'firstRecord') AS first_record, JSONExtractInt(body,'records') AS records"
    seek(view, ChronicleKinds.Seg, fields, "", prefix, after, bounds) { r =>
      val key = r.text("key")
      val parts = Stored.parts(ChronicleKinds.Seg, key)
      def count(name: String): Int = {
        val n = r.whole(name)
        if (n < 0 || !n.isValidInt) throw TransferFailure(Refusal.InvalidDensity, Some(Kind.Origin))
        n.toInt
      }
      val segment = SegmentAddress(Stored.number(ChronicleKinds.Seg, parts(2), 10), count("n1"), count("n2"),
        count("first_record"), count("records"), r.whole("sparse") != 0L)
      (key, Stored.id(ChronicleKinds.Seg, parts(0)), Stored.id(ChronicleKinds.Seg, parts(1)), segment)
    }
  }
  def receipts(view: ReadView, prefix: String, after: Option[String], bounds: CensusBounds,
    resolve: UUID => Option[SourceAddress]): Vector[(String, ReceiptAddress)] = {
    seek(view, ChronicleKinds.Receipt, "length(body) AS size", "", prefix, after, bounds) { r =>
      val key = r.text("key")
      val parts = Stored.parts(ChronicleKinds.Receipt, key)
      val session = Stored.id(ChronicleKinds.Receipt, parts(0)); val request = Stored.id(ChronicleKinds.Receipt, parts(1))
      val owner = resolve(session).getOrElse(throw TransferFailure(Refusal.MissingLink, Some(Kind.IngestReceipt)))
      key -> ReceiptAddress(owner.owner, owner.key, request, session)
    }
  }

  def committedUploads(view: ReadView, prefix: String, after: Option[String], bounds: CensusBounds): Vector[(String, UUID)] = {
    seek(view, ChronicleKinds.Upload, "n1", s"AND n1 = ${ClickHouseUploadRows.phase(chronicle.api.UploadPhase.Committed)}",
      prefix, after, bounds) { r =>
      val key = r.text("key")
      key -> Stored.id(ChronicleKinds.Upload, key)
    }
  }

  /** Independent reverse coverage of committed upload bindings, including after content erasure.
    * Two committed attempts of an identity cannot both be what ordinary reopen retrieves. */
  def checkCommitted(view: ReadView, id: UUID, maxValueBytes: Long): Unit = {
    val bindingKey = Key(Kind.TerminalUpload, Vector(Part.Id(id)))
    val (attempt, _) = ClickHouseTransferArchiveProducts.boundAttempt(view, bindingKey, id, maxValueBytes)
    val key = receiptKey(attempt.owner, attempt.key, attempt.requestId)
    check(key, attempt.phase == chronicle.api.UploadPhase.Committed, Refusal.MissingLink)
    val latest = ClickHouseTransferArchiveProducts.boundIntent(view, key, attempt.owner, attempt.key, attempt.requestId)
    check(key, latest.exists(_.upload == id), Refusal.Duplicate)
    ClickHouseTransferArchiveProducts.readReceipt(view, attempt.owner, attempt.key, attempt.requestId, attempt.source, maxValueBytes)
      .getOrElse(refuse(key, Refusal.MissingLink))
  }

  def rawSpans(view: ReadView, prefix: String, after: Option[String], bounds: CensusBounds): Vector[SpanAddress] = {
    val kind = ChronicleKinds.RawSpan
    seek(view, kind, "n1", "", prefix, after, bounds) { r =>
      val key = r.text("key")
      val parts = Stored.parts(kind, key)
      val source = Stored.id(kind, parts(0)); val epoch = Stored.id(kind, parts(1))
      val file = Stored.number(kind, parts(2), 10)
      def coordinate(at: Int): Long = parts(at).toLongOption.filter(n => n >= 0 && Keys.number(n, 19) == parts(at)).getOrElse(Stored.broken(kind))
      SpanAddress(key, source, epoch, file, coordinate(3), coordinate(4))
    }
  }

  /** The caller accumulates each native census page once. Keep its temporary vectors within the same charged
    * budget as the ordered catalogue, then release them. The segment scan is independent of the revision cuts. */
  def prepareFromCensus(at: ExportWitness.Target, revisions: Vector[RevisionAddress],
    segments: Vector[(String, UUID, UUID, SegmentAddress)], receipts: Vector[ReceiptAddress], spans: Vector[SpanAddress],
    erasing: Set[ErasureProof], maxLocatorBytes: Long, maxSegmentsPerOrigin: Int, maxFilesPerRevision: Int): Catalogue = {
    // Account for the grouping maps, their vectors, sorting and the still-live inputs before allocating any of them.
    val peak = new CensusBudget(maxLocatorBytes)
    revisions.foreach(peak.revision)
    segments.foreach { (native, _, epoch, _) => peak.segment(native, epoch) }
    receipts.foreach(peak.receipt)
    spans.foreach(peak.span)
    erasing.foreach { proof =>
      if (proof.at != at) throw TransferFailure(Refusal.TargetChanged)
      peak.charge(Key(Kind.Revision, Vector(Part.Id(proof.source))), 128L)
    }
    val erased = erasing.map(_.source)
    val byPhysical = revisions.groupBy(r => r.id.session -> r.epoch)
    val native = segments.groupMap(row => row._2 -> row._3)(_._4)
    native.keysIterator.foreach { case (source, epoch) =>
      val key = originKey(Kind.Origin, ArchiveOrigin.Epoch(epoch))
      check(key, byPhysical.contains(source -> epoch) || erased(source), Refusal.MissingLink)
    }
    spans.foreach { a =>
      val cuts = byPhysical.get(a.source -> a.epoch)
      val id = cuts.fold[ArchiveOrigin](ArchiveOrigin.Epoch(a.epoch))(_.head.origin)
      val key = Key(Kind.File, Vector(Part.Archive(id), Part.Num(a.file)))
      check(key, cuts.nonEmpty || erased(a.source), Refusal.MissingLink)
      cuts.foreach { held =>
        check(key, held.exists(r => r.files.lift(a.file).exists(a.start < _)), Refusal.InvalidDensity)
      }
    }
    val origins = byPhysical.valuesIterator.map { cuts =>
      val first = cuts.head
      val key = originKey(Kind.Origin, first.origin)
      check(key, cuts.forall(_.origin == first.origin) && (first.origin.isInstanceOf[ArchiveOrigin.Epoch] || cuts.size == 1), Refusal.Duplicate)
      val physical = first.id.session -> first.epoch
      val greatest = first.origin match {
        case _: ArchiveOrigin.Legacy => first
        case _: ArchiveOrigin.Epoch =>
          check(key, cuts.forall(_.files.size == 1))
          cuts.maxBy(a => (a.files.head, a.segments, a.id.revision))
      }
      val held = native.getOrElse(physical, Vector.empty)
      check(key, held.size <= maxSegmentsPerOrigin, Refusal.Limit)
      OriginAddress(greatest, held.sortBy(_.number))
    }
    prepare(at, revisions.iterator, origins, receipts.iterator, peak.left, maxSegmentsPerOrigin, maxFilesPerRevision)
  }

  def prepare(at: ExportWitness.Target, revisions: Iterator[RevisionAddress], origins: Iterator[OriginAddress],
    receipts: Iterator[ReceiptAddress], maxLocatorBytes: Long, maxSegmentsPerOrigin: Int, maxFilesPerRevision: Int): Catalogue = {
    var remaining = maxLocatorBytes
    def charge(key: Key, bytes: Long): Unit = {
      check(key, bytes >= 0 && bytes <= remaining, Refusal.Limit)
      remaining -= bytes
    }
    var rs = SortedMap.empty[Key, RevisionAddress](using keyOrder)
    var os = SortedMap.empty[Key, OriginAddress](using keyOrder)
    var as = SortedMap.empty[Key, ReceiptAddress](using keyOrder)
    val sourceEpoch = scala.collection.mutable.HashMap.empty[UUID, ArchiveOrigin]
    revisions.foreach { r =>
      val key = revisionKey(r.id)
      charge(key, 1024L + r.owner.length * 8L + r.files.size * 32L)
      check(key, r.files.size <= maxFilesPerRevision, Refusal.Limit)
      check(key, r.id.revision > 0 && r.segments >= 0 && r.messages >= 0 && r.records >= 0 && r.files.forall(_ >= 0))
      check(key, !rs.contains(key), Refusal.Duplicate)
      check(key, sourceEpoch.get(r.epoch).forall(_ == r.origin), Refusal.Duplicate)
      sourceEpoch.put(r.epoch, r.origin)
      rs = rs.updated(key, r)
    }
    origins.foreach { o =>
      val key = originKey(Kind.Origin, o.head.origin)
      charge(key, 1024L + o.segments.size * 256L)
      check(key, o.segments.size <= maxSegmentsPerOrigin, Refusal.Limit)
      check(key, rs.get(revisionKey(o.head.id)).contains(o.head) && !os.contains(key), Refusal.MissingLink)
      var number = 0
      var message = 0
      var record = 0
      o.segments.foreach { s =>
        check(key, (s.number, s.first, s.firstRecord) == ((number, message, record)) && s.messages >= 0 && s.records >= 0 &&
          s.messages <= Int.MaxValue - message && s.records <= Int.MaxValue - record && (!s.sparse || s.records > 0), Refusal.InvalidDensity)
        number += 1; message += s.messages; record += s.records
      }
      check(key, (number, message, record) == ((o.head.segments, o.head.messages, o.head.records)), Refusal.InvalidDensity)
      os = os.updated(key, o)
    }
    rs.valuesIterator.foreach { r =>
      val k = revisionKey(r.id)
      val o = os.getOrElse(originKey(Kind.Origin, r.origin), refuse(k, Refusal.MissingLink))
      check(k, r.id.session == o.head.id.session && r.owner == o.head.owner && r.epoch == o.head.epoch && r.segments <= o.head.segments &&
        r.messages <= o.head.messages && r.records <= o.head.records && r.files.size == o.head.files.size &&
        r.files.zip(o.head.files).forall(_ <= _), Refusal.InvalidDensity)
    }
    receipts.foreach { a =>
      charge(a.key, 1024L + 2L * (a.owner.length + a.sourceKey.length) * 4L)
      check(a.key, !as.contains(a.key), Refusal.Duplicate)
      as = as.updated(a.key, a)
    }
    new Catalogue(at, rs, os, as)
  }
}
