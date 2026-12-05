import io.circe.Decoder.{decodeBoolean, decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package haystack.api {
  final case class FindEvidence(
    kind: FindEvidenceKind,
    field: String,
    pointer: String,
    revision: Int,
    excerpt: String,
    cutBefore: Boolean,
    cutAfter: Boolean,
    marks: List[FindMark]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindEvidence.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindEvidence.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindEvidence.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindEvidence.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindEvidence.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindEvidence.baboonMinReaderVersions
  }
  
  object FindEvidence {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindEvidence"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindEvidence] = FindEvidence_JsonCodec.instance
  }
  
  object FindEvidence_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindEvidence, BaboonJsonCodec[FindEvidence]] {
    def encode(ctx: BaboonCodecContext, value: FindEvidence): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "kind" -> FindEvidenceKind_JsonCodec.instance.encode(ctx, value.kind),
        "field" -> Json.fromString(value.field),
        "pointer" -> Json.fromString(value.pointer),
        "revision" -> Json.fromInt(value.revision),
        "excerpt" -> Json.fromString(value.excerpt),
        "cutBefore" -> Json.fromBoolean(value.cutBefore),
        "cutAfter" -> Json.fromBoolean(value.cutAfter),
        "marks" -> Json.fromValues(value.marks.map(e => FindMark_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindEvidence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            kind <- getField(jsonObject, "kind").flatMap(v => FindEvidenceKind_JsonCodec.circeDecoder(v.hcursor))
            field <- getField(jsonObject, "field").flatMap(v => decodeString(v.hcursor))
            pointer <- getField(jsonObject, "pointer").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            excerpt <- getField(jsonObject, "excerpt").flatMap(v => decodeString(v.hcursor))
            cutBefore <- getField(jsonObject, "cutBefore").flatMap(v => decodeBoolean(v.hcursor))
            cutAfter <- getField(jsonObject, "cutAfter").flatMap(v => decodeBoolean(v.hcursor))
            marks <- getField(jsonObject, "marks").flatMap(v => decodeList(FindMark_JsonCodec.circeDecoder)(v.hcursor))
          } yield FindEvidence(kind,field,pointer,revision,excerpt,cutBefore,cutAfter,marks)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindEvidence: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindEvidence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindEvidence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindEvidence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindEvidence]] = Lazy(FindEvidence_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindEvidence]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindEvidence] = LazyInstance.value
  }
}