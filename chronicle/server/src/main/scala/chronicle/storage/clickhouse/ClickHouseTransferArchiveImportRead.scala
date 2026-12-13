package chronicle.storage.clickhouse

import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import ponygirls.clickhouse.{ReadView, RuntimeInventory, SnapshotTable}

/** Independent, head-bound product census for Archive. Audit keys outside all cursor prefixes first. */
private[clickhouse] object ClickHouseTransferArchiveImportRead {
  import ClickHouseTransferArchiveOrder.*
  import ClickHouseTransferArchiveValues.*
  import ClickHouseTransferSourcesRead.{physicalGuard, select}

  private val Uuid = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"
  private val IntKey = "[0-9]{10}"
  private val LongKey = "[0-9]{19}"
  private val Whole = physicalGuard("")
  private val Prefix = physicalGuard("0")
  private val PageRows = 32
  private val LocatorBytes = Bounds.Production.bytes
  private val MaxRevisions = 319
  private val MaxFiles = 319
  private val MaxRawRows = 512
  private val MaxSegments = MaxRevisions
  private val MaxSpans = 2 * MaxRawRows
  private val MaxReceipts = 319

  private def audit(view: ReadView, kind: Kind, logical: Logical, cap: Int, parts: String*): Long = {
    val key = Key(logical, Vector.empty)
    val good = if (parts.isEmpty) "0" else s"match(key,'^${parts.mkString("/")}$$')"
    val result = select(view, key, Whole, s"SELECT count() AS total, countIf(NOT ($good)) AS bad FROM addresses",
      List(SnapshotTable("addresses", kind.name, "")), Nil)(r => r.whole("total") -> r.whole("bad")).head
    check(key, result._2 == 0L, Refusal.InvalidRecord)
    check(key, result._1 <= cap, Refusal.Limit)
    result._1
  }

  def prepare(view: ReadView, native: RuntimeInventory, at: ExportWitness.Target, storage: StorageLimits): Prepared = {
    val src = ClickHouseTransferSourcesRead.prepareRead(view, native, at, ClickHouseTransferSources.measured)
    val mappings = src.addresses.map(a => a.session -> a).toMap
    val cap = CensusBounds(PageRows, Prefix.rows, Prefix.bytes, storage.admittedStatement)
    val left = new CensusBudget(LocatorBytes - src.locatorBytes)

    def census[A](kind: Kind, logical: Logical, maximum: Int, pattern: String*)(page: (String, Option[String]) => Vector[A])
      (address: A => String, retain: A => Unit): Vector[A] = {
      val key = Key(logical, Vector.empty)
      val total = audit(view, kind, logical, maximum, pattern*)
      val out = Vector.newBuilder[A]
      var remaining = total
      // Canonical addresses are exhausted by these disjoint UUID prefixes; there is no skip on an empty page.
      if (total > 0) uuidPrefixes.foreach { prefix =>
        var after = Option.empty[String]
        var done = false
        while (!done) {
          val rows = checked(key, Refusal.InvalidRecord)(page(prefix, after))
          check(key, rows.size <= remaining, Refusal.InvalidDensity)
          rows.foreach { r => retain(r); out += r }
          remaining -= rows.size
          after = rows.lastOption.map(address)
          done = rows.size < cap.rows
        }
      }
      check(key, remaining == 0L, Refusal.InvalidDensity)
      out.result()
    }

    // Until the upload owner is installed, an otherwise unexplained upload or intent must not disappear.
    audit(view, ChronicleKinds.Upload, Logical.TerminalUpload, 0)
    audit(view, ChronicleKinds.Intent, Logical.TerminalUpload, 0)
    val revision = census(ChronicleKinds.Rev, Logical.Revision, MaxRevisions, Uuid, IntKey) { (p, a) =>
      revisions(view, p, a, cap, MaxFiles, mappings.get)
    }(_._1, _._2.foreach(left.revision)).flatMap(_._2)
    val segment = census(ChronicleKinds.Seg, Logical.Origin, MaxSegments, Uuid, Uuid, IntKey) { (p, a) =>
      segments(view, p, a, cap)
    }(_._1, r => left.segment(r._1, r._3))
    val span = census(ChronicleKinds.RawSpan, Logical.File, MaxSpans, Uuid, Uuid, IntKey, LongKey, LongKey) { (p, a) =>
      rawSpans(view, p, a, cap)
    }(_.native, left.span)
    val receipt = census(ChronicleKinds.Receipt, Logical.IngestReceipt, MaxReceipts, Uuid, Uuid) { (p, a) =>
      receipts(view, p, a, cap, mappings.get)
    }(_._1, r => left.receipt(r._2)).map(_._2)
    val live = revision.iterator.map(_.id.session).toSet
    val remnant = (segment.iterator.map(_._2) ++ span.iterator.map(_.source)).filterNot(live).toSet
    val erased = remnant.iterator.flatMap(id => mappings.get(id).flatMap(erasureProof(view, at, _))).toSet
    val catalogue = prepareFromCensus(at, revision, segment, receipt, span, erased, left.left, MaxSegments, MaxFiles)
    val measured = ClickHouseTransferArchiveProducts.measuredPopulation
    new Prepared(src, new ClickHouseTransferArchiveRead(native, catalogue, storage, measured.valueBytes,
      measured.originRawBytes + measured.originMessageBytes, measured.originRawBytes.toInt, MaxRawRows))
  }

  final class Prepared private[ClickHouseTransferArchiveImportRead] (sources: ClickHouseTransferSourcesRead.Prepared,
    archive: ClickHouseTransferArchiveRead) extends ClickHouseTransferKindSeam.FileWindows {
    def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page =
      if (kind == Logical.Source) sources.page(view, at, kind, after, bounds) else archive.page(view, at, kind, after, bounds)
    def productBlock(view: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
      archive.productBlock(view, at, obligation, offset)
    def fileWindow(view: ReadView, at: ExportWitness.Target, file: FileId, offset: Long, length: Int): Bytes =
      archive.fileWindow(view, at, file, offset, length)

    def checkProducts(view: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = after match {
      case None => sources.checkProducts(view, at, None, bounds).map(0.toByte +: _).orElse(archive.checkProducts(view, at, None, bounds).map(1.toByte +: _))
      case Some(bytes) if bytes.headOption.contains(0.toByte) =>
        sources.checkProducts(view, at, Some(bytes.tail), bounds).map(0.toByte +: _).orElse(archive.checkProducts(view, at, None, bounds).map(1.toByte +: _))
      case Some(bytes) if bytes.headOption.contains(1.toByte) && bytes.size > 1 =>
        archive.checkProducts(view, at, Some(bytes.tail), bounds).map(1.toByte +: _)
      case _ => refuse(Key(Logical.Source, Vector.empty), Refusal.InvalidCursor)
    }
  }
}
