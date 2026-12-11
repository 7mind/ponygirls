import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}
import java.util.UUID

package chronicle.api {
  final case class MassRetryResult(
    requestId: UUID,
    targetProfile: String,
    counts: MassRetryCounts
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MassRetryResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = MassRetryResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MassRetryResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MassRetryResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MassRetryResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MassRetryResult.baboonMinReaderVersions
  }
  
  object MassRetryResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MassRetryResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MassRetryResult] = MassRetryResult_JsonCodec.instance
  }
  
  object MassRetryResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[MassRetryResult, BaboonJsonCodec[MassRetryResult]] {
    def encode(ctx: BaboonCodecContext, value: MassRetryResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "targetProfile" -> Json.fromString(value.targetProfile),
        "counts" -> MassRetryCounts_JsonCodec.instance.encode(ctx, value.counts)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MassRetryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            counts <- getField(jsonObject, "counts").flatMap(v => MassRetryCounts_JsonCodec.circeDecoder(v.hcursor))
          } yield MassRetryResult(requestId,targetProfile,counts)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MassRetryResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MassRetryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MassRetryResult]] = Lazy(MassRetryResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MassRetryResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MassRetryResult] = LazyInstance.value
  }
}