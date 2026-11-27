import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class PullRequest(
    room: String,
    sessionKey: String,
    after: Int,
    limit: Int,
    waitMs: Int,
    activity: Activity
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PullRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = PullRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PullRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PullRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PullRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PullRequest.baboonMinReaderVersions
  }
  
  object PullRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#PullRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PullRequest] = PullRequest_JsonCodec.instance
  }
  
  object PullRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[PullRequest, BaboonJsonCodec[PullRequest]] {
    def encode(ctx: BaboonCodecContext, value: PullRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "sessionKey" -> Json.fromString(value.sessionKey),
        "after" -> Json.fromInt(value.after),
        "limit" -> Json.fromInt(value.limit),
        "waitMs" -> Json.fromInt(value.waitMs),
        "activity" -> Activity_JsonCodec.instance.encode(ctx, value.activity)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PullRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            sessionKey <- getField(jsonObject, "sessionKey").flatMap(v => decodeString(v.hcursor))
            after <- getField(jsonObject, "after").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            waitMs <- getField(jsonObject, "waitMs").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            activity <- getField(jsonObject, "activity").flatMap(v => Activity_JsonCodec.circeDecoder(v.hcursor))
          } yield PullRequest(room,sessionKey,after,limit,waitMs,activity)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PullRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PullRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PullRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PullRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PullRequest]] = Lazy(PullRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PullRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PullRequest] = LazyInstance.value
  }
}