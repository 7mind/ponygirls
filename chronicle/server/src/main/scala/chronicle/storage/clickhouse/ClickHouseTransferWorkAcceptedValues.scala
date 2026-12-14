package chronicle.storage.clickhouse

import cats.effect.{IO, Sync, SyncIO}
import cats.syntax.all.*
import chronicle.IndexCheckpoints
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import ponygirls.clickhouse.{StagedRow, StagedValue}

private[clickhouse] object ClickHouseTransferWorkAcceptedValues {
  import ClickHouseTransferWorkAcceptedRows.{demand, refuse}
  import ClickHouseTransferRegistryBlocks as JsonBudget
  import ClickHouseTransferKindSeam.ProductInsert

  val MaxBytes = BlockBytes + BlockBytes / 2
  // One extra row for a cut straddling a surrogate pair.
  val MaxRows = (MaxBytes + Work.ValueRowChars - 1) / Work.ValueRowChars + 1

  def materialize[F[_]: Sync](r: Record, limit: Long, read: (ValueField, Long) => F[Record.ValueBlock]): F[String] = Sync[F].defer {
    val k = key(r)
    def within(n: Long): Unit = demand(n > 0 && n <= MaxBytes && n <= limit, Refusal.Limit, k)
    values(r) match {
      case Vector((_, Value.Opaque(raw))) => within(raw.size); Sync[F].pure(JsonBudget.text(raw, k))
      case Vector((_, Value.SemanticJson(json))) =>
        val raw = new JsonBudget.Materialization(limit.min(MaxBytes)).canonical(json, k).getOrElse(refuse(Refusal.Limit, k))
        within(raw.size); Sync[F].pure(JsonBudget.text(raw, k))
      case Vector((field, Value.Blocked(form, ref))) =>
        demand(form == valueForm(k.kind, field), Refusal.InvalidBytes, k)
        within(ref.length)
        val hash = new ByteCheck(ref)
        val buffer = new Array[Byte](ref.length.toInt)
        def step: F[String] = Sync[F].defer {
          val at = hash.offset
          if (at == ref.length) {
            hash.finish()
            Sync[F].pure(JsonBudget.text(buffer.toVector, k))
          } else read(field, at).flatMap { b =>
            demand(b.parent == k && b.field == field && b.offset == at, Refusal.InvalidBytes, k)
            hash.block(at, b.bytes)
            b.bytes.copyToArray(buffer, at.toInt)
            step
          }
        }
        step
      case _ => Sync[F].raiseError(TransferFailure(Refusal.InvalidBytes, Some(k.kind), Some(rangeOf(k))))
    }
  }
  def frozen(r: Record, source: ClickHouseTransferKindSeam.FrozenRecord, limit: Long): IO[String] =
    materialize[IO](r, limit, source.block)
  def staged(r: Record, view: ClickHouseTransferKindSeam.StageView): String =
    materialize[SyncIO](r, view.bounds.bytes, (f, n) => SyncIO(view.block(key(r), f, n))).unsafeRunSync()

  def verify(r: Record, text: String, requireCanonical: Boolean = true): Unit = {
    val k = key(r)
    JsonBudget.syntax(text, k)
    r match {
      case c: Record.Checkpoint =>
        try Checkpoints.verified(ClickHouseTransferWorkAcceptedRows.owned(c, "", 0), text)
        catch { case _: chronicle.DomainError => refuse(Refusal.InvalidBytes, k) }
      case p: Record.Partial =>
        val json = io.circe.parser.parse(text).getOrElse(refuse(Refusal.InvalidBytes, k))
        demand(IndexCheckpoints.hash(json) == p.keptHash && (!requireCanonical || JsonBudget.canonical(json, k) == utf8(text)), Refusal.InvalidBytes, k)
      case _ => refuse(Refusal.InvalidRecord, k)
    }
  }
  def emit(k: Key, text: String): (Value, Bytes) = {
    val raw = utf8(text)
    demand(raw.size <= MaxBytes && raw.nonEmpty, Refusal.Limit, k)
    if (k.kind == Logical.Checkpoint) {
      val v = if (raw.size <= BlockBytes) Value.Opaque(raw) else Value.Blocked(ValueForm.Opaque, ValueRef(raw.size.toLong, Digest.hash(raw)))
      v -> raw
    } else {
      JsonBudget.syntax(text, k)
      val json = io.circe.parser.parse(text).getOrElse(refuse(Refusal.InvalidBytes, k))
      val bytes = JsonBudget.canonical(json, k)
      (JsonBudget.value(json, bytes), bytes)
    }
  }
  def insert(text: String, job: ClickHouseTransferWorkAcceptedRows.Holder): ProductInsert =
    ProductInsert(ChronicleTables.Values, job.owner, job.source.toString,
      Work.cut(text).zipWithIndex.map((piece, i) => StagedRow(i.toLong, List(StagedValue.Text(piece)))))
}
