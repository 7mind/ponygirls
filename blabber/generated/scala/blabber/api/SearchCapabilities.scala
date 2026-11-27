import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class SearchCapabilities(
    modes: List[SearchMode],
    directModes: List[SearchMode]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchCapabilities.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchCapabilities.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchCapabilities.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchCapabilities.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchCapabilities.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchCapabilities.baboonMinReaderVersions
  }
  
  object SearchCapabilities {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#SearchCapabilities"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchCapabilities] = SearchCapabilities_JsonCodec.instance
  }
  
  object SearchCapabilities_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchCapabilities, BaboonJsonCodec[SearchCapabilities]] {
    def encode(ctx: BaboonCodecContext, value: SearchCapabilities): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "modes" -> Json.fromValues(value.modes.map(e => SearchMode_JsonCodec.instance.encode(ctx, e))),
        "directModes" -> Json.fromValues(value.directModes.map(e => SearchMode_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchCapabilities] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            modes <- getField(jsonObject, "modes").flatMap(v => decodeList(SearchMode_JsonCodec.circeDecoder)(v.hcursor))
            directModes <- getField(jsonObject, "directModes").flatMap(v => decodeList(SearchMode_JsonCodec.circeDecoder)(v.hcursor))
          } yield SearchCapabilities(modes,directModes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchCapabilities: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchCapabilities.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchCapabilities.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchCapabilities.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchCapabilities]] = Lazy(SearchCapabilities_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchCapabilities]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchCapabilities] = LazyInstance.value
  }
}