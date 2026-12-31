import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Adoption(
    id: String,
    source: String,
    at: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Adoption.baboonDomainVersion
    override def baboonDomainIdentifier: String = Adoption.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Adoption.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Adoption.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Adoption.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Adoption.baboonMinReaderVersions
  }
  
  object Adoption {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Adoption"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Adoption] = Adoption_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Adoption] = Adoption_UEBACodec.instance
  }
  
  object Adoption_JsonCodec extends BaboonJsonCodec.BaseGenerated[Adoption, BaboonJsonCodec[Adoption]] {
    def encode(ctx: BaboonCodecContext, value: Adoption): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "source" -> Json.fromString(value.source),
        "at" -> Json.fromString(value.at)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Adoption] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => decodeString(v.hcursor))
            at <- getField(jsonObject, "at").flatMap(v => decodeString(v.hcursor))
          } yield Adoption(id,source,at)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Adoption: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Adoption.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Adoption.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Adoption.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Adoption]] = Lazy(Adoption_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Adoption]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Adoption] = LazyInstance.value
  }
  
  
  object Adoption_UEBACodec extends BaboonBinCodec.BaseGenerated[Adoption, BaboonBinCodec[Adoption]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Adoption): Unit = {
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
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // source: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // at: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.at)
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
        BaboonBinTools.writeString(writer, value.id)
        BaboonBinTools.writeString(writer, value.source)
        BaboonBinTools.writeString(writer, value.at)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Adoption] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Adoption(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            source = _root_.ponygirls.wire.Ueba.string(wire),
            at = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // source: #str
      // at: #str
      3
    }
  
    def baboonDomainVersion: String = Adoption.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Adoption.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Adoption.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Adoption]] = Lazy(Adoption_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Adoption]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Adoption] = LazyInstance.value
  }
}