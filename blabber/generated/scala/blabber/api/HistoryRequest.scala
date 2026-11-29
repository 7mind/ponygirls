import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class HistoryRequest(
    room: String,
    before: Option[Int],
    after: Option[Int],
    limit: Int,
    othersDirect: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = HistoryRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = HistoryRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = HistoryRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = HistoryRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = HistoryRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = HistoryRequest.baboonMinReaderVersions
  }
  
  object HistoryRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#HistoryRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[HistoryRequest] = HistoryRequest_JsonCodec.instance
  }
  
  object HistoryRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[HistoryRequest, BaboonJsonCodec[HistoryRequest]] {
    def encode(ctx: BaboonCodecContext, value: HistoryRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "before" -> value.before.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "after" -> value.after.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "limit" -> Json.fromInt(value.limit),
        "othersDirect" -> Json.fromBoolean(value.othersDirect)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, HistoryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            before <- getField(jsonObject, "before").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            after <- getField(jsonObject, "after").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            othersDirect <- getField(jsonObject, "othersDirect").flatMap(v => decodeBoolean(v.hcursor))
          } yield HistoryRequest(room,before,after,limit,othersDirect)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to HistoryRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = HistoryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[HistoryRequest]] = Lazy(HistoryRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[HistoryRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[HistoryRequest] = LazyInstance.value
  }
}