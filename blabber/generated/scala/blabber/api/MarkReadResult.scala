import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class MarkReadResult(
    room: String,
    readSeq: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MarkReadResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = MarkReadResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MarkReadResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MarkReadResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MarkReadResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MarkReadResult.baboonMinReaderVersions
  }
  
  object MarkReadResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#MarkReadResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MarkReadResult] = MarkReadResult_JsonCodec.instance
  }
  
  object MarkReadResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[MarkReadResult, BaboonJsonCodec[MarkReadResult]] {
    def encode(ctx: BaboonCodecContext, value: MarkReadResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "readSeq" -> Json.fromInt(value.readSeq)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MarkReadResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            readSeq <- getField(jsonObject, "readSeq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield MarkReadResult(room,readSeq)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MarkReadResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MarkReadResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MarkReadResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MarkReadResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MarkReadResult]] = Lazy(MarkReadResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MarkReadResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MarkReadResult] = LazyInstance.value
  }
}