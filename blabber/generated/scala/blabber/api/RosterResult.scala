import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class RosterResult(
    room: RoomInfo,
    participants: List[Participant]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RosterResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RosterResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RosterResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RosterResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RosterResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RosterResult.baboonMinReaderVersions
  }
  
  object RosterResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RosterResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RosterResult] = RosterResult_JsonCodec.instance
  }
  
  object RosterResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RosterResult, BaboonJsonCodec[RosterResult]] {
    def encode(ctx: BaboonCodecContext, value: RosterResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> RoomInfo_JsonCodec.instance.encode(ctx, value.room),
        "participants" -> Json.fromValues(value.participants.map(e => Participant_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RosterResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => RoomInfo_JsonCodec.circeDecoder(v.hcursor))
            participants <- getField(jsonObject, "participants").flatMap(v => decodeList(Participant_JsonCodec.circeDecoder)(v.hcursor))
          } yield RosterResult(room,participants)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RosterResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RosterResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RosterResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RosterResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RosterResult]] = Lazy(RosterResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RosterResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RosterResult] = LazyInstance.value
  }
}