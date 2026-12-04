import io.circe.Decoder.{decodeList, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package manure.api {
  final case class EditPage(
    edits: List[Edit],
    nextBefore: Option[Long]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = EditPage.baboonDomainVersion
    override def baboonDomainIdentifier: String = EditPage.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = EditPage.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = EditPage.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = EditPage.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = EditPage.baboonMinReaderVersions
  }
  
  object EditPage {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#EditPage"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[EditPage] = EditPage_JsonCodec.instance
  }
  
  object EditPage_JsonCodec extends BaboonJsonCodec.BaseGenerated[EditPage, BaboonJsonCodec[EditPage]] {
    def encode(ctx: BaboonCodecContext, value: EditPage): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "edits" -> Json.fromValues(value.edits.map(e => Edit_JsonCodec.instance.encode(ctx, e))),
        "nextBefore" -> value.nextBefore.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, EditPage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            edits <- getField(jsonObject, "edits").flatMap(v => decodeList(Edit_JsonCodec.circeDecoder)(v.hcursor))
            nextBefore <- getField(jsonObject, "nextBefore").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
          } yield EditPage(edits,nextBefore)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to EditPage: object expected"))
      }
    }
  
    def baboonDomainVersion: String = EditPage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = EditPage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = EditPage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[EditPage]] = Lazy(EditPage_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[EditPage]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[EditPage] = LazyInstance.value
  }
}