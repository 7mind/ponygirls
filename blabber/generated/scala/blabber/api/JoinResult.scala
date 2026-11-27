import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class JoinResult(
    room: RoomInfo,
    participant: Participant,
    readSeq: Int,
    roster: List[Participant]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = JoinResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = JoinResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = JoinResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = JoinResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = JoinResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = JoinResult.baboonMinReaderVersions
  }
  
  object JoinResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#JoinResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[JoinResult] = JoinResult_JsonCodec.instance
  }
  
  object JoinResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[JoinResult, BaboonJsonCodec[JoinResult]] {
    def encode(ctx: BaboonCodecContext, value: JoinResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> RoomInfo_JsonCodec.instance.encode(ctx, value.room),
        "participant" -> Participant_JsonCodec.instance.encode(ctx, value.participant),
        "readSeq" -> Json.fromInt(value.readSeq),
        "roster" -> Json.fromValues(value.roster.map(e => Participant_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, JoinResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => RoomInfo_JsonCodec.circeDecoder(v.hcursor))
            participant <- getField(jsonObject, "participant").flatMap(v => Participant_JsonCodec.circeDecoder(v.hcursor))
            readSeq <- getField(jsonObject, "readSeq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            roster <- getField(jsonObject, "roster").flatMap(v => decodeList(Participant_JsonCodec.circeDecoder)(v.hcursor))
          } yield JoinResult(room,participant,readSeq,roster)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to JoinResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = JoinResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JoinResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JoinResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[JoinResult]] = Lazy(JoinResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[JoinResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[JoinResult] = LazyInstance.value
  }
}