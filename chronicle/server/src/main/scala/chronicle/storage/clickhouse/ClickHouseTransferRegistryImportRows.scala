package chronicle.storage.clickhouse

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.time.Instant
import java.time.temporal.ChronoUnit.MICROS

private[clickhouse] object ClickHouseTransferRegistryImportRows {
  import ClickHouseTransferKindSeam.NativeRow
  import ClickHouseTransferRegistry.{address, adoption}

  private def text(s: String) = Json.fromString(s)
  private def value(v: Value, k: Key): Json = v match {
    case Value.SemanticJson(json) => Json.arr(json)
    case Value.Blocked(ValueForm.SemanticJson, ref) => Json.arr(Json.fromLong(ref.length), text(ref.sha256.hex))
    case _ => throw TransferFailure(Refusal.InvalidBytes, Some(k.kind), Some(rangeOf(k)))
  }
  def stage(row: Record): NativeRow = {
    val k = key(row)
    val frame = row match {
      case r: Record.Adoption =>
        val input = adoption(r)
        Json.arr(text(r.namespace), Json.fromLong(r.position), text(r.id), text(input.manifest.json.noSpaces),
          Json.fromBoolean(r.reported), Json.fromLong(MICROS.between(Instant.EPOCH, input.at)))
      case r: Record.Space => Json.arr(text(r.id), Json.fromInt(r.width), value(r.descriptor, k))
      case r: Record.Profile => Json.arr(text(r.id), text(r.space), text(r.policy), value(r.descriptor, k))
      case r: Record.OwnerTarget => Json.arr(text(r.owner), text(r.profile), Json.fromLong(r.epoch))
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(row.kind), Some(rangeOf(k)))
    }
    NativeRow(frame, Vector(address(k)))
  }
  def restore(kind: Logical, native: Json): Record = {
    def bad(): Nothing = throw TransferFailure(Refusal.InvalidBytes, Some(kind))
    def text(j: Json): String = j.asString.getOrElse(bad())
    def whole(j: Json): Long = j.asNumber.flatMap(_.toLong).getOrElse(bad())
    def value(j: Json): Value = j.asArray match {
      case Some(Vector(json)) => Value.SemanticJson(json)
      case Some(Vector(length, hash)) => Value.Blocked(ValueForm.SemanticJson, ValueRef(whole(length), Digest.parse(text(hash))))
      case _ => bad()
    }
    (kind, native.asArray) match {
      case (Logical.Adoption, Some(Vector(ns, place, id, document, reported, at))) =>
        Record.Adoption(text(ns), whole(place), text(id), Value.Opaque(utf8(text(document))), reported.asBoolean.getOrElse(bad()),
          Instant.EPOCH.plus(whole(at), MICROS))
      case (Logical.Space, Some(Vector(id, width, desc))) =>
        Record.Space(text(id), width.asNumber.flatMap(_.toInt).getOrElse(bad()), value(desc))
      case (Logical.Profile, Some(Vector(id, space, policy, desc))) => Record.Profile(text(id), text(space), text(policy), value(desc))
      case (Logical.OwnerTarget, Some(Vector(owner, profile, epoch))) => Record.OwnerTarget(text(owner), text(profile), whole(epoch))
      case _ => bad()
    }
  }
}
