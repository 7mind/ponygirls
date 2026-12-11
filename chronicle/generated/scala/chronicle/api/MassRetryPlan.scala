import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package chronicle.api {
  final case class MassRetryPlan(
    targetProfile: String,
    selectionHash: String,
    counts: MassRetryCounts
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MassRetryPlan.baboonDomainVersion
    override def baboonDomainIdentifier: String = MassRetryPlan.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MassRetryPlan.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MassRetryPlan.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MassRetryPlan.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MassRetryPlan.baboonMinReaderVersions
  }
  
  object MassRetryPlan {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MassRetryPlan"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MassRetryPlan] = MassRetryPlan_JsonCodec.instance
  }
  
  object MassRetryPlan_JsonCodec extends BaboonJsonCodec.BaseGenerated[MassRetryPlan, BaboonJsonCodec[MassRetryPlan]] {
    def encode(ctx: BaboonCodecContext, value: MassRetryPlan): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "targetProfile" -> Json.fromString(value.targetProfile),
        "selectionHash" -> Json.fromString(value.selectionHash),
        "counts" -> MassRetryCounts_JsonCodec.instance.encode(ctx, value.counts)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MassRetryPlan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
            counts <- getField(jsonObject, "counts").flatMap(v => MassRetryCounts_JsonCodec.circeDecoder(v.hcursor))
          } yield MassRetryPlan(targetProfile,selectionHash,counts)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MassRetryPlan: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MassRetryPlan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryPlan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryPlan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MassRetryPlan]] = Lazy(MassRetryPlan_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MassRetryPlan]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MassRetryPlan] = LazyInstance.value
  }
}