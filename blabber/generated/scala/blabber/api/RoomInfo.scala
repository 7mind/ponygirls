import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class RoomInfo(
    id: String,
    topic: String,
    retentionDays: Int,
    lastSeq: Int,
    createdBy: String,
    createdAt: String,
    archivedAt: Option[String],
    archivedBy: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RoomInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = RoomInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RoomInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RoomInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RoomInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RoomInfo.baboonMinReaderVersions
  }
  
  object RoomInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RoomInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RoomInfo] = RoomInfo_JsonCodec.instance
  }
  
  object RoomInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[RoomInfo, BaboonJsonCodec[RoomInfo]] {
    def encode(ctx: BaboonCodecContext, value: RoomInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "topic" -> Json.fromString(value.topic),
        "retentionDays" -> Json.fromInt(value.retentionDays),
        "lastSeq" -> Json.fromInt(value.lastSeq),
        "createdBy" -> Json.fromString(value.createdBy),
        "createdAt" -> Json.fromString(value.createdAt),
        "archivedAt" -> value.archivedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "archivedBy" -> value.archivedBy.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RoomInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            topic <- getField(jsonObject, "topic").flatMap(v => decodeString(v.hcursor))
            retentionDays <- getField(jsonObject, "retentionDays").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            lastSeq <- getField(jsonObject, "lastSeq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            createdBy <- getField(jsonObject, "createdBy").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            archivedAt <- getField(jsonObject, "archivedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            archivedBy <- getField(jsonObject, "archivedBy").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield RoomInfo(id,topic,retentionDays,lastSeq,createdBy,createdAt,archivedAt,archivedBy)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RoomInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RoomInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RoomInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RoomInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RoomInfo]] = Lazy(RoomInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RoomInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RoomInfo] = LazyInstance.value
  }
}