import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class LeaveRequest(
    room: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = LeaveRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = LeaveRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = LeaveRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = LeaveRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = LeaveRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = LeaveRequest.baboonMinReaderVersions
  }
  
  object LeaveRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#LeaveRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[LeaveRequest] = LeaveRequest_JsonCodec.instance
  }
  
  object LeaveRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[LeaveRequest, BaboonJsonCodec[LeaveRequest]] {
    def encode(ctx: BaboonCodecContext, value: LeaveRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, LeaveRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
          } yield LeaveRequest(room)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to LeaveRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = LeaveRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LeaveRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LeaveRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[LeaveRequest]] = Lazy(LeaveRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[LeaveRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[LeaveRequest] = LazyInstance.value
  }
}