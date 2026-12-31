import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class Item(
    key: String,
    revision: Int,
    document: DocumentPayload,
    metadata: Metadata
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Item.baboonDomainVersion
    override def baboonDomainIdentifier: String = Item.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Item.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Item.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Item.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Item.baboonMinReaderVersions
  }
  
  object Item {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#Item"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Item] = Item_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Item] = Item_UEBACodec.instance
  }
  
  object Item_JsonCodec extends BaboonJsonCodec.BaseGenerated[Item, BaboonJsonCodec[Item]] {
    def encode(ctx: BaboonCodecContext, value: Item): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "key" -> Json.fromString(value.key),
        "revision" -> Json.fromInt(value.revision),
        "document" -> DocumentPayload_JsonCodec.instance.encode(ctx, value.document),
        "metadata" -> Metadata_JsonCodec.instance.encode(ctx, value.metadata)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Item] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            key <- getField(jsonObject, "key").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            document <- getField(jsonObject, "document").flatMap(v => DocumentPayload_JsonCodec.circeDecoder(v.hcursor))
            metadata <- getField(jsonObject, "metadata").flatMap(v => Metadata_JsonCodec.circeDecoder(v.hcursor))
          } yield Item(key,revision,document,metadata)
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
  
  
  object Item_UEBACodec extends BaboonBinCodec.BaseGenerated[Item, BaboonBinCodec[Item]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Item): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      var header: Byte = 0b0000000;
      
      if (ctx.useIndices) {
        header = (header | 0b0000001).toByte
        writer.writeByte(header.toInt)
        val writeMemoryStream = new ByteArrayOutputStream()
        try  {
          val fakeWriter = new LEDataOutputStream(writeMemoryStream)
          try {
            {
              // key: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.key)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // document: haystack.api/:#DocumentPayload
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              DocumentPayload_UEBACodec.instance.encode(ctx, fakeWriter, value.document)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // metadata: haystack.api/:#Metadata
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Metadata_UEBACodec.instance.encode(ctx, fakeWriter, value.metadata)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
          } finally {
            fakeWriter.close()
          }
          writeMemoryStream.flush()
          writer.write(writeMemoryStream.toByteArray)
        } finally {
            writeMemoryStream.close()
        }
      } else {
        writer.writeByte(header.toInt)
        BaboonBinTools.writeString(writer, value.key)
        writer.writeInt(value.revision)
        DocumentPayload_UEBACodec.instance.encode(ctx, writer, value.document)
        Metadata_UEBACodec.instance.encode(ctx, writer, value.metadata)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Item] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Item(
            key = _root_.ponygirls.wire.Ueba.string(wire),
            revision = wire.readInt(),
            document = DocumentPayload_UEBACodec.instance.decode(ctx, wire).toTry.get,
            metadata = Metadata_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // key: #str
      // document: haystack.api/:#DocumentPayload
      // metadata: haystack.api/:#Metadata
      3
    }
  
    def baboonDomainVersion: String = Item.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Item.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Item.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Item]] = Lazy(Item_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Item]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Item] = LazyInstance.value
  }
}