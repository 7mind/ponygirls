package chronicle.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.obligations
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, StandardCharsets}
import ponygirls.mongodb.MongoFailure

private[mongodb] object MongoTransferPublicationImportValues {
  import MongoTransferKindSeam.{FrozenRecord, StageView}

  def fail(row: Record, code: Refusal): Nothing = throw TransferFailure(code, Some(row.kind), Some(rangeOf(key(row))))
  def need(ok: Boolean, row: Record, code: Refusal): Unit = if (!ok) fail(row, code)
  def located(row: Record): PartialFunction[Throwable, Throwable] = {
    case f: TransferFailure if f.range.isEmpty => f.copy(kind = f.kind.orElse(Some(row.kind)), range = Some(rangeOf(key(row))))
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => TransferFailure(Refusal.InvalidRecord, Some(row.kind), Some(rangeOf(key(row))))
    case _: CharacterCodingException => TransferFailure(Refusal.InvalidBytes, Some(row.kind), Some(rangeOf(key(row))))
  }
  def checked[A](row: Record)(read: => A): A = try read catch { case e if located(row).isDefinedAt(e) => throw located(row)(e) }
  val Shape = Digest.hash(Vector.empty)

  final class Resolved(fields: Map[ValueField, String]) {
    def apply(field: ValueField): String = fields(field)
    def get(field: ValueField): Option[String] = fields.get(field)
  }

  private def admitted(row: Record, bounds: Bounds) = {
    val blocks = obligations(Shape, row)
    val size = blocks.iterator.map(o => BigInt(o.ref.length)).sum
    val count = blocks.iterator.map(o => (o.ref.length - 1) / BlockBytes + 1).map(BigInt(_)).sum
    need(size <= bounds.bytes && count < bounds.records, row, Refusal.Limit)
    blocks
  }
  private def materialized(row: Record, field: ValueField, ref: ValueRef, form: ValueForm, blocks: Iterator[Record.ValueBlock]): String = {
    val hash = new ByteCheck(ref)
    val out = new Array[Byte](ref.length.toInt)
    blocks.foreach { b =>
      need(b.parent == key(row) && b.field == field && b.offset == hash.offset, row, Refusal.InvalidBytes)
      hash.block(b.offset, b.bytes)
      b.bytes.copyToArray(out, b.offset.toInt)
    }
    hash.finish()
    val text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out)).toString
    if (form == ValueForm.SemanticJson) {
      val parsed = json(row, text)
      need(canonicalJson(parsed).iterator.sameElements(out.iterator), row, Refusal.InvalidBytes)
    }
    text
  }
  private def inlineValues(row: Record): Map[ValueField, String] = values(row).flatMap {
    case (field, Value.SemanticJson(parsed)) =>
      val normal = canonicalJson(parsed)
      need(normal.size <= BlockBytes, row, Refusal.InvalidBytes)
      Some(field -> parsed.noSpaces)
    case (field, Value.Opaque(raw)) =>
      need(raw.size <= BlockBytes, row, Refusal.InvalidBytes)
      Some(field -> StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw.toArray)).toString)
    case _ => None
  }.toMap
  def frozen(row: Record, source: FrozenRecord, bounds: Bounds): IO[Resolved] = IO.defer {
    val direct = inlineValues(row)
    admitted(row, bounds).traverse { o =>
      (0L until o.ref.length by BlockBytes.toLong).toVector.traverse(source.block(o.field, _)).map { blocks =>
        o.field -> materialized(row, o.field, o.ref, o.form, blocks.iterator)
      }
    }.map(blocked => new Resolved(direct ++ blocked))
  }
  def staged(row: Record, view: StageView): Resolved = {
    val blocked = admitted(row, view.bounds).iterator.map { o =>
      val offsets = 0L until o.ref.length by BlockBytes.toLong
      o.field -> materialized(row, o.field, o.ref, o.form, offsets.iterator.map(at => view.block(key(row), o.field, at)))
    }
    new Resolved(inlineValues(row) ++ blocked)
  }
  def hasBlocks(row: Record): Boolean = values(row).exists(_._2.isInstanceOf[Value.Blocked])
  def json(row: Record, text: String): Json = {
    chronicle.PostgresTransferFrozenBudget.preflight(row.kind, text, window = false)
    io.circe.parser.parse(text).getOrElse(fail(row, Refusal.InvalidBytes))
  }
}
