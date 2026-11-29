import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class DetachRequest(
    room: String,
    sessionKey: Option[String],
    handle: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = DetachRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = DetachRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = DetachRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = DetachRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = DetachRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = DetachRequest.baboonMinReaderVersions
  }
  
  object DetachRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#DetachRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[DetachRequest] = DetachRequest_JsonCodec.instance
  }
  
  object DetachRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[DetachRequest, BaboonJsonCodec[DetachRequest]] {
    def encode(ctx: BaboonCodecContext, value: DetachRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "sessionKey" -> value.sessionKey.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "handle" -> value.handle.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DetachRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            sessionKey <- getField(jsonObject, "sessionKey").flatMap(v => decodeOption(decodeString)(v.hcursor))
            handle <- getField(jsonObject, "handle").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield DetachRequest(room,sessionKey,handle)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to DetachRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = DetachRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DetachRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DetachRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DetachRequest]] = Lazy(DetachRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DetachRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DetachRequest] = LazyInstance.value
  }
}