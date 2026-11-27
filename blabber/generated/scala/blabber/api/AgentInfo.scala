import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class AgentInfo(
    username: String,
    hostname: String,
    harness: String,
    sessionId: String,
    model: String,
    effort: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AgentInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = AgentInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AgentInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AgentInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AgentInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AgentInfo.baboonMinReaderVersions
  }
  
  object AgentInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#AgentInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AgentInfo] = AgentInfo_JsonCodec.instance
  }
  
  object AgentInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[AgentInfo, BaboonJsonCodec[AgentInfo]] {
    def encode(ctx: BaboonCodecContext, value: AgentInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "username" -> Json.fromString(value.username),
        "hostname" -> Json.fromString(value.hostname),
        "harness" -> Json.fromString(value.harness),
        "sessionId" -> Json.fromString(value.sessionId),
        "model" -> Json.fromString(value.model),
        "effort" -> Json.fromString(value.effort)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AgentInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            username <- getField(jsonObject, "username").flatMap(v => decodeString(v.hcursor))
            hostname <- getField(jsonObject, "hostname").flatMap(v => decodeString(v.hcursor))
            harness <- getField(jsonObject, "harness").flatMap(v => decodeString(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeString(v.hcursor))
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            effort <- getField(jsonObject, "effort").flatMap(v => decodeString(v.hcursor))
          } yield AgentInfo(username,hostname,harness,sessionId,model,effort)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AgentInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AgentInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AgentInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AgentInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AgentInfo]] = Lazy(AgentInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AgentInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AgentInfo] = LazyInstance.value
  }
}