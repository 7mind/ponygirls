import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package manure.api {
  final case class ArtifactValues(
    artifactId: String,
    editable: Boolean,
    revision: Long,
    updatedAt: Option[String],
    entries: List[ValueEntry]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArtifactValues.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArtifactValues.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArtifactValues.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArtifactValues.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArtifactValues.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArtifactValues.baboonMinReaderVersions
  }
  
  object ArtifactValues {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ArtifactValues"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArtifactValues] = ArtifactValues_JsonCodec.instance
  }
  
  object ArtifactValues_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArtifactValues, BaboonJsonCodec[ArtifactValues]] {
    def encode(ctx: BaboonCodecContext, value: ArtifactValues): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "artifactId" -> Json.fromString(value.artifactId),
        "editable" -> Json.fromBoolean(value.editable),
        "revision" -> Json.fromString(value.revision.toString),
        "updatedAt" -> value.updatedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "entries" -> Json.fromValues(value.entries.map(e => ValueEntry_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArtifactValues] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            artifactId <- getField(jsonObject, "artifactId").flatMap(v => decodeString(v.hcursor))
            editable <- getField(jsonObject, "editable").flatMap(v => decodeBoolean(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            updatedAt <- getField(jsonObject, "updatedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            entries <- getField(jsonObject, "entries").flatMap(v => decodeList(ValueEntry_JsonCodec.circeDecoder)(v.hcursor))
          } yield ArtifactValues(artifactId,editable,revision,updatedAt,entries)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArtifactValues: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArtifactValues.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArtifactValues.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArtifactValues.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArtifactValues]] = Lazy(ArtifactValues_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArtifactValues]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArtifactValues] = LazyInstance.value
  }
}