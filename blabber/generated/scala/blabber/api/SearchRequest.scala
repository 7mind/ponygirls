import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class SearchRequest(
    query: String,
    mode: SearchMode,
    room: Option[String],
    direct: Option[Boolean],
    sender: Option[String],
    includeArchived: Boolean,
    othersDirect: Boolean,
    offset: Int,
    limit: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchRequest.baboonMinReaderVersions
  }
  
  object SearchRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#SearchRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchRequest] = SearchRequest_JsonCodec.instance
  }
  
  object SearchRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchRequest, BaboonJsonCodec[SearchRequest]] {
    def encode(ctx: BaboonCodecContext, value: SearchRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "query" -> Json.fromString(value.query),
        "mode" -> SearchMode_JsonCodec.instance.encode(ctx, value.mode),
        "room" -> value.room.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "direct" -> value.direct.map(v => Json.fromBoolean(v)).getOrElse(Json.Null),
        "sender" -> value.sender.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "includeArchived" -> Json.fromBoolean(value.includeArchived),
        "othersDirect" -> Json.fromBoolean(value.othersDirect),
        "offset" -> Json.fromInt(value.offset),
        "limit" -> Json.fromInt(value.limit)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            query <- getField(jsonObject, "query").flatMap(v => decodeString(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => SearchMode_JsonCodec.circeDecoder(v.hcursor))
            room <- getField(jsonObject, "room").flatMap(v => decodeOption(decodeString)(v.hcursor))
            direct <- getField(jsonObject, "direct").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
            sender <- getField(jsonObject, "sender").flatMap(v => decodeOption(decodeString)(v.hcursor))
            includeArchived <- getField(jsonObject, "includeArchived").flatMap(v => decodeBoolean(v.hcursor))
            othersDirect <- getField(jsonObject, "othersDirect").flatMap(v => decodeBoolean(v.hcursor))
            offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield SearchRequest(query,mode,room,direct,sender,includeArchived,othersDirect,offset,limit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchRequest]] = Lazy(SearchRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchRequest] = LazyInstance.value
  }
}