import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class RoomEntry(
    room: RoomInfo,
    member: Boolean,
    joined: Boolean,
    people: Int,
    agents: Int,
    peopleOnline: Int,
    agentsOnline: Int,
    lastVisibleAt: Option[String],
    readSeq: Option[Int],
    unread: Option[Int],
    unreadDirect: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RoomEntry.baboonDomainVersion
    override def baboonDomainIdentifier: String = RoomEntry.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RoomEntry.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RoomEntry.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RoomEntry.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RoomEntry.baboonMinReaderVersions
  }
  
  object RoomEntry {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RoomEntry"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RoomEntry] = RoomEntry_JsonCodec.instance
  }
  
  object RoomEntry_JsonCodec extends BaboonJsonCodec.BaseGenerated[RoomEntry, BaboonJsonCodec[RoomEntry]] {
    def encode(ctx: BaboonCodecContext, value: RoomEntry): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> RoomInfo_JsonCodec.instance.encode(ctx, value.room),
        "member" -> Json.fromBoolean(value.member),
        "joined" -> Json.fromBoolean(value.joined),
        "people" -> Json.fromInt(value.people),
        "agents" -> Json.fromInt(value.agents),
        "peopleOnline" -> Json.fromInt(value.peopleOnline),
        "agentsOnline" -> Json.fromInt(value.agentsOnline),
        "lastVisibleAt" -> value.lastVisibleAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "readSeq" -> value.readSeq.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "unread" -> value.unread.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "unreadDirect" -> value.unreadDirect.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RoomEntry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => RoomInfo_JsonCodec.circeDecoder(v.hcursor))
            member <- getField(jsonObject, "member").flatMap(v => decodeBoolean(v.hcursor))
            joined <- getField(jsonObject, "joined").flatMap(v => decodeBoolean(v.hcursor))
            people <- getField(jsonObject, "people").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            agents <- getField(jsonObject, "agents").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            peopleOnline <- getField(jsonObject, "peopleOnline").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            agentsOnline <- getField(jsonObject, "agentsOnline").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            lastVisibleAt <- getField(jsonObject, "lastVisibleAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            readSeq <- getField(jsonObject, "readSeq").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            unread <- getField(jsonObject, "unread").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            unreadDirect <- getField(jsonObject, "unreadDirect").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield RoomEntry(room,member,joined,people,agents,peopleOnline,agentsOnline,lastVisibleAt,readSeq,unread,unreadDirect)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RoomEntry: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RoomEntry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RoomEntry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RoomEntry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RoomEntry]] = Lazy(RoomEntry_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RoomEntry]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RoomEntry] = LazyInstance.value
  }
}