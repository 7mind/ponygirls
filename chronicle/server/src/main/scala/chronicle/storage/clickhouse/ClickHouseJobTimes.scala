package chronicle.storage.clickhouse

import io.circe.{Json, JsonObject}
import java.time.Instant

/** Jobs use signed epoch microseconds in memory. Keep the existing body/queue spelling for whole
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
  def waitText(value: Option[Long]): String = value.fold("")(us => if (us % PerMilli == 0) (us / PerMilli).toString else "u" + us)
  def waitSql(text: String): String = s"if(startsWith($text,'u'), toInt64OrNull(substring($text,2)), toInt64OrNull($text) * 1000)"
  def bodySql(body: String, name: String): String = s"coalesce(JSONExtract($body,'${name}Us','Nullable(Int64)'), JSONExtract($body,'$name','Nullable(Int64)') * 1000)"
}
