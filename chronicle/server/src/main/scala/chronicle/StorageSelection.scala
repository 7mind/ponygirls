package chronicle

import io.circe.{Decoder,DecodingFailure,HCursor}
import ponygirls.storage.Store

private[chronicle] object StorageSelection {
  private[chronicle] val invalid = s"storage must be one of: ${Store.words.keys.toList.sorted.mkString(", ")}"

  /** The selector's named failures: an invalid value's, and the refusal of each native store that its release leaf does
    * not admit ([[NativeRelease]]). */
  val namedFailures: Set[String] = NativeRelease.refusals + invalid

  def read(cursor: HCursor): Decoder.Result[Store.AxisChoiceDef] = {
    val key=cursor.downField("storage")
    def refuse(message: String): Decoder.Result[Store.AxisChoiceDef] = Left(DecodingFailure(message,key.history))
    key.focus match {
      case None => Right(Store.Postgres)
      case Some(value) => value.asString.flatMap(Store.choice) match {
        case Some(Store.Postgres) => Right(Store.Postgres)
        case Some(Store.Memory) => Right(Store.Memory)
        // A native choice is its release leaf's decision.
        case Some(choice) => NativeRelease.of(choice).fold(refuse(invalid))(_.selection match {
          case NativeRelease.Selection.Refused(reason) => refuse(reason)
          case _: NativeRelease.Selection.Admitted => Right(choice)
        })
        case _ => refuse(invalid)
      }
    }
  }
}
