import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class SearchResult(
    hits: List[SearchHit],
    mode: SearchMode,
    countScope: String,
    total: Long,
    rankingLimit: Option[Int],
    pending: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchResult.baboonMinReaderVersions
  }
  
  object SearchResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#SearchResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchResult] = SearchResult_JsonCodec.instance
  }
  
  object SearchResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchResult, BaboonJsonCodec[SearchResult]] {
    def encode(ctx: BaboonCodecContext, value: SearchResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "hits" -> Json.fromValues(value.hits.map(e => SearchHit_JsonCodec.instance.encode(ctx, e))),
        "mode" -> SearchMode_JsonCodec.instance.encode(ctx, value.mode),
        "countScope" -> Json.fromString(value.countScope),
        "total" -> Json.fromString(value.total.toString),
        "rankingLimit" -> value.rankingLimit.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "pending" -> Json.fromString(value.pending.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            hits <- getField(jsonObject, "hits").flatMap(v => decodeList(SearchHit_JsonCodec.circeDecoder)(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => SearchMode_JsonCodec.circeDecoder(v.hcursor))
            countScope <- getField(jsonObject, "countScope").flatMap(v => decodeString(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            rankingLimit <- getField(jsonObject, "rankingLimit").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield SearchResult(hits,mode,countScope,total,rankingLimit,pending)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchResult]] = Lazy(SearchResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchResult] = LazyInstance.value
  }
}