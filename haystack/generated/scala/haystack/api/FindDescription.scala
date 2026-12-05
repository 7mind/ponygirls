import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package haystack.api {
  final case class FindDescription(
    text: String,
    cut: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindDescription.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindDescription.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindDescription.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindDescription.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindDescription.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindDescription.baboonMinReaderVersions
  }
  
  object FindDescription {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindDescription"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindDescription] = FindDescription_JsonCodec.instance
  }
  
  object FindDescription_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindDescription, BaboonJsonCodec[FindDescription]] {
    def encode(ctx: BaboonCodecContext, value: FindDescription): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "text" -> Json.fromString(value.text),
        "cut" -> Json.fromBoolean(value.cut)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindDescription] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            cut <- getField(jsonObject, "cut").flatMap(v => decodeBoolean(v.hcursor))
          } yield FindDescription(text,cut)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindDescription: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindDescription.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindDescription.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindDescription.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindDescription]] = Lazy(FindDescription_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindDescription]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindDescription] = LazyInstance.value
  }
}