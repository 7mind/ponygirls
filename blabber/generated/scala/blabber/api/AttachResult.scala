import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class AttachResult(
    room: RoomInfo,
    participant: Participant,
    cursor: Int,
    roster: List[Participant]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AttachResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = AttachResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AttachResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AttachResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AttachResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AttachResult.baboonMinReaderVersions
  }
  
  object AttachResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#AttachResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AttachResult] = AttachResult_JsonCodec.instance
  }
  
  object AttachResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[AttachResult, BaboonJsonCodec[AttachResult]] {
    def encode(ctx: BaboonCodecContext, value: AttachResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> RoomInfo_JsonCodec.instance.encode(ctx, value.room),
        "participant" -> Participant_JsonCodec.instance.encode(ctx, value.participant),
        "cursor" -> Json.fromInt(value.cursor),
        "roster" -> Json.fromValues(value.roster.map(e => Participant_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AttachResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => RoomInfo_JsonCodec.circeDecoder(v.hcursor))
            participant <- getField(jsonObject, "participant").flatMap(v => Participant_JsonCodec.circeDecoder(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            roster <- getField(jsonObject, "roster").flatMap(v => decodeList(Participant_JsonCodec.circeDecoder)(v.hcursor))
          } yield AttachResult(room,participant,cursor,roster)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AttachResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AttachResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AttachResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AttachResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AttachResult]] = Lazy(AttachResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AttachResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AttachResult] = LazyInstance.value
  }
}