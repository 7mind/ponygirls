import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package manure.api {
  final case class ValueChange(
    set: List[ValueEntry],
    remove: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ValueChange.baboonDomainVersion
    override def baboonDomainIdentifier: String = ValueChange.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ValueChange.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ValueChange.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ValueChange.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ValueChange.baboonMinReaderVersions
  }
  
  object ValueChange {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ValueChange"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ValueChange] = ValueChange_JsonCodec.instance
  }
  
  object ValueChange_JsonCodec extends BaboonJsonCodec.BaseGenerated[ValueChange, BaboonJsonCodec[ValueChange]] {
    def encode(ctx: BaboonCodecContext, value: ValueChange): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "set" -> Json.fromValues(value.set.map(e => ValueEntry_JsonCodec.instance.encode(ctx, e))),
        "remove" -> Json.fromValues(value.remove.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ValueChange] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            set <- getField(jsonObject, "set").flatMap(v => decodeList(ValueEntry_JsonCodec.circeDecoder)(v.hcursor))
            remove <- getField(jsonObject, "remove").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield ValueChange(set,remove)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ValueChange: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ValueChange.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ValueChange.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ValueChange.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ValueChange]] = Lazy(ValueChange_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ValueChange]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ValueChange] = LazyInstance.value
  }
}