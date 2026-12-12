package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, ReadView, Row, StagedTable}

private[clickhouse] final class ClickHouseTransferPublicationTags(config: EngineConfig, bounds: Bounds)
  extends ClickHouseTransfer.FrozenAdmission {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferPublicationTagsFacts.*
  import ClickHouseTransferPublicationTagsRead.{Products, address, answerRoom}

  val family = ImportClosure.FamilyOrder.Publication
  val kinds = ClickHouseTransferPublicationTagsFacts.kinds
  val groups: Map[Logical, GroupLimit] = kinds.iterator.map(_ -> GroupLimit(1, GroupRows, GroupBytes)).toMap
  val tables = Vector.empty[StagedTable]

  def stage(row: Record): NativeRow = {
    def frame(id: UUID, tag: String, tail: Vector[Json]) = Json.arr((Vector(Json.fromString(id.toString), Json.fromString(tag)) ++ tail)*)
    val doc = row match {
      case r: Record.PublicationTag => frame(r.generation, r.tag, Vector.empty)
      case r: Record.LineageTag => frame(r.lineage, r.tag, Vector(Json.fromLong(r.pieces)))
      case r: Record.TagDelta => frame(r.generation, r.tag, Vector(Json.fromLong(r.delta)))
      case _ => refuse(key(row), Refusal.InvalidRecord)
    }
    NativeRow(doc, address(row).toVector.map(r => NativeIdentity(r.kind, r.key)))
  }
  def restore(kind: Logical, native: Json): Record = {
    val k = Key(kind, Vector.empty)
    def bad(): Nothing = refuse(k, Refusal.InvalidBytes)
    def text(j: Json): String = j.asString.getOrElse(bad())
    def number(j: Json): Long = j.asNumber.flatMap(_.toLong).getOrElse(bad())
    def id(j: Json): UUID = {
      val s = text(j); val v = scala.util.Try(UUID.fromString(s)).getOrElse(bad())
      if (s != v.toString) bad()
      v
    }
    (kind, native.asArray) match {
      case (Logical.PublicationTag, Some(Vector(g, t))) => Record.PublicationTag(id(g), text(t))
      case (Logical.LineageTag, Some(Vector(g, t, n))) => Record.LineageTag(id(g), text(t), number(n))
      case (Logical.TagDelta, Some(Vector(g, t, n))) => Record.TagDelta(id(g), text(t), number(n))
      case _ => bad()
    }
  }

  private def weight(binding: Digest, row: Record): Long = {
    // Parent frames are supplied by their families. Reserve headroom for their JSON framing and key escaper;
    // the restored census is independently checked by both this same charge and the control's actual frame charge.
    val framed = if (kinds(row.kind)) ClickHouseTransferStage.prepare(row, binding, _ => this).frameBytes
      else Measure.HeaderBytes + 8L * encode(row).size
    framed + address(row).fold(0L)(Measure.of)
  }
  private def census(binding: Digest, requested: Bounds, answer: Long): Census =
    new Census(answerRoom(answer), requested.bytes, weight(binding, _))

  private def price(row: Record, projection: Option[Row]): Cost = {
    val k = key(row)
    if (row.kind == Logical.TagDelta) refuse(k, Refusal.UnrepresentableStaging)
    val rows = address(row).toVector ++ projection
    Cost(rows.size.toLong, rows.iterator.map(Measure.of).sum, rows.iterator.map(RawFiles.maxControlLine).maxOption.getOrElse(0L),
      0L, 0L, Vector.empty, 0, Set.empty, additionalConsumed = 0)
  }
  def cost(row: Record, source: FrozenRecord): IO[Cost] = IO {
    if (row.kind == Logical.TagDelta) refuse(key(row), Refusal.UnrepresentableStaging)
    // This family needs its complete frozen census for the last count's projection cost.
    refuse(key(row), Refusal.NotReady)
  }
  def admitFrozen(source: ExportView, manifest: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = IO.defer {
    val snapshot = source.witness.snapshot
    val checked = census(snapshot, bounds, config.maxAnswerBytes)
    def walk(kind: Logical): IO[Unit] = {
      val accumulator = new KindAccumulator(kind)
      def read(after: Option[Cursor]): IO[Unit] = source.page(kind, after).flatMap { page =>
        IO {
          page.check(kind, after, snapshot, bounds)
          page.records.foreach { r => checked.add(r); accumulator.add(r) }
        } *> page.next.fold(IO.unit)(c => IO.defer(read(Some(c))))
      }
      read(None) *> IO {
        if (accumulator.finish() != manifest.kinds(kind.ordinal)) throw TransferFailure(Refusal.ManifestMismatch, Some(kind))
      }
    }
    scan.traverse_(walk) *> IO {
      val projections = checked.finish()
      new ClickHouseTransfer.FrozenPlan {
        def cost(row: Record, input: FrozenRecord): IO[Cost] = IO {
          requireAt(input.source.witness.snapshot == snapshot, key(row), Refusal.SourceChanged)
          price(row, projections.get(key(row)))
        }
      }
    }
  }

  def validate(stage: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = {
    val k = key(row)
    requireAt(position.isEmpty, k, Refusal.InvalidCursor)
    row match {
      case r: Record.LineageTag => requireAt(r.pieces > 0L, k, Refusal.InvalidRecord)
      case _: Record.TagDelta => refuse(k, Refusal.UnrepresentableStaging)
      case _: Record.PublicationTag => ()
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    None
  }
  def coverage(stage: StageView, position: Option[Bytes]): Option[Bytes] = {
    requireAt(position.isEmpty, Key(Logical.PublicationTag, Vector.empty), Refusal.InvalidCursor)
    val checked = census(stage.binding, stage.bounds, config.maxAnswerBytes)
    restoredSweep.foreach { kind =>
      var previous = Option.empty[Key]
      var next = stage.next(kind, Vector.empty, previous)
      while (next.nonEmpty) {
        val row = next.get; val k = key(row)
        requireAt(k.kind == kind && previous.forall(keyOrder.lt(_, k)), k, Refusal.InvalidCursor)
        checked.add(row)
        previous = Some(k); next = stage.next(kind, Vector.empty, previous)
      }
    }
    // A StageView charges every restored frame. Use the same archive keys as the frozen census,
    // without restoring the intervening unworked revisions or unrelated sources.
    checked.archiveKeys.foreach { k =>
      checked.add(stage.get(Link.Exact(k)).getOrElse(refuse(k, Refusal.MissingLink)))
    }
    checked.finish()
    None
  }

  def promote(unit: ReadView, stage: StageView, row: Record, position: Option[Bytes]): Promotion = {
    validate(stage, row, position)
    val k = key(row)
    val products = row match {
      case r: Record.LineageTag =>
        val native = address(r).get
        val projection = if (stage.next(row.kind, k.parts.take(1), Some(k)).nonEmpty) None else {
          val read = new Products(unit)
          val earlier = read.group(row.kind, r.lineage).map { case t: Record.LineageTag => t.tag; case x => refuse(key(x), Refusal.InvalidRecord) }
          read.projection(r.lineage, earlier :+ r.tag)
        }
        Vector(native) ++ projection
      case _ => Vector.empty
    }
    Promotion(Vector.empty, (v, acks) => {
      requireAt(acks.isEmpty, k, Refusal.InvalidRecord)
      products.foreach { p =>
        if (p.kind == ChronicleKinds.LTag.name) requireAt(v.get(p.kind, p.key).isEmpty, k, Refusal.Duplicate)
        v.put(p)
      }
    }, None, Vector.empty)
  }

  private def head(unit: ReadView, at: ExportWitness.Target): Unit =
    if (unit.head != at.head.generation) throw TransferFailure(Refusal.TargetChanged)
  def page(unit: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], limits: Bounds): Page = {
    head(unit, at)
    val read = new Products(unit)
    val records = (kind match {
      case Logical.PublicationTag => read.memberships()
      case Logical.LineageTag | Logical.TagDelta => read.counters(kind)
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }).sortBy(key)(using keyOrder)
    val start = after.fold(0) { cursor =>
      cursor.check(kind, at.snapshot)
      val cut = cursor.position.asInstanceOf[CursorPosition.Keyset].last
      val index = records.indexWhere(key(_) == cut)
      requireAt(index >= 0, cut, Refusal.InvalidCursor); index + 1
    }
    var room = limits.bytes
    var end = start
    while (end < records.size && end - start < limits.records && room > 0L) {
      val r = records(end); val n = encode(r).size
      if (n > room) room = 0L
      else { room -= n; end += 1 }
    }
    if (start < records.size) requireAt(end > start, key(records(start)), Refusal.Limit)
    val result = Page(records.slice(start, end), Option.when(end < records.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(records(end - 1))))))
    result.check(kind, after, at.snapshot, limits); result
  }
  def productBlock(unit: ReadView, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes =
    refuse(obligation.parent, Refusal.InvalidRecord)
  def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], limits: Bounds): Option[Bytes] = {
    head(unit, at)
    requireAt(after.isEmpty, Key(Logical.PublicationTag, Vector.empty), Refusal.InvalidCursor)
    new Products(unit).check()
    None
  }
}
