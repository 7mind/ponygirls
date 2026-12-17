import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package reins.api {
  final case class Item(
    summary: Summary,
    title: String,
    context: String,
    sessionId: String,
    blocker: Option[String],
    content: Content,
    activity: List[Activity],
    nextActivityOffset: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Item.baboonDomainVersion
    override def baboonDomainIdentifier: String = Item.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Item.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Item.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Item.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Item.baboonMinReaderVersions
  }
  
  object Item {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Item"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Item] = Item_JsonCodec.instance
  }
  
  object Item_JsonCodec extends BaboonJsonCodec.BaseGenerated[Item, BaboonJsonCodec[Item]] {
    def encode(ctx: BaboonCodecContext, value: Item): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "summary" -> Summary_JsonCodec.instance.encode(ctx, value.summary),
        "title" -> Json.fromString(value.title),
        "context" -> Json.fromString(value.context),
        "sessionId" -> Json.fromString(value.sessionId),
        "blocker" -> value.blocker.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "content" -> Content_JsonCodec.instance.encode(ctx, value.content),
        "activity" -> Json.fromValues(value.activity.map(e => Activity_JsonCodec.instance.encode(ctx, e))),
        "nextActivityOffset" -> value.nextActivityOffset.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Item] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            summary <- getField(jsonObject, "summary").flatMap(v => Summary_JsonCodec.circeDecoder(v.hcursor))
            title <- getField(jsonObject, "title").flatMap(v => decodeString(v.hcursor))
            context <- getField(jsonObject, "context").flatMap(v => decodeString(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeString(v.hcursor))
            blocker <- getField(jsonObject, "blocker").flatMap(v => decodeOption(decodeString)(v.hcursor))
            content <- getField(jsonObject, "content").flatMap(v => Content_JsonCodec.circeDecoder(v.hcursor))
            activity <- getField(jsonObject, "activity").flatMap(v => decodeList(Activity_JsonCodec.circeDecoder)(v.hcursor))
            nextActivityOffset <- getField(jsonObject, "nextActivityOffset").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield Item(summary,title,context,sessionId,blocker,content,activity,nextActivityOffset)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Item: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Item.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Item.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Item.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Item]] = Lazy(Item_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Item]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Item] = LazyInstance.value
  }
}