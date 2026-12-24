import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package reins.api {
  final case class NetworkStatus(
    state: NetworkState,
    url: String,
    failure: Option[NetworkFailure],
    detail: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = NetworkStatus.baboonDomainVersion
    override def baboonDomainIdentifier: String = NetworkStatus.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = NetworkStatus.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = NetworkStatus.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = NetworkStatus.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = NetworkStatus.baboonMinReaderVersions
  }
  
  object NetworkStatus {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#NetworkStatus"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[NetworkStatus] = NetworkStatus_JsonCodec.instance
  }
  
  object NetworkStatus_JsonCodec extends BaboonJsonCodec.BaseGenerated[NetworkStatus, BaboonJsonCodec[NetworkStatus]] {
    def encode(ctx: BaboonCodecContext, value: NetworkStatus): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "state" -> NetworkState_JsonCodec.instance.encode(ctx, value.state),
        "url" -> Json.fromString(value.url),
        "failure" -> value.failure.map(v => NetworkFailure_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "detail" -> value.detail.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            state <- getField(jsonObject, "state").flatMap(v => NetworkState_JsonCodec.circeDecoder(v.hcursor))
            url <- getField(jsonObject, "url").flatMap(v => decodeString(v.hcursor))
            failure <- getField(jsonObject, "failure").flatMap(v => decodeOption(NetworkFailure_JsonCodec.circeDecoder)(v.hcursor))
            detail <- getField(jsonObject, "detail").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield NetworkStatus(state,url,failure,detail)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to NetworkStatus: object expected"))
      }
    }
  
    def baboonDomainVersion: String = NetworkStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = NetworkStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = NetworkStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkStatus]] = Lazy(NetworkStatus_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkStatus]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[NetworkStatus] = LazyInstance.value
  }
}