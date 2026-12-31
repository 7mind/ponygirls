import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class Facet(
    value: String,
    count: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Facet.baboonDomainVersion
    override def baboonDomainIdentifier: String = Facet.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Facet.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Facet.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Facet.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Facet.baboonMinReaderVersions
  }
  
  object Facet {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#Facet"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Facet] = Facet_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Facet] = Facet_UEBACodec.instance
  }
  
  object Facet_JsonCodec extends BaboonJsonCodec.BaseGenerated[Facet, BaboonJsonCodec[Facet]] {
    def encode(ctx: BaboonCodecContext, value: Facet): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "value" -> Json.fromString(value.value),
        "count" -> Json.fromInt(value.count)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Facet] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            value <- getField(jsonObject, "value").flatMap(v => decodeString(v.hcursor))
            count <- getField(jsonObject, "count").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield Facet(value,count)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Facet: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Facet.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Facet.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Facet.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Facet]] = Lazy(Facet_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Facet]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Facet] = LazyInstance.value
  }
  
  
  object Facet_UEBACodec extends BaboonBinCodec.BaseGenerated[Facet, BaboonBinCodec[Facet]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Facet): Unit = {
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
              // value: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.value)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // count: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.count)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.value)
        writer.writeInt(value.count)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Facet] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Facet(
            value = _root_.ponygirls.wire.Ueba.string(wire),
            count = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // value: #str
      1
    }
  
    def baboonDomainVersion: String = Facet.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Facet.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Facet.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Facet]] = Lazy(Facet_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Facet]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Facet] = LazyInstance.value
  }
}