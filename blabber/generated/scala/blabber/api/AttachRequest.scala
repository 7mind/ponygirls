import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class AttachRequest(
    room: String,
    sessionKey: String,
    agent: AgentInfo,
    nick: String,
    about: String,
    accept: Accept,
    topic: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AttachRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = AttachRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AttachRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AttachRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AttachRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AttachRequest.baboonMinReaderVersions
  }
  
  object AttachRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#AttachRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AttachRequest] = AttachRequest_JsonCodec.instance
  }
  
  object AttachRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[AttachRequest, BaboonJsonCodec[AttachRequest]] {
    def encode(ctx: BaboonCodecContext, value: AttachRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "sessionKey" -> Json.fromString(value.sessionKey),
        "agent" -> AgentInfo_JsonCodec.instance.encode(ctx, value.agent),
        "nick" -> Json.fromString(value.nick),
        "about" -> Json.fromString(value.about),
        "accept" -> Accept_JsonCodec.instance.encode(ctx, value.accept),
        "topic" -> value.topic.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AttachRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            sessionKey <- getField(jsonObject, "sessionKey").flatMap(v => decodeString(v.hcursor))
            agent <- getField(jsonObject, "agent").flatMap(v => AgentInfo_JsonCodec.circeDecoder(v.hcursor))
            nick <- getField(jsonObject, "nick").flatMap(v => decodeString(v.hcursor))
            about <- getField(jsonObject, "about").flatMap(v => decodeString(v.hcursor))
            accept <- getField(jsonObject, "accept").flatMap(v => Accept_JsonCodec.circeDecoder(v.hcursor))
            topic <- getField(jsonObject, "topic").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield AttachRequest(room,sessionKey,agent,nick,about,accept,topic)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AttachRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AttachRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AttachRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AttachRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AttachRequest]] = Lazy(AttachRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AttachRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AttachRequest] = LazyInstance.value
  }
}