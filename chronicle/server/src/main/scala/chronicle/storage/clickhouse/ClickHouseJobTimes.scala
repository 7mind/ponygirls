package chronicle.storage.clickhouse

import io.circe.{Json, JsonObject}
import java.time.Instant

/** Job ends use signed epoch microseconds in memory. Keep the existing body spelling for whole
  * milliseconds, including null: a regular writer neither grows its rows nor changes their hash.
  * Fractional values have a different field name (body) or a unit prefix (queue text). */
private[clickhouse] object ClickHouseJobTimes {
  private val PerMilli = 1000L
  private val PerSecond = 1000000L
  def fromMillis(ms: Long): Long = Math.multiplyExact(ms, PerMilli)
  def instant(us: Long): Instant = Instant.ofEpochSecond(Math.floorDiv(us, PerSecond), Math.floorMod(us, PerSecond) * 1000L)
  def micros(t: Instant): Long = {
    require(t.getNano % 1000 == 0, "instant is not aligned to a microsecond")
    // At the negative endpoint, multiplying the floor second alone would underflow.
    val s = t.getEpochSecond
    val fraction = t.getNano / 1000L
    if (s < 0) Math.addExact(Math.multiplyExact(s + 1, PerSecond), fraction - PerSecond)
    else Math.addExact(Math.multiplyExact(s, PerSecond), fraction)
  }
  def leaseMillis(us: Long): Long = {
    require(us % PerMilli == 0L, "unaligned job lease")
    us / PerMilli
  }
  def field(name: String, value: Option[Long]): (String, Json) = value match {
    case Some(us) if us % PerMilli != 0L => name + "Us" -> Json.fromLong(us)
    case _ => name -> value.fold(Json.Null)(us => Json.fromLong(us / PerMilli))
  }
  def read(kind: Kind, body: JsonObject, name: String): Option[Long] = {
    import Stored.*
    if (body.contains(name + "Us")) {
      if (body.contains(name)) broken(kind)
      Some(body.whole(kind, name + "Us"))
    } else body.maybeWhole(kind, name).map(fromMillis)
  }
  def bodySql(body: String, name: String): String = s"coalesce(JSONExtract($body,'${name}Us','Nullable(Int64)'), JSONExtract($body,'$name','Nullable(Int64)') * 1000)"
}

/** A wait may have come from either a signed millisecond or a signed microsecond field. Their
  * union cannot be represented in Int64 microseconds. Neither an engine stamp nor a transfer
  * microsecond count is implicitly a wait. */
private[clickhouse] final class JobWait private (val microseconds: BigInt) extends Ordered[JobWait] {
  def compare(that: JobWait): Int = microseconds.compare(that.microseconds)
  override def equals(other: Any): Boolean = other match {
    case that: JobWait => microseconds == that.microseconds
    case _ => false
  }
  override def hashCode(): Int = microseconds.hashCode()
  def instant: Instant = JobWait.instant(microseconds)
  private def wholeMillis: Boolean = microseconds % 1000 == 0
  private def native: Long = (if (wholeMillis) microseconds / 1000 else microseconds).bigInteger.longValueExact()
  def field: (String, Json) = (if (wholeMillis) "waitingSince" else "waitingSinceUs") -> Json.fromLong(native)
  def queueText: String = if (wholeMillis) native.toString else "u" + native
}
private[clickhouse] object JobWait {
  def fromMillis(ms: Long): JobWait = new JobWait(BigInt(ms) * 1000)
  def fromMicros(us: Long): JobWait = new JobWait(BigInt(us))
  def instant(us: BigInt): Instant = {
    val (seconds, fraction) = us /% 1000000
    Instant.ofEpochSecond(seconds.bigInteger.longValueExact(), fraction.toLong * 1000)
  }
  def field(value: Option[JobWait]): (String, Json) = value.fold("waitingSince" -> Json.Null)(_.field)
  def read(kind: Kind, body: JsonObject): Option[JobWait] = {
    import Stored.*
    if (body.contains("waitingSinceUs")) {
      if (body.contains("waitingSince")) broken(kind)
      Some(fromMicros(body.whole(kind, "waitingSinceUs")))
    } else body.maybeWhole(kind, "waitingSince").map(fromMillis)
  }
  def queueSql(text: String): String = s"if(startsWith($text,'u'), toInt128(toInt64OrNull(substring($text,2))), toInt128(toInt64OrNull($text)) * 1000)"
  def bodySql(body: String): String = s"coalesce(toInt128(JSONExtract($body,'waitingSinceUs','Nullable(Int64)')), toInt128(JSONExtract($body,'waitingSince','Nullable(Int64)')) * 1000)"
}
