import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package reins.api {
  final case class Session(
    route: String,
    presence: Presence
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Session.baboonDomainVersion
    override def baboonDomainIdentifier: String = Session.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Session.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Session.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Session.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Session.baboonMinReaderVersions
  }
  
  object Session {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Session"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Session] = Session_JsonCodec.instance
  }
  
  object Session_JsonCodec extends BaboonJsonCodec.BaseGenerated[Session, BaboonJsonCodec[Session]] {
    def encode(ctx: BaboonCodecContext, value: Session): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "route" -> Json.fromString(value.route),
        "presence" -> Presence_JsonCodec.instance.encode(ctx, value.presence)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Session] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            route <- getField(jsonObject, "route").flatMap(v => decodeString(v.hcursor))
            presence <- getField(jsonObject, "presence").flatMap(v => Presence_JsonCodec.circeDecoder(v.hcursor))
          } yield Session(route,presence)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Session: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Session.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Session.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Session.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Session]] = Lazy(Session_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Session]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Session] = LazyInstance.value
  }
}