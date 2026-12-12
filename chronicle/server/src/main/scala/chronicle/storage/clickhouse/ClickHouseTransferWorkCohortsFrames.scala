package chronicle.storage.clickhouse

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.time.Instant
import java.util.UUID

private[clickhouse] object ClickHouseTransferWorkCohortsFrames {
  import ClickHouseTransferKindSeam.{NativeIdentity, NativeRow}

  def refuse(k: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  def requireAt(k: Key, valid: Boolean, code: Refusal): Unit = if (!valid) refuse(k, code)
  def requestKey(owner: String, request: UUID): Key = Key(Logical.CohortRequest, Vector(Part.Text(owner), Part.Id(request)))
  def memberKey(ref: MemberRef): Key = Key(Logical.CohortMember, Vector(Part.Text(ref.owner), Part.Id(ref.request), Part.Id(ref.source)))
  def requireText(k: Key, value: String): Unit = {
    requireAt(k, Keys.fits(value), Refusal.Limit)
    requireAt(k, value.nonEmpty && !value.contains('\u0000') && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(value), Refusal.InvalidRecord)
  }
  def inlineResult(k: Key, value: Value): Json = value match {
    case Value.SemanticJson(json) => json
    // A six-scalar result with a product profile key that fits cannot require a value window.
    case _: Value.Blocked => refuse(k, Refusal.Limit)
    case _ => refuse(k, Refusal.InvalidRecord)
  }

  def stage(row: Record): NativeRow = {
    val k = key(row)
    def text(s: String) = Json.fromString(s)
    def id(u: UUID) = text(u.toString)
    def opt(u: Option[UUID]) = u.fold(Json.Null)(id)
    def claim(kind: Kind, key: String) = NativeIdentity(kind.name, key)
    row match {
      case r: Record.CohortRequest =>
        requireText(k, r.owner)
        val json = inlineResult(k, r.result)
        val native = Json.arr(text(r.owner), id(r.request), text(r.targetProfile), text(r.selectionHash), json,
          Json.fromLong(r.createdAt.getEpochSecond), Json.fromInt(r.createdAt.getNano))
        val kind = CohortRequestRow.kind
        NativeRow(native, Vector(claim(kind, kind.key(r.owner, r.request))))
      case r: Record.CohortMember =>
        requireText(k, r.owner)
        val ref = MemberRef(r.owner, r.request, r.session)
        val native = Json.arr(text(r.owner), id(r.request), id(r.session), Json.fromInt(r.revision), id(r.run.job), id(r.run.run),
          Json.fromLong(r.targetEpoch), opt(r.previous), opt(r.completed), opt(r.retirement))
        // Claim the immutable run identity even for a historical member. This is not a live run posting.
        val run = RunMemberLinkRow.kind
        NativeRow(native, Vector(claim(CohortMemberRow.kind, CohortMemberRow.key(ref)), claim(run, run.key(r.owner, r.run.job, r.run.run))))
      case _ => refuse(k, Refusal.InvalidRecord)
    }
  }

  def restore(kind: Logical, native: Json): Record = {
    def bad(): Nothing = throw TransferFailure(Refusal.InvalidBytes, Some(kind))
    def text(j: Json): String = j.asString.getOrElse(bad())
    def whole(j: Json): Long = j.asNumber.flatMap(_.toLong).getOrElse(bad())
    def int(j: Json): Int = j.asNumber.flatMap(_.toInt).getOrElse(bad())
    def id(j: Json): UUID = scala.util.Try(UUID.fromString(text(j))).toOption.filter(_.toString == text(j)).getOrElse(bad())
    def opt(j: Json): Option[UUID] = Option.unless(j.isNull)(id(j))
    (kind, native.asArray) match {
      case (Logical.CohortRequest, Some(Vector(o, q, p, hash, result, sec, nanos))) =>
        val fraction = int(nanos)
        if (fraction < 0 || fraction >= java.time.Duration.ofSeconds(1).toNanos) bad()
        val at = scala.util.Try(Instant.ofEpochSecond(whole(sec), fraction.toLong)).getOrElse(bad())
        Record.CohortRequest(text(o), id(q), text(p), text(hash), Value.SemanticJson(result), at)
      case (Logical.CohortMember, Some(Vector(o, q, src, rev, job, run, epoch, prev, done, retired))) =>
        Record.CohortMember(text(o), id(q), id(src), int(rev), Run(id(job), id(run)), whole(epoch), opt(prev), opt(done), opt(retired))
      case _ => bad()
    }
  }
}
