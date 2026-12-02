import io.circe.Decoder.{decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}
import java.util.UUID

package chronicle.api {
  final case class SearchScope(
    sessionIds: List[UUID],
    producerSessionIds: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchScope.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchScope.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchScope.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchScope.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchScope.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchScope.baboonMinReaderVersions
  }
  
  object SearchScope {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#SearchScope"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchScope] = SearchScope_JsonCodec.instance
  }
  
  object SearchScope_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchScope, BaboonJsonCodec[SearchScope]] {
    def encode(ctx: BaboonCodecContext, value: SearchScope): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sessionIds" -> Json.fromValues(value.sessionIds.map(e => Json.fromString(e.toString()))),
        "producerSessionIds" -> Json.fromValues(value.producerSessionIds.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sessionIds <- getField(jsonObject, "sessionIds").flatMap(v => decodeList(decodeUUID)(v.hcursor))
            producerSessionIds <- getField(jsonObject, "producerSessionIds").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield SearchScope(sessionIds,producerSessionIds)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchScope: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchScope.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchScope.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchScope.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchScope]] = Lazy(SearchScope_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchScope]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchScope] = LazyInstance.value
  }
}