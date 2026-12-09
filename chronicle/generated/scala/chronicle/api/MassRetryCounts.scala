import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package chronicle.api {
  final case class MassRetryCounts(
    requeued: Long,
    renewed: Long,
    renewedWindows: Long,
    renewedWithoutWindowCount: Long,
    retry: RetryFailedCounts
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MassRetryCounts.baboonDomainVersion
    override def baboonDomainIdentifier: String = MassRetryCounts.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MassRetryCounts.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MassRetryCounts.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MassRetryCounts.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MassRetryCounts.baboonMinReaderVersions
  }
  
  object MassRetryCounts {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MassRetryCounts"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MassRetryCounts] = MassRetryCounts_JsonCodec.instance
  }
  
  object MassRetryCounts_JsonCodec extends BaboonJsonCodec.BaseGenerated[MassRetryCounts, BaboonJsonCodec[MassRetryCounts]] {
    def encode(ctx: BaboonCodecContext, value: MassRetryCounts): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requeued" -> Json.fromString(value.requeued.toString),
        "renewed" -> Json.fromString(value.renewed.toString),
        "renewedWindows" -> Json.fromString(value.renewedWindows.toString),
        "renewedWithoutWindowCount" -> Json.fromString(value.renewedWithoutWindowCount.toString),
        "retry" -> RetryFailedCounts_JsonCodec.instance.encode(ctx, value.retry)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MassRetryCounts] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requeued <- getField(jsonObject, "requeued").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            renewed <- getField(jsonObject, "renewed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            renewedWindows <- getField(jsonObject, "renewedWindows").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            renewedWithoutWindowCount <- getField(jsonObject, "renewedWithoutWindowCount").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            retry <- getField(jsonObject, "retry").flatMap(v => RetryFailedCounts_JsonCodec.circeDecoder(v.hcursor))
          } yield MassRetryCounts(requeued,renewed,renewedWindows,renewedWithoutWindowCount,retry)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MassRetryCounts: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MassRetryCounts.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryCounts.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryCounts.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MassRetryCounts]] = Lazy(MassRetryCounts_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MassRetryCounts]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MassRetryCounts] = LazyInstance.value
  }
}