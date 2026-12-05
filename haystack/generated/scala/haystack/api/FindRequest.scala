import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package haystack.api {
  final case class FindRequest(
    query: String,
    limit: Int,
    cursor: Option[String],
    sort: SearchSort,
    preferRelevance: Boolean,
    evidence: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindRequest.baboonMinReaderVersions
  }
  
  object FindRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindRequest] = FindRequest_JsonCodec.instance
  }
  
  object FindRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindRequest, BaboonJsonCodec[FindRequest]] {
    def encode(ctx: BaboonCodecContext, value: FindRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "query" -> Json.fromString(value.query),
        "limit" -> Json.fromInt(value.limit),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "sort" -> SearchSort_JsonCodec.instance.encode(ctx, value.sort),
        "preferRelevance" -> Json.fromBoolean(value.preferRelevance),
        "evidence" -> Json.fromBoolean(value.evidence)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            query <- getField(jsonObject, "query").flatMap(v => decodeString(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            sort <- getField(jsonObject, "sort").flatMap(v => SearchSort_JsonCodec.circeDecoder(v.hcursor))
            preferRelevance <- getField(jsonObject, "preferRelevance").flatMap(v => decodeBoolean(v.hcursor))
            evidence <- getField(jsonObject, "evidence").flatMap(v => decodeBoolean(v.hcursor))
          } yield FindRequest(query,limit,cursor,sort,preferRelevance,evidence)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindRequest]] = Lazy(FindRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindRequest] = LazyInstance.value
  }
}