import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package reins.api {
  final case class Summary(
    id: String,
    revision: Int,
    status: ItemStatus,
    title: String,
    updatedAt: String,
    sessionId: String,
    createdAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Summary.baboonDomainVersion
    override def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Summary.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Summary.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Summary.baboonMinReaderVersions
  }
  
  object Summary {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Summary"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Summary] = Summary_JsonCodec.instance
  }
  
  object Summary_JsonCodec extends BaboonJsonCodec.BaseGenerated[Summary, BaboonJsonCodec[Summary]] {
    def encode(ctx: BaboonCodecContext, value: Summary): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "revision" -> Json.fromInt(value.revision),
        "status" -> ItemStatus_JsonCodec.instance.encode(ctx, value.status),
        "title" -> Json.fromString(value.title),
        "updatedAt" -> Json.fromString(value.updatedAt),
        "sessionId" -> Json.fromString(value.sessionId),
        "createdAt" -> Json.fromString(value.createdAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Summary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            status <- getField(jsonObject, "status").flatMap(v => ItemStatus_JsonCodec.circeDecoder(v.hcursor))
            title <- getField(jsonObject, "title").flatMap(v => decodeString(v.hcursor))
            updatedAt <- getField(jsonObject, "updatedAt").flatMap(v => decodeString(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
          } yield Summary(id,revision,status,title,updatedAt,sessionId,createdAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Summary: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Summary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Summary]] = Lazy(Summary_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Summary]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Summary] = LazyInstance.value
  }
}