import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class Limits(
    bodyBytes: Int,
    recipients: Int,
    postsPerMinute: Int,
    duplicateWindowMs: Int,
    participantsPerRoom: Int,
    aboutChars: Int,
    topicChars: Int,
    pullLimit: Int,
    pullWaitMs: Int,
    historyLimit: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Limits.baboonDomainVersion
    override def baboonDomainIdentifier: String = Limits.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Limits.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Limits.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Limits.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Limits.baboonMinReaderVersions
  }
  
  object Limits {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#Limits"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Limits] = Limits_JsonCodec.instance
  }
  
  object Limits_JsonCodec extends BaboonJsonCodec.BaseGenerated[Limits, BaboonJsonCodec[Limits]] {
    def encode(ctx: BaboonCodecContext, value: Limits): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "bodyBytes" -> Json.fromInt(value.bodyBytes),
        "recipients" -> Json.fromInt(value.recipients),
        "postsPerMinute" -> Json.fromInt(value.postsPerMinute),
        "duplicateWindowMs" -> Json.fromInt(value.duplicateWindowMs),
        "participantsPerRoom" -> Json.fromInt(value.participantsPerRoom),
        "aboutChars" -> Json.fromInt(value.aboutChars),
        "topicChars" -> Json.fromInt(value.topicChars),
        "pullLimit" -> Json.fromInt(value.pullLimit),
        "pullWaitMs" -> Json.fromInt(value.pullWaitMs),
        "historyLimit" -> Json.fromInt(value.historyLimit)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Limits] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            bodyBytes <- getField(jsonObject, "bodyBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            recipients <- getField(jsonObject, "recipients").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            postsPerMinute <- getField(jsonObject, "postsPerMinute").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            duplicateWindowMs <- getField(jsonObject, "duplicateWindowMs").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            participantsPerRoom <- getField(jsonObject, "participantsPerRoom").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            aboutChars <- getField(jsonObject, "aboutChars").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            topicChars <- getField(jsonObject, "topicChars").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            pullLimit <- getField(jsonObject, "pullLimit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            pullWaitMs <- getField(jsonObject, "pullWaitMs").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            historyLimit <- getField(jsonObject, "historyLimit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield Limits(bodyBytes,recipients,postsPerMinute,duplicateWindowMs,participantsPerRoom,aboutChars,topicChars,pullLimit,pullWaitMs,historyLimit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Limits: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Limits.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Limits.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Limits.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Limits]] = Lazy(Limits_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Limits]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Limits] = LazyInstance.value
  }
}