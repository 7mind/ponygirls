import io.circe.Decoder.{decodeBoolean, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}
import java.util.UUID

package chronicle.api {
  final case class ArchiveHelpOffer(
    requestId: UUID,
    operation: Operation,
    wantArchiveReader: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveHelpOffer.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveHelpOffer.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveHelpOffer.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveHelpOffer.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveHelpOffer.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveHelpOffer.baboonMinReaderVersions
  }
  
  object ArchiveHelpOffer {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveHelpOffer"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveHelpOffer] = ArchiveHelpOffer_JsonCodec.instance
  }
  
  object ArchiveHelpOffer_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveHelpOffer, BaboonJsonCodec[ArchiveHelpOffer]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveHelpOffer): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "operation" -> Operation_JsonCodec.instance.encode(ctx, value.operation),
        "wantArchiveReader" -> Json.fromBoolean(value.wantArchiveReader)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveHelpOffer] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            operation <- getField(jsonObject, "operation").flatMap(v => Operation_JsonCodec.circeDecoder(v.hcursor))
            wantArchiveReader <- getField(jsonObject, "wantArchiveReader").flatMap(v => decodeBoolean(v.hcursor))
          } yield ArchiveHelpOffer(requestId,operation,wantArchiveReader)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveHelpOffer: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveHelpOffer.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveHelpOffer.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveHelpOffer.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveHelpOffer]] = Lazy(ArchiveHelpOffer_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveHelpOffer]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveHelpOffer] = LazyInstance.value
  }
}