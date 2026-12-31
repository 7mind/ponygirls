import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class ValueEntry(
    key: String,
    json: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ValueEntry.baboonDomainVersion
    override def baboonDomainIdentifier: String = ValueEntry.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ValueEntry.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ValueEntry.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ValueEntry.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ValueEntry.baboonMinReaderVersions
  }
  
  object ValueEntry {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ValueEntry"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ValueEntry] = ValueEntry_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ValueEntry] = ValueEntry_UEBACodec.instance
  }
  
  object ValueEntry_JsonCodec extends BaboonJsonCodec.BaseGenerated[ValueEntry, BaboonJsonCodec[ValueEntry]] {
    def encode(ctx: BaboonCodecContext, value: ValueEntry): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "key" -> Json.fromString(value.key),
        "json" -> Json.fromString(value.json)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ValueEntry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            key <- getField(jsonObject, "key").flatMap(v => decodeString(v.hcursor))
            json <- getField(jsonObject, "json").flatMap(v => decodeString(v.hcursor))
          } yield ValueEntry(key,json)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ValueEntry: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ValueEntry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ValueEntry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ValueEntry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ValueEntry]] = Lazy(ValueEntry_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ValueEntry]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ValueEntry] = LazyInstance.value
  }
  
  
  object ValueEntry_UEBACodec extends BaboonBinCodec.BaseGenerated[ValueEntry, BaboonBinCodec[ValueEntry]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ValueEntry): Unit = {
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
              // json: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.json)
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
        BaboonBinTools.writeString(writer, value.json)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ValueEntry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ValueEntry(
            key = _root_.ponygirls.wire.Ueba.string(wire),
            json = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // key: #str
      // json: #str
      2
    }
  
    def baboonDomainVersion: String = ValueEntry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ValueEntry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ValueEntry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ValueEntry]] = Lazy(ValueEntry_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ValueEntry]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ValueEntry] = LazyInstance.value
  }
}