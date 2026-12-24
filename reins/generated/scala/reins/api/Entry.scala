import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

package reins.api {
  final case class Entry(
    at: String,
    kind: EntryKind,
    label: String,
    text: String,
    cut: Boolean,
    failed: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Entry.baboonDomainVersion
    override def baboonDomainIdentifier: String = Entry.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Entry.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Entry.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Entry.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Entry.baboonMinReaderVersions
  }
  
  object Entry {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Entry"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Entry] = Entry_JsonCodec.instance
  }
  
  object Entry_JsonCodec extends BaboonJsonCodec.BaseGenerated[Entry, BaboonJsonCodec[Entry]] {
    def encode(ctx: BaboonCodecContext, value: Entry): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "at" -> Json.fromString(value.at),
        "kind" -> EntryKind_JsonCodec.instance.encode(ctx, value.kind),
        "label" -> Json.fromString(value.label),
        "text" -> Json.fromString(value.text),
        "cut" -> Json.fromBoolean(value.cut),
        "failed" -> Json.fromBoolean(value.failed)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Entry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            at <- getField(jsonObject, "at").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => EntryKind_JsonCodec.circeDecoder(v.hcursor))
            label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            cut <- getField(jsonObject, "cut").flatMap(v => decodeBoolean(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => decodeBoolean(v.hcursor))
          } yield Entry(at,kind,label,text,cut,failed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Entry: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Entry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Entry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Entry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Entry]] = Lazy(Entry_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Entry]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Entry] = LazyInstance.value
  }
}