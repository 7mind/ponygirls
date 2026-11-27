import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class Identity(
    userId: String,
    userType: String,
    displayName: String,
    tokenId: String,
    browser: Boolean,
    actor: String,
    admin: Boolean,
    versions: VersionInfo,
    limits: Limits
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Identity.baboonDomainVersion
    override def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Identity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Identity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Identity.baboonMinReaderVersions
  }
  
  object Identity {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#Identity"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Identity] = Identity_JsonCodec.instance
  }
  
  object Identity_JsonCodec extends BaboonJsonCodec.BaseGenerated[Identity, BaboonJsonCodec[Identity]] {
    def encode(ctx: BaboonCodecContext, value: Identity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "userId" -> Json.fromString(value.userId),
        "userType" -> Json.fromString(value.userType),
        "displayName" -> Json.fromString(value.displayName),
        "tokenId" -> Json.fromString(value.tokenId),
        "browser" -> Json.fromBoolean(value.browser),
        "actor" -> Json.fromString(value.actor),
        "admin" -> Json.fromBoolean(value.admin),
        "versions" -> VersionInfo_JsonCodec.instance.encode(ctx, value.versions),
        "limits" -> Limits_JsonCodec.instance.encode(ctx, value.limits)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Identity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            userId <- getField(jsonObject, "userId").flatMap(v => decodeString(v.hcursor))
            userType <- getField(jsonObject, "userType").flatMap(v => decodeString(v.hcursor))
            displayName <- getField(jsonObject, "displayName").flatMap(v => decodeString(v.hcursor))
            tokenId <- getField(jsonObject, "tokenId").flatMap(v => decodeString(v.hcursor))
            browser <- getField(jsonObject, "browser").flatMap(v => decodeBoolean(v.hcursor))
            actor <- getField(jsonObject, "actor").flatMap(v => decodeString(v.hcursor))
            admin <- getField(jsonObject, "admin").flatMap(v => decodeBoolean(v.hcursor))
            versions <- getField(jsonObject, "versions").flatMap(v => VersionInfo_JsonCodec.circeDecoder(v.hcursor))
            limits <- getField(jsonObject, "limits").flatMap(v => Limits_JsonCodec.circeDecoder(v.hcursor))
          } yield Identity(userId,userType,displayName,tokenId,browser,actor,admin,versions,limits)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Identity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Identity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Identity]] = Lazy(Identity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Identity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Identity] = LazyInstance.value
  }
}