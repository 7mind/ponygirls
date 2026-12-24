import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package reins.api {
  final case class Presence(
    host: String,
    user: String,
    cwd: String,
    projectKey: String,
    project: String,
    sessionId: String,
    name: String,
    firstMessage: String,
    startedAt: Option[String],
    busy: Boolean,
    since: Option[String],
    inbox: Boolean,
    prompts: Boolean,
    inboxVersion: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Presence.baboonDomainVersion
    override def baboonDomainIdentifier: String = Presence.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Presence.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Presence.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Presence.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Presence.baboonMinReaderVersions
  }
  
  object Presence {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Presence"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Presence] = Presence_JsonCodec.instance
  }
  
  object Presence_JsonCodec extends BaboonJsonCodec.BaseGenerated[Presence, BaboonJsonCodec[Presence]] {
    def encode(ctx: BaboonCodecContext, value: Presence): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "host" -> Json.fromString(value.host),
        "user" -> Json.fromString(value.user),
        "cwd" -> Json.fromString(value.cwd),
        "projectKey" -> Json.fromString(value.projectKey),
        "project" -> Json.fromString(value.project),
        "sessionId" -> Json.fromString(value.sessionId),
        "name" -> Json.fromString(value.name),
        "firstMessage" -> Json.fromString(value.firstMessage),
        "startedAt" -> value.startedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "busy" -> Json.fromBoolean(value.busy),
        "since" -> value.since.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "inbox" -> Json.fromBoolean(value.inbox),
        "prompts" -> Json.fromBoolean(value.prompts),
        "inboxVersion" -> Json.fromString(value.inboxVersion)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Presence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            host <- getField(jsonObject, "host").flatMap(v => decodeString(v.hcursor))
            user <- getField(jsonObject, "user").flatMap(v => decodeString(v.hcursor))
            cwd <- getField(jsonObject, "cwd").flatMap(v => decodeString(v.hcursor))
            projectKey <- getField(jsonObject, "projectKey").flatMap(v => decodeString(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeString(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeString(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            firstMessage <- getField(jsonObject, "firstMessage").flatMap(v => decodeString(v.hcursor))
            startedAt <- getField(jsonObject, "startedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            busy <- getField(jsonObject, "busy").flatMap(v => decodeBoolean(v.hcursor))
            since <- getField(jsonObject, "since").flatMap(v => decodeOption(decodeString)(v.hcursor))
            inbox <- getField(jsonObject, "inbox").flatMap(v => decodeBoolean(v.hcursor))
            prompts <- getField(jsonObject, "prompts").flatMap(v => decodeBoolean(v.hcursor))
            inboxVersion <- getField(jsonObject, "inboxVersion").flatMap(v => decodeString(v.hcursor))
          } yield Presence(host,user,cwd,projectKey,project,sessionId,name,firstMessage,startedAt,busy,since,inbox,prompts,inboxVersion)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Presence: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Presence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Presence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Presence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Presence]] = Lazy(Presence_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Presence]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Presence] = LazyInstance.value
  }
}