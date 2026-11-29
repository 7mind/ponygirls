import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class Message(
    room: String,
    seq: Int,
    kind: MessageKind,
    actor: String,
    sender: Option[String],
    senderKind: Option[ParticipantKind],
    agent: Option[AgentInfo],
    event: Option[SystemEvent],
    to: List[String],
    body: String,
    replyTo: Option[Int],
    createdAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Message.baboonDomainVersion
    override def baboonDomainIdentifier: String = Message.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Message.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Message.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Message.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Message.baboonMinReaderVersions
  }
  
  object Message {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#Message"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Message] = Message_JsonCodec.instance
  }
  
  object Message_JsonCodec extends BaboonJsonCodec.BaseGenerated[Message, BaboonJsonCodec[Message]] {
    def encode(ctx: BaboonCodecContext, value: Message): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "seq" -> Json.fromInt(value.seq),
        "kind" -> MessageKind_JsonCodec.instance.encode(ctx, value.kind),
        "actor" -> Json.fromString(value.actor),
        "sender" -> value.sender.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "senderKind" -> value.senderKind.map(v => ParticipantKind_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "agent" -> value.agent.map(v => AgentInfo_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "event" -> value.event.map(v => SystemEvent_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "to" -> Json.fromValues(value.to.map(e => Json.fromString(e))),
        "body" -> Json.fromString(value.body),
        "replyTo" -> value.replyTo.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "createdAt" -> Json.fromString(value.createdAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Message] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            seq <- getField(jsonObject, "seq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => MessageKind_JsonCodec.circeDecoder(v.hcursor))
            actor <- getField(jsonObject, "actor").flatMap(v => decodeString(v.hcursor))
            sender <- getField(jsonObject, "sender").flatMap(v => decodeOption(decodeString)(v.hcursor))
            senderKind <- getField(jsonObject, "senderKind").flatMap(v => decodeOption(ParticipantKind_JsonCodec.circeDecoder)(v.hcursor))
            agent <- getField(jsonObject, "agent").flatMap(v => decodeOption(AgentInfo_JsonCodec.circeDecoder)(v.hcursor))
            event <- getField(jsonObject, "event").flatMap(v => decodeOption(SystemEvent_JsonCodec.circeDecoder)(v.hcursor))
            to <- getField(jsonObject, "to").flatMap(v => decodeList(decodeString)(v.hcursor))
            body <- getField(jsonObject, "body").flatMap(v => decodeString(v.hcursor))
            replyTo <- getField(jsonObject, "replyTo").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
          } yield Message(room,seq,kind,actor,sender,senderKind,agent,event,to,body,replyTo,createdAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Message: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Message.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Message.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Message.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Message]] = Lazy(Message_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Message]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Message] = LazyInstance.value
  }
}