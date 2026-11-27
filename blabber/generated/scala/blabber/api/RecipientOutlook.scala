import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class RecipientOutlook(
    handle: String,
    outlook: Outlook
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RecipientOutlook.baboonDomainVersion
    override def baboonDomainIdentifier: String = RecipientOutlook.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RecipientOutlook.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RecipientOutlook.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RecipientOutlook.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RecipientOutlook.baboonMinReaderVersions
  }
  
  object RecipientOutlook {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RecipientOutlook"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RecipientOutlook] = RecipientOutlook_JsonCodec.instance
  }
  
  object RecipientOutlook_JsonCodec extends BaboonJsonCodec.BaseGenerated[RecipientOutlook, BaboonJsonCodec[RecipientOutlook]] {
    def encode(ctx: BaboonCodecContext, value: RecipientOutlook): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "handle" -> Json.fromString(value.handle),
        "outlook" -> Outlook_JsonCodec.instance.encode(ctx, value.outlook)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RecipientOutlook] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            handle <- getField(jsonObject, "handle").flatMap(v => decodeString(v.hcursor))
            outlook <- getField(jsonObject, "outlook").flatMap(v => Outlook_JsonCodec.circeDecoder(v.hcursor))
          } yield RecipientOutlook(handle,outlook)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RecipientOutlook: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RecipientOutlook.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RecipientOutlook.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RecipientOutlook.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RecipientOutlook]] = Lazy(RecipientOutlook_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RecipientOutlook]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RecipientOutlook] = LazyInstance.value
  }
}