import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package reins.api {
  final case class Activity(
    kind: String,
    text: String,
    at: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Activity.baboonDomainVersion
    override def baboonDomainIdentifier: String = Activity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Activity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Activity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Activity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Activity.baboonMinReaderVersions
  }
  
  object Activity {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Activity"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Activity] = Activity_JsonCodec.instance
  }
  
  object Activity_JsonCodec extends BaboonJsonCodec.BaseGenerated[Activity, BaboonJsonCodec[Activity]] {
    def encode(ctx: BaboonCodecContext, value: Activity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "kind" -> Json.fromString(value.kind),
        "text" -> Json.fromString(value.text),
        "at" -> Json.fromString(value.at)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Activity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            kind <- getField(jsonObject, "kind").flatMap(v => decodeString(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            at <- getField(jsonObject, "at").flatMap(v => decodeString(v.hcursor))
          } yield Activity(kind,text,at)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Activity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Activity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Activity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Activity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Activity]] = Lazy(Activity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Activity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Activity] = LazyInstance.value
  }
}