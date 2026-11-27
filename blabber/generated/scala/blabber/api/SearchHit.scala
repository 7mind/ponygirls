import io.circe.Decoder.decodeDouble
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package blabber.api {
  final case class SearchHit(
    message: Message,
    chunkStart: Int,
    chunkEnd: Int,
    score: Double
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchHit.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchHit.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchHit.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchHit.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchHit.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchHit.baboonMinReaderVersions
  }
  
  object SearchHit {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#SearchHit"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchHit] = SearchHit_JsonCodec.instance
  }
  
  object SearchHit_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchHit, BaboonJsonCodec[SearchHit]] {
    def encode(ctx: BaboonCodecContext, value: SearchHit): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "message" -> Message_JsonCodec.instance.encode(ctx, value.message),
        "chunkStart" -> Json.fromInt(value.chunkStart),
        "chunkEnd" -> Json.fromInt(value.chunkEnd),
        "score" -> Json.fromDouble(value.score).get
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchHit] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            message <- getField(jsonObject, "message").flatMap(v => Message_JsonCodec.circeDecoder(v.hcursor))
            chunkStart <- getField(jsonObject, "chunkStart").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            chunkEnd <- getField(jsonObject, "chunkEnd").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            score <- getField(jsonObject, "score").flatMap(v => decodeDouble(v.hcursor))
          } yield SearchHit(message,chunkStart,chunkEnd,score)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchHit: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchHit.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchHit.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchHit.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchHit]] = Lazy(SearchHit_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchHit]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchHit] = LazyInstance.value
  }
}