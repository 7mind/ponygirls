package chronicle.storage.clickhouse

import chronicle.EmbeddingSpaceChange
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import ponygirls.clickhouse.{Columns, Row}
import ponygirls.storage.StorageFailure

private[clickhouse] object ClickHouseTransferSpaceChangesRows {
  import ClickHouseTransferKindSeam.{NativeIdentity, NativeRow}

  val logical = Logical.SpaceChange
  val native = SpaceChangeRow.kind
  val keyBytes = native.key(Long.MaxValue).length
  private val NanosPerMicro = 1000

  def changeKey(id: Long): Key = Key(logical, Vector(Part.Num(id)))
  def refuse(code: Refusal, focus: Key): Nothing = throw TransferFailure(code, Some(logical), Some(rangeOf(focus)))
  def requireAt(ok: Boolean, code: Refusal, focus: Key): Unit = if (!ok) refuse(code, focus)
  def invalid(code: Refusal): Nothing = throw TransferFailure(code, Some(logical))
  def idOf(held: String): Long = {
    val id = held.toLongOption.getOrElse(invalid(Refusal.InvalidRecord))
    requireAt(id > 0L && native.key(id) == held, Refusal.InvalidRecord, changeKey(id))
    id
  }
  def checked[A](focus: Key)(work: => A): A =
    try work catch { case _: StorageFailure => refuse(Refusal.InvalidRecord, focus) }

  def change(r: Record): Record.SpaceChange = r match {
    case c: Record.SpaceChange => c
    case _ => invalid(Refusal.InvalidRecord)
  }
  def read(held: Row): Record.SpaceChange = {
    val id = idOf(held.key)
    val focus = changeKey(id)
    val value = checked(focus)(SpaceChangeRow.value(held))
    val (_, c) = value
    requireAt(SpaceChangeRow.row(value) == held && c.at.getNano % NanosPerMicro == 0, Refusal.InvalidRecord, focus)
    requireAt(id < Long.MaxValue, Refusal.Limit, focus)
    Record.SpaceChange(id, c.at, c.profile, c.space, c.earlierProfiles, c.owners, c.jobsEnded, c.jobsQueued,
      c.failuresCarried, c.runsContinued, c.chainsDropped)
  }
  def product(r: Record.SpaceChange): Row = {
    val focus = key(r)
    requireAt(r.id > 0L, Refusal.InvalidRecord, focus)
    val row = SpaceChangeRow.row(r.id -> EmbeddingSpaceChange.Record(r.changedAt, r.profile, r.space, r.earlierProfiles,
      r.owners, r.jobsEnded, r.jobsQueued, r.failuresCarried, r.runsContinued, r.chainsDropped))
    requireAt(read(row) == r, Refusal.InvalidRecord, focus)
    row
  }

  // Scratch is a reversible frame over the actual product row, not another history representation.
  def stage(row: Record): NativeRow = {
    val held = product(change(row))
    NativeRow(Json.arr(Json.fromString(held.key), Json.fromString(held.body)), Vector(NativeIdentity(held.kind, held.key)))
  }
  def restore(kind: Logical, value: Json): Record = (kind, value.asArray) match {
    case (`logical`, Some(Vector(key, body))) => read(Row(native.name,
      key.asString.getOrElse(invalid(Refusal.InvalidBytes)), body.asString.getOrElse(invalid(Refusal.InvalidBytes)), Columns.empty))
    case _ => invalid(Refusal.InvalidBytes)
  }
}
