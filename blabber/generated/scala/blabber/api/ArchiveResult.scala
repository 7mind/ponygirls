import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class ArchiveResult(
    room: RoomInfo
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveResult.baboonMinReaderVersions
  }
  
  object ArchiveResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#ArchiveResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveResult] = ArchiveResult_JsonCodec.instance
  }
  
  object ArchiveResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveResult, BaboonJsonCodec[ArchiveResult]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> RoomInfo_JsonCodec.instance.encode(ctx, value.room)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => RoomInfo_JsonCodec.circeDecoder(v.hcursor))
          } yield ArchiveResult(room)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveResult]] = Lazy(ArchiveResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveResult] = LazyInstance.value
  }
}