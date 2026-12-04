import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package manure.api {
  final case class Edit(
    revision: Long,
    createdAt: String,
    author: Option[String],
    change: ValueChange
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Edit.baboonDomainVersion
    override def baboonDomainIdentifier: String = Edit.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Edit.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Edit.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Edit.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Edit.baboonMinReaderVersions
  }
  
  object Edit {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#Edit"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Edit] = Edit_JsonCodec.instance
  }
  
  object Edit_JsonCodec extends BaboonJsonCodec.BaseGenerated[Edit, BaboonJsonCodec[Edit]] {
    def encode(ctx: BaboonCodecContext, value: Edit): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "revision" -> Json.fromString(value.revision.toString),
        "createdAt" -> Json.fromString(value.createdAt),
        "author" -> value.author.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "change" -> ValueChange_JsonCodec.instance.encode(ctx, value.change)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Edit] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            author <- getField(jsonObject, "author").flatMap(v => decodeOption(decodeString)(v.hcursor))
            change <- getField(jsonObject, "change").flatMap(v => ValueChange_JsonCodec.circeDecoder(v.hcursor))
          } yield Edit(revision,createdAt,author,change)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Edit: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Edit.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Edit.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Edit.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Edit]] = Lazy(Edit_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Edit]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Edit] = LazyInstance.value
  }
}