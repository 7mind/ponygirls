import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class Participant(
    handle: String,
    owner: String,
    nick: String,
    kind: ParticipantKind,
    displayName: String,
    agent: Option[AgentInfo],
    about: String,
    presence: Presence,
    activity: Activity,
    accept: Accept,
    lastSeenAt: Option[String],
    ackedSeq: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Participant.baboonDomainVersion
    override def baboonDomainIdentifier: String = Participant.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Participant.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Participant.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Participant.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Participant.baboonMinReaderVersions
  }
  
  object Participant {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#Participant"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Participant] = Participant_JsonCodec.instance
  }
  
  object Participant_JsonCodec extends BaboonJsonCodec.BaseGenerated[Participant, BaboonJsonCodec[Participant]] {
    def encode(ctx: BaboonCodecContext, value: Participant): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "handle" -> Json.fromString(value.handle),
        "owner" -> Json.fromString(value.owner),
        "nick" -> Json.fromString(value.nick),
        "kind" -> ParticipantKind_JsonCodec.instance.encode(ctx, value.kind),
        "displayName" -> Json.fromString(value.displayName),
        "agent" -> value.agent.map(v => AgentInfo_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "about" -> Json.fromString(value.about),
        "presence" -> Presence_JsonCodec.instance.encode(ctx, value.presence),
        "activity" -> Activity_JsonCodec.instance.encode(ctx, value.activity),
        "accept" -> Accept_JsonCodec.instance.encode(ctx, value.accept),
        "lastSeenAt" -> value.lastSeenAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "ackedSeq" -> value.ackedSeq.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Participant] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            handle <- getField(jsonObject, "handle").flatMap(v => decodeString(v.hcursor))
            owner <- getField(jsonObject, "owner").flatMap(v => decodeString(v.hcursor))
            nick <- getField(jsonObject, "nick").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => ParticipantKind_JsonCodec.circeDecoder(v.hcursor))
            displayName <- getField(jsonObject, "displayName").flatMap(v => decodeString(v.hcursor))
            agent <- getField(jsonObject, "agent").flatMap(v => decodeOption(AgentInfo_JsonCodec.circeDecoder)(v.hcursor))
            about <- getField(jsonObject, "about").flatMap(v => decodeString(v.hcursor))
            presence <- getField(jsonObject, "presence").flatMap(v => Presence_JsonCodec.circeDecoder(v.hcursor))
            activity <- getField(jsonObject, "activity").flatMap(v => Activity_JsonCodec.circeDecoder(v.hcursor))
            accept <- getField(jsonObject, "accept").flatMap(v => Accept_JsonCodec.circeDecoder(v.hcursor))
            lastSeenAt <- getField(jsonObject, "lastSeenAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            ackedSeq <- getField(jsonObject, "ackedSeq").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield Participant(handle,owner,nick,kind,displayName,agent,about,presence,activity,accept,lastSeenAt,ackedSeq)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Participant: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Participant.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Participant.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Participant.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Participant]] = Lazy(Participant_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Participant]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Participant] = LazyInstance.value
  }
}