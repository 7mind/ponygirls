package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.Wire
import chronicle.api.IngestReceipt
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{ReadView, Row, RuntimeInventory, StagedTable}

/** Test-only archive seam for the two real purged parents in the paired fixture. Remove when the archive
  * importer supplies kinds Source and IngestReceipt. No live head, job, revision or publication is planted. */
private[clickhouse] final class ClickHouseTransferWorkCohortsParents(native: RuntimeInventory) extends ClickHouseTransferKindSeam {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferSources as Sources
  import ClickHouseTransferWorkCohortsFrames.{inlineResult, refuse, requireAt}

  val family = FamilyOrder.Archive
  val kinds = Set(Logical.Source, Logical.IngestReceipt)
  val tables = Vector.empty[StagedTable]
  val groups = Map(Logical.IngestReceipt -> GroupLimit(2, Sources.measured.byReceipt, Sources.measured.receiptBytes))
  private def receipt(r: Record.IngestReceipt): (Row, Json) = {
    val json = inlineResult(key(r), r.result)
    val id = Wire.decode(IngestReceipt.codecJson, json).sessionId
    ClickHouseTransferArchiveProducts.receiptRow(r, id, json, Vector.empty, Sources.measured.envelopeBytes) -> json
  }
  private def tombstone(r: Record.Source): Vector[Row] = {
    Sources.shape(r)
    requireAt(key(r), r.tombstone, Refusal.InvalidRecord)
    Vector(SourceRow.row(r.owner, r.sourceKey, r.session), Sources.tombstone(r.session, r.owner))
  }
  private def products(r: Record): Vector[Row] = r match {
    case q: Record.Source => tombstone(q)
    case i: Record.IngestReceipt => Vector(receipt(i)._1)
    case _ => refuse(key(r), Refusal.InvalidRecord)
  }
  def stage(row: Record): NativeRow = {
    def text(s: String) = Json.fromString(s)
    val doc = row match {
      case r: Record.Source => Json.arr(text(r.session.toString), text(r.owner), text(r.sourceKey), Json.fromInt(r.revision))
      case r: Record.IngestReceipt => Json.arr(text(r.owner), text(r.sourceKey), text(r.request.toString), text(r.digest), receipt(r)._2)
      case _ => refuse(key(row), Refusal.InvalidRecord)
    }
    NativeRow(doc, products(row).map(r => NativeIdentity(r.kind, r.key)))
  }
  def restore(kind: Logical, value: Json): Record = {
    def bad(): Nothing = throw TransferFailure(Refusal.InvalidBytes, Some(kind))
    def text(value: Json) = value.asString.getOrElse(bad())
    (kind, value.asArray) match {
      case (Logical.Source, Some(Vector(id, owner, digest, rev))) =>
        Record.Source(UUID.fromString(text(id)), text(owner), text(digest), rev.asNumber.flatMap(_.toInt).getOrElse(bad()), None, true)
      case (Logical.IngestReceipt, Some(Vector(owner, source, request, digest, result))) =>
        Record.IngestReceipt(text(owner), text(source), UUID.fromString(text(request)), text(digest), Value.SemanticJson(result))
      case _ => bad()
    }
  }
  def cost(r: Record, input: FrozenRecord): IO[Cost] = IO {
    val rows = products(r)
    Cost(rows.size.toLong, rows.map(Measure.of).sum, rows.map(RawFiles.maxControlLine).max, 0, 0, Vector.empty, 0, Set.empty, 0)
  }
  def validate(s: StageView, r: Record, p: Option[Bytes]): Option[Bytes] = {
    requireAt(key(r), p.isEmpty, Refusal.InvalidCursor)
    r match {
      case q: Record.Source =>
        val group = Sources.receipts(q, Sources.measured)
        s.group(Logical.IngestReceipt, Vector(Part.Text(q.owner), Part.Text(q.sourceKey))).foreach {
          case i: Record.IngestReceipt => group.add(i, receipt(i)._2, Vector.empty)
          case other => refuse(key(other), Refusal.InvalidRecord)
        }
        requireAt(key(q), group.maximum == q.revision, Refusal.InvalidRecord)
      case _ => products(r)
    }
    None
  }
  def coverage(s: StageView, p: Option[Bytes]): Option[Bytes] = None
  def promote(unit: ReadView, s: StageView, r: Record, p: Option[Bytes]): Promotion = {
    val rows = products(r)
    Promotion(Vector.empty, (v, _) => rows.foreach(v.put), None, Vector.empty)
  }
  private def prepared(view: ReadView, at: ExportWitness.Target) = ClickHouseTransferSourcesRead.prepareRead(view, native, at, Sources.measured)
  def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = kind match {
    case Logical.Source => prepared(view, at).page(view, at, kind, after, bounds)
    case Logical.IngestReceipt =>
      val parents = prepared(view, at).page(view, at, Logical.Source, None, Bounds.Production).records.collect { case r: Record.Source => r }
      val rows = OwnerOperationRows.rows(view, ReceiptRow.kind, "").map { row =>
        val (digest, answer) = ReceiptRow.value(row)
        val parent = parents.find(_.session == answer.sessionId).getOrElse(throw TransferFailure(Refusal.MissingLink, Some(kind)))
        Record.IngestReceipt(parent.owner, parent.sourceKey, answer.requestId, digest, Value.SemanticJson(Wire.encode(IngestReceipt.codecJson, answer)))
      }.toVector.sortBy(key)(using keyOrder)
      val tail = after.fold(rows)(c => rows.filter(r => keyOrder.lt(c.position.asInstanceOf[CursorPosition.Keyset].last, key(r))))
      val selected = tail.take(bounds.records)
      Page(selected, Option.when(selected.size < tail.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(selected.last)))))
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  }
  def productBlock(unit: ReadView, at: ExportWitness.Target, o: BlockObligation, offset: Long): Bytes = refuse(o.parent, Refusal.InvalidBytes)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, p: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    prepared(unit, at).checkProducts(unit, at, p, bounds)
  }
}
