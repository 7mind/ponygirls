import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class JoinRequest(
    room: String,
    about: String,
    topic: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = JoinRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = JoinRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = JoinRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = JoinRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = JoinRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = JoinRequest.baboonMinReaderVersions
  }
  
  object JoinRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#JoinRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[JoinRequest] = JoinRequest_JsonCodec.instance
  }
  
  object JoinRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[JoinRequest, BaboonJsonCodec[JoinRequest]] {
    def encode(ctx: BaboonCodecContext, value: JoinRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "about" -> Json.fromString(value.about),
        "topic" -> value.topic.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, JoinRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            about <- getField(jsonObject, "about").flatMap(v => decodeString(v.hcursor))
            topic <- getField(jsonObject, "topic").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield JoinRequest(room,about,topic)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to JoinRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = JoinRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JoinRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JoinRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[JoinRequest]] = Lazy(JoinRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[JoinRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[JoinRequest] = LazyInstance.value
  }
}