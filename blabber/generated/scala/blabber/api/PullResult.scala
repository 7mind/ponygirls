import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class PullResult(
    messages: List[Message],
    omitted: Int,
    next: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PullResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = PullResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PullResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PullResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PullResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PullResult.baboonMinReaderVersions
  }
  
  object PullResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#PullResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PullResult] = PullResult_JsonCodec.instance
  }
  
  object PullResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[PullResult, BaboonJsonCodec[PullResult]] {
    def encode(ctx: BaboonCodecContext, value: PullResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "messages" -> Json.fromValues(value.messages.map(e => Message_JsonCodec.instance.encode(ctx, e))),
        "omitted" -> Json.fromInt(value.omitted),
        "next" -> Json.fromInt(value.next)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PullResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            messages <- getField(jsonObject, "messages").flatMap(v => decodeList(Message_JsonCodec.circeDecoder)(v.hcursor))
            omitted <- getField(jsonObject, "omitted").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            next <- getField(jsonObject, "next").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield PullResult(messages,omitted,next)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PullResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PullResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PullResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PullResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PullResult]] = Lazy(PullResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PullResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PullResult] = LazyInstance.value
  }
}