import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class PostRequest(
    room: String,
    sessionKey: String,
    to: List[String],
    body: String,
    replyTo: Option[Int],
    requestId: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PostRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = PostRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PostRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PostRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PostRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PostRequest.baboonMinReaderVersions
  }
  
  object PostRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#PostRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PostRequest] = PostRequest_JsonCodec.instance
  }
  
  object PostRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[PostRequest, BaboonJsonCodec[PostRequest]] {
    def encode(ctx: BaboonCodecContext, value: PostRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "sessionKey" -> Json.fromString(value.sessionKey),
        "to" -> Json.fromValues(value.to.map(e => Json.fromString(e))),
        "body" -> Json.fromString(value.body),
        "replyTo" -> value.replyTo.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "requestId" -> Json.fromString(value.requestId)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PostRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            sessionKey <- getField(jsonObject, "sessionKey").flatMap(v => decodeString(v.hcursor))
            to <- getField(jsonObject, "to").flatMap(v => decodeList(decodeString)(v.hcursor))
            body <- getField(jsonObject, "body").flatMap(v => decodeString(v.hcursor))
            replyTo <- getField(jsonObject, "replyTo").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeString(v.hcursor))
          } yield PostRequest(room,sessionKey,to,body,replyTo,requestId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PostRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PostRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PostRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PostRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PostRequest]] = Lazy(PostRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PostRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PostRequest] = LazyInstance.value
  }
}