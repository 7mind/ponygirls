import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class ArchiveRequest(
    room: String,
    archived: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveRequest.baboonMinReaderVersions
  }
  
  object ArchiveRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#ArchiveRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveRequest] = ArchiveRequest_JsonCodec.instance
  }
  
  object ArchiveRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveRequest, BaboonJsonCodec[ArchiveRequest]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "archived" -> Json.fromBoolean(value.archived)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            archived <- getField(jsonObject, "archived").flatMap(v => decodeBoolean(v.hcursor))
          } yield ArchiveRequest(room,archived)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveRequest]] = Lazy(ArchiveRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveRequest] = LazyInstance.value
  }
}