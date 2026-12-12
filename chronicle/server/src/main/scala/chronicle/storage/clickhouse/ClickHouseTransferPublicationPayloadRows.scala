package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{GenerationRows, ProblemPassages, Wire}
import chronicle.api.{PassageInfo, PassageSourceSpan}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.{HCursor, Json}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{StagedRow, StagedTable, StagedValue}

private[clickhouse] object ClickHouseTransferPublicationPayloadRows {
  import ClickHouseTransferArchiveValues.{canonicalSize, check, checked, refuse}
  import ClickHouseTransferKindSeam.{FrozenRecord, NativeRow, StageView}
  import ClickHouseTransferRegistryBlocks.{syntax, text as utf8Text}
  import GenerationRows.Kind as Lane

  val lanes = Vector(Logical.Passage -> Lane.Passage, Logical.Span -> Lane.Span, Logical.Context -> Lane.Context)
  val kinds = lanes.map(_._1).toSet
  def lane(k: Logical): Lane = lanes.find(_._1 == k).get._2
  def table(k: Logical): StagedTable = Generations.table(lane(k))
  val ValueBytes = 2L * BlockBytes
  private val MessageBytes = 8192
  private val UIntMax = 0xffffffffL
  private def bad(kind: Logical): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))

  def origin(row: Record): UUID = row match {
    case r: Record.Passage => r.origin
    case r: Record.Span => r.origin
    case r: Record.Context => r.origin
    case _ => bad(row.kind)
  }
  private def plain(s: String) = Json.fromString(s)
  private def num(n: Long) = Json.fromLong(n)
  private def id(u: UUID) = plain(u.toString)
  private def get[A: io.circe.Decoder](c: HCursor, name: String, kind: Logical): A = c.get[A](name).getOrElse(bad(kind))
  private def rawValue(v: Value, form: ValueForm, k: Key): Json = v match {
    case Value.Opaque(b) if form == ValueForm.Opaque => Json.arr(plain(utf8Text(b, k)))
    case Value.SemanticJson(j) if form == ValueForm.SemanticJson => Json.arr(j)
    case Value.Blocked(`form`, ref) => Json.arr(num(ref.length), plain(ref.sha256.hex))
    case _ => refuse(k, Refusal.InvalidBytes)
  }
  private def value(json: Json, form: ValueForm, kind: Logical): Value = json.asArray match {
    case Some(Vector(j)) if form == ValueForm.Opaque => Value.Opaque(utf8(j.asString.getOrElse(bad(kind))))
    case Some(Vector(j)) => Value.SemanticJson(j)
    case Some(Vector(n, hash)) => Value.Blocked(form, ValueRef(n.asNumber.flatMap(_.toLong).getOrElse(bad(kind)), Digest.parse(hash.asString.getOrElse(bad(kind)))))
    case _ => bad(kind)
  }
  private def span(p: SpanBytes): Json = Wire.encode(PassageSourceSpan.codecJson, PassageSourceSpan(p.messageId, p.position, p.start, p.end))
  private def span(j: Json, kind: Logical): SpanBytes = {
    val s = checked(Key(kind, Vector.empty), Refusal.InvalidBytes)(Wire.decode(PassageSourceSpan.codecJson, j))
    check(Key(kind, Vector.empty), Wire.encode(PassageSourceSpan.codecJson, s) == j)
    SpanBytes(s.messageId, s.messagePosition, s.start, s.end)
  }
  def stage(row: Record): NativeRow = {
    val k = key(row)
    val common = Vector("origin" -> id(origin(row)))
    val content = row match {
      case r: Record.Passage => Vector("position" -> num(r.position), "id" -> id(r.id), "opening" -> rawValue(r.initialSummary, ValueForm.Opaque, k),
        "payload" -> rawValue(r.payload, ValueForm.SemanticJson, k), "count" -> num(r.spanCount))
      case r: Record.Span => Vector("id" -> id(r.passage), "position" -> num(r.position), "span" -> span(r.bytes))
      case r: Record.Context => Vector("position" -> num(r.position), "span" -> span(r.bytes))
      case _ => bad(row.kind)
    }
    // The control installs and checks both PassageId and PassageAt for kind 43.
    NativeRow(Json.obj((common ++ content)*), Vector.empty)
  }
  def restore(kind: Logical, native: Json): Record = {
    val c = native.hcursor
    def as[A: io.circe.Decoder](name: String): A = get[A](c, name, kind)
    val origin = as[UUID]("origin")
    kind match {
      case Logical.Passage => Record.Passage(origin, as[Int]("position"), as[UUID]("id"), value(as[Json]("opening"), ValueForm.Opaque, kind),
        value(as[Json]("payload"), ValueForm.SemanticJson, kind), as[Long]("count"))
      case Logical.Span => Record.Span(origin, as[UUID]("id"), as[Long]("position"), span(as[Json]("span"), kind))
      case Logical.Context => Record.Context(origin, as[Long]("position"), span(as[Json]("span"), kind))
      case _ => bad(kind)
    }
  }

  private def offsetBounds(k: Key, p: SpanBytes): Unit = {
    check(k, p.messageId.nonEmpty && p.position >= 0 && p.start >= 0 && p.end > p.start)
    check(k, p.messageId.length <= MessageBytes && utf8(p.messageId).size <= MessageBytes, Refusal.Limit)
  }
  def shape(r: Record): Unit = {
    val k = key(r)
    r match {
      case p: Record.Passage =>
        check(k, p.position >= 0 && p.spanCount >= 0 && p.spanCount <= Int.MaxValue)
        size(k, p.initialSummary, ValueForm.Opaque); size(k, p.payload, ValueForm.SemanticJson)
      case s: Record.Span => check(k, s.position >= 0 && s.position < Long.MaxValue); offsetBounds(k, s.bytes)
      case c: Record.Context => check(k, c.position >= 0 && c.position <= UIntMax); offsetBounds(k, c.bytes)
      case _ => bad(r.kind)
    }
  }
  private def size(k: Key, value: Value, form: ValueForm): Long = value match {
    case Value.Opaque(b) if form == ValueForm.Opaque => check(k, b.size <= BlockBytes, Refusal.InvalidBytes); b.size.toLong
    case Value.SemanticJson(j) if form == ValueForm.SemanticJson => canonicalSize(k, j, BlockBytes)
    case Value.Blocked(`form`, ref) => check(k, ref.length > BlockBytes, Refusal.InvalidBytes); check(k, ref.length <= ValueBytes, Refusal.Limit); ref.length
    case _ => refuse(k, Refusal.InvalidBytes)
  }
  def weight(r: Record): Long = values(r).map { (f, v) => size(key(r), v, valueForm(r.kind, f)) }.sum

  private final class Assembly(k: Key, field: ValueField, ref: ValueRef) {
    private val hash = new ByteCheck(ref)
    private val out = new Array[Byte](ref.length.toInt)
    def add(b: Record.ValueBlock): Unit = {
      check(k, b.parent == k && b.field == field && b.offset == hash.offset, Refusal.InvalidBytes)
      checked(k, Refusal.InvalidBytes)(hash.block(b.offset, b.bytes))
      b.bytes.copyToArray(out, b.offset.toInt)
    }
    def result(): String = { checked(k, Refusal.InvalidBytes)(hash.finish()); utf8Text(out.toVector, k) }
  }
  private def offsets(ref: ValueRef) = 0L until ref.length by BlockBytes.toLong
  private def parse(k: Key, raw: String): Json = {
    syntax(raw, k)
    io.circe.parser.parse(raw).getOrElse(refuse(k, Refusal.InvalidBytes))
  }
  private def inlineText(k: Key, v: Value): String = v match {
    case Value.Opaque(b) => utf8Text(b, k)
    case Value.SemanticJson(j) => utf8Text(canonicalJson(j), k)
    case _ => refuse(k, Refusal.InvalidBytes)
  }
  private def fields(r: Record.Passage) = Vector(ValueField.Summary -> r.initialSummary, ValueField.Payload -> r.payload)
  private def description(r: Record.Passage, raw: String): PassageInfo = {
    val k = key(r)
    val json = parse(k, raw)
    val info = checked(k, Refusal.InvalidRecord)(Wire.decode(PassageInfo.codecJson, json))
    check(k, canonicalSize(k, json, ValueBytes) == utf8(raw).size && canonicalJson(json) == utf8(raw), Refusal.InvalidBytes)
    check(k, info.id == r.id && info.ordinal == r.position && info.spanCount == r.spanCount, Refusal.MissingLink)
    check(k, canonicalJson(Wire.encode(PassageInfo.codecJson, info)) == canonicalJson(json), Refusal.InvalidRecord)
    info
  }
  final case class Closed(info: PassageInfo, opening: String)
  def frozen(r: Record.Passage, in: FrozenRecord): IO[Closed] = IO.defer {
    shape(r)
    val k = key(r)
    fields(r).traverse {
      case (f, Value.Blocked(_, ref)) =>
        val a = new Assembly(k, f, ref)
        offsets(ref).iterator.toVector.traverse_(o => in.block(f, o).map(a.add)).map(_ => a.result())
      case (_, v) => IO(inlineText(k, v))
    }.map(strs => Closed(description(r, strs(1)), strs.head))
  }
  private def restoreField(k: Key, f: ValueField, v: Value, in: StageView): String = v match {
    case Value.Blocked(_, ref) =>
      val a = new Assembly(k, f, ref)
      offsets(ref).foreach(o => a.add(in.block(k, f, o)))
      a.result()
    case other => inlineText(k, other)
  }
  def stagedDescription(r: Record.Passage, in: StageView): PassageInfo = {
    shape(r)
    description(r, restoreField(key(r), ValueField.Payload, r.payload, in))
  }
  def staged(r: Record.Passage, in: StageView): Closed =
    Closed(stagedDescription(r, in), restoreField(key(r), ValueField.Summary, r.initialSummary, in))
  def point(row: Record, passageOrdinal: Int): Points.Point = row match {
    case r: Record.Passage => (0, r.position.toLong)
    case r: Record.Span => (passageOrdinal, r.position)
    case r: Record.Context => (0, r.position)
    case _ => bad(row.kind)
  }
  def insertion(row: Record, passageOrdinal: Int, closed: Option[Closed]): StagedRow = row match {
    case r: Record.Passage =>
      val p = closed.getOrElse(refuse(key(r), Refusal.InvalidRecord))
      Generations.closedRow(p.info, p.opening)
    case r: Record.Span => Generations.spanRow(0, passageOrdinal, ProblemPassages.SpanUpdate(r.passage, r.position, sourceSpan(r.bytes)))
    case r: Record.Context => Generations.contextRow(r.position, sourceSpan(r.bytes))
    case _ => bad(row.kind)
  }
  private def sourceSpan(b: SpanBytes) = ProblemPassages.SourceSpan(b.messageId, b.position, b.start, b.end)

  final case class Product(record: Record, at: Points.Point, windows: Map[ValueField, Bytes], description: Option[PassageInfo])
  private def projected(field: ValueField, form: ValueForm, bytes: Bytes, direct: => Value): (Value, Map[ValueField, Bytes]) =
    if (bytes.size <= BlockBytes) (direct, Map.empty) else (Value.Blocked(form, ValueRef(bytes.size.toLong, Digest.hash(bytes))), Map(field -> bytes))
  private def strings(k: Key, row: StagedRow) = row.values.map {
    case StagedValue.Text(s) => s
    case _ => refuse(k, Refusal.InvalidRecord)
  }
  def physicalPoint(k: Key, row: StagedRow): Points.Point =
    if (k.kind == Logical.Span) strings(k, row) match {
      case List(_, passage, pos, _) => (passage.toIntOption.getOrElse(refuse(k, Refusal.InvalidRecord)), pos.toLongOption.getOrElse(refuse(k, Refusal.InvalidRecord)))
      case _ => refuse(k, Refusal.InvalidRecord)
    } else (0, row.ordinal)

  def product(k: Key, origin: UUID, row: StagedRow): Product = {
    val p = physicalPoint(k, row)
    val result = (k.kind, strings(k, row)) match {
      case (Logical.Passage, List(id, raw)) =>
        syntax(raw, k)
        val (info, opening) = checked(k, Refusal.InvalidBytes)(Generations.closedValue(raw))
        val s = opening.getOrElse(refuse(k, Refusal.InvalidRecord))
        val j = Wire.encode(PassageInfo.codecJson, info)
        canonicalSize(k, j, ValueBytes)
        check(k, info.id.toString == id && info.ordinal.toLong == row.ordinal, Refusal.MissingLink)
        val sb = utf8(s)
        check(k, sb.size <= ValueBytes, Refusal.Limit)
        val (summary, sw) = projected(ValueField.Summary, ValueForm.Opaque, sb, Value.Opaque(sb))
        val (payload, pw) = projected(ValueField.Payload, ValueForm.SemanticJson, canonicalJson(j), Value.SemanticJson(j))
        Product(Record.Passage(origin, info.ordinal, info.id, summary, payload, info.spanCount), p, sw ++ pw, Some(info))
      case (Logical.Span, List(id, _, _, raw)) =>
        val b = span(parse(k, raw), k.kind)
        val passage = checked(k, Refusal.InvalidRecord)(UUID.fromString(id))
        check(k, p._1 >= 0 && passage.toString == id)
        Product(Record.Span(origin, passage, p._2, b), p, Map.empty, None)
      case (Logical.Context, List(raw)) => Product(Record.Context(origin, p._2, span(parse(k, raw), k.kind)), p, Map.empty, None)
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    shape(result.record)
    result
  }
}
