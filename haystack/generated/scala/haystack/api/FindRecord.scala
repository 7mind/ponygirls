import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package haystack.api {
  final case class FindRecord(
    summary: Summary,
    score: Option[String],
    description: Option[FindDescription],
    evidence: List[FindEvidence]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindRecord.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindRecord.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindRecord.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindRecord.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindRecord.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindRecord.baboonMinReaderVersions
  }
  
  object FindRecord {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindRecord"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindRecord] = FindRecord_JsonCodec.instance
  }
  
  object FindRecord_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindRecord, BaboonJsonCodec[FindRecord]] {
    def encode(ctx: BaboonCodecContext, value: FindRecord): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "summary" -> Summary_JsonCodec.instance.encode(ctx, value.summary),
        "score" -> value.score.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "description" -> value.description.map(v => FindDescription_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "evidence" -> Json.fromValues(value.evidence.map(e => FindEvidence_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindRecord] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            summary <- getField(jsonObject, "summary").flatMap(v => Summary_JsonCodec.circeDecoder(v.hcursor))
            score <- getField(jsonObject, "score").flatMap(v => decodeOption(decodeString)(v.hcursor))
            description <- getField(jsonObject, "description").flatMap(v => decodeOption(FindDescription_JsonCodec.circeDecoder)(v.hcursor))
            evidence <- getField(jsonObject, "evidence").flatMap(v => decodeList(FindEvidence_JsonCodec.circeDecoder)(v.hcursor))
          } yield FindRecord(summary,score,description,evidence)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindRecord: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindRecord.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindRecord.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindRecord.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindRecord]] = Lazy(FindRecord_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindRecord]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindRecord] = LazyInstance.value
  }
}