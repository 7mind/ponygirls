import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package haystack.api {
  final case class FindResult(
    records: List[FindRecord],
    cursor: Option[String],
    mode: Option[RetrievalMode],
    defaulted: Boolean,
    fallbackReason: Option[String],
    relevanceOrdered: Boolean,
    total: Option[Long],
    nearestPerText: Option[Int],
    pending: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindResult.baboonMinReaderVersions
  }
  
  object FindResult {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindResult] = FindResult_JsonCodec.instance
  }
  
  object FindResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindResult, BaboonJsonCodec[FindResult]] {
    def encode(ctx: BaboonCodecContext, value: FindResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "records" -> Json.fromValues(value.records.map(e => FindRecord_JsonCodec.instance.encode(ctx, e))),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "mode" -> value.mode.map(v => RetrievalMode_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "defaulted" -> Json.fromBoolean(value.defaulted),
        "fallbackReason" -> value.fallbackReason.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "relevanceOrdered" -> Json.fromBoolean(value.relevanceOrdered),
        "total" -> value.total.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "nearestPerText" -> value.nearestPerText.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "pending" -> Json.fromString(value.pending.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            records <- getField(jsonObject, "records").flatMap(v => decodeList(FindRecord_JsonCodec.circeDecoder)(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => decodeOption(RetrievalMode_JsonCodec.circeDecoder)(v.hcursor))
            defaulted <- getField(jsonObject, "defaulted").flatMap(v => decodeBoolean(v.hcursor))
            fallbackReason <- getField(jsonObject, "fallbackReason").flatMap(v => decodeOption(decodeString)(v.hcursor))
            relevanceOrdered <- getField(jsonObject, "relevanceOrdered").flatMap(v => decodeBoolean(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            nearestPerText <- getField(jsonObject, "nearestPerText").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield FindResult(records,cursor,mode,defaulted,fallbackReason,relevanceOrdered,total,nearestPerText,pending)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindResult]] = Lazy(FindResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindResult] = LazyInstance.value
  }
}