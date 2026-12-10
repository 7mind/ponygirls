package chronicle

import io.circe.{Decoder,DecodingFailure,HCursor}
import ponygirls.storage.Store

private[chronicle] object StorageSelection {
  private val invalid = s"storage must be one of: ${Store.words.keys.toList.sorted.mkString(", ")}"
  private val clickhouse = "storage clickhouse is not built for serving: accounts and owner mutations (including bulk retry, rebuild and profile switch); part uploads and raw files; the archive index, embedding progress and session vector widths; ended-run embedding-part retirement, second-space rules and stored vector forms; checkpoint reuse precedence, rebuild retirement and cleanup of staged or obsolete rows; bounded Activity and hints and a scalable Find index; serving wiring"
  private val mongo = "storage mongodb is not built for serving: the archive index and embedding progress; ended-run embedding-part retirement, second-space rules and stored vector forms; bounded Activity and hints; serving wiring"

  val namedFailures: Set[String] = Set(invalid,clickhouse,mongo)

  def read(cursor: HCursor): Decoder.Result[Store.AxisChoiceDef] = {
    val key=cursor.downField("storage")
    def refuse(message: String): Decoder.Result[Store.AxisChoiceDef] = Left(DecodingFailure(message,key.history))
    key.focus match {
      case None => Right(Store.Postgres)
      case Some(value) => value.asString.flatMap(Store.choice) match {
        case Some(Store.Postgres) => Right(Store.Postgres)
        case Some(Store.Memory) => Right(Store.Memory)
        case Some(Store.ClickHouse) => refuse(clickhouse)
        case Some(Store.Mongo) => refuse(mongo)
        case _ => refuse(invalid)
      }
    }
  }
}
