import io.circe.Decoder.{decodeBoolean, decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class PostResult(
    seq: Int,
    createdAt: String,
    recipients: List[RecipientOutlook],
    replayed: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PostResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = PostResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PostResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PostResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PostResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PostResult.baboonMinReaderVersions
  }
  
  object PostResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#PostResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PostResult] = PostResult_JsonCodec.instance
  }
  
  object PostResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[PostResult, BaboonJsonCodec[PostResult]] {
    def encode(ctx: BaboonCodecContext, value: PostResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "seq" -> Json.fromInt(value.seq),
        "createdAt" -> Json.fromString(value.createdAt),
        "recipients" -> Json.fromValues(value.recipients.map(e => RecipientOutlook_JsonCodec.instance.encode(ctx, e))),
        "replayed" -> Json.fromBoolean(value.replayed)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PostResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            seq <- getField(jsonObject, "seq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            recipients <- getField(jsonObject, "recipients").flatMap(v => decodeList(RecipientOutlook_JsonCodec.circeDecoder)(v.hcursor))
            replayed <- getField(jsonObject, "replayed").flatMap(v => decodeBoolean(v.hcursor))
          } yield PostResult(seq,createdAt,recipients,replayed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PostResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PostResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PostResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PostResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PostResult]] = Lazy(PostResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PostResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PostResult] = LazyInstance.value
  }
}