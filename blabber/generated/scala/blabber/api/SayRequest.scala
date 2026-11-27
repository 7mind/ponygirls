import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class SayRequest(
    room: String,
    to: List[String],
    body: String,
    replyTo: Option[Int],
    requestId: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SayRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SayRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SayRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SayRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SayRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SayRequest.baboonMinReaderVersions
  }
  
  object SayRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#SayRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SayRequest] = SayRequest_JsonCodec.instance
  }
  
  object SayRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SayRequest, BaboonJsonCodec[SayRequest]] {
    def encode(ctx: BaboonCodecContext, value: SayRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "to" -> Json.fromValues(value.to.map(e => Json.fromString(e))),
        "body" -> Json.fromString(value.body),
        "replyTo" -> value.replyTo.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "requestId" -> Json.fromString(value.requestId)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SayRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            to <- getField(jsonObject, "to").flatMap(v => decodeList(decodeString)(v.hcursor))
            body <- getField(jsonObject, "body").flatMap(v => decodeString(v.hcursor))
            replyTo <- getField(jsonObject, "replyTo").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeString(v.hcursor))
          } yield SayRequest(room,to,body,replyTo,requestId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SayRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SayRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SayRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SayRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SayRequest]] = Lazy(SayRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SayRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SayRequest] = LazyInstance.value
  }
}