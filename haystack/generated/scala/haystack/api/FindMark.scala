import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package haystack.api {
  final case class FindMark(
    start: Int,
    `end`: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindMark.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindMark.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindMark.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindMark.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindMark.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindMark.baboonMinReaderVersions
  }
  
  object FindMark {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindMark"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindMark] = FindMark_JsonCodec.instance
  }
  
  object FindMark_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindMark, BaboonJsonCodec[FindMark]] {
    def encode(ctx: BaboonCodecContext, value: FindMark): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "start" -> Json.fromInt(value.start),
        "end" -> Json.fromInt(value.`end`)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindMark] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            start <- getField(jsonObject, "start").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            `end` <- getField(jsonObject, "end").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield FindMark(start,`end`)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindMark: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindMark.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindMark.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindMark.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindMark]] = Lazy(FindMark_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindMark]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindMark] = LazyInstance.value
  }
}