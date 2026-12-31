import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.tools {
  final case class ToolImage(
    base64: String,
    mimeType: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ToolImage.baboonDomainVersion
    override def baboonDomainIdentifier: String = ToolImage.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ToolImage.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ToolImage.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ToolImage.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ToolImage.baboonMinReaderVersions
  }
  
  object ToolImage {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#ToolImage"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ToolImage] = ToolImage_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ToolImage] = ToolImage_UEBACodec.instance
  }
  
  object ToolImage_JsonCodec extends BaboonJsonCodec.BaseGenerated[ToolImage, BaboonJsonCodec[ToolImage]] {
    def encode(ctx: BaboonCodecContext, value: ToolImage): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "base64" -> Json.fromString(value.base64),
        "mimeType" -> Json.fromString(value.mimeType)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolImage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            base64 <- getField(jsonObject, "base64").flatMap(v => decodeString(v.hcursor))
            mimeType <- getField(jsonObject, "mimeType").flatMap(v => decodeString(v.hcursor))
          } yield ToolImage(base64,mimeType)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ToolImage: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ToolImage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolImage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolImage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolImage]] = Lazy(ToolImage_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolImage]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ToolImage] = LazyInstance.value
  }
  
  
  object ToolImage_UEBACodec extends BaboonBinCodec.BaseGenerated[ToolImage, BaboonBinCodec[ToolImage]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolImage): Unit = {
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
              // base64: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.base64)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // mimeType: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.mimeType)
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
        BaboonBinTools.writeString(writer, value.base64)
        BaboonBinTools.writeString(writer, value.mimeType)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolImage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ToolImage(
            base64 = _root_.ponygirls.wire.Ueba.string(wire),
            mimeType = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // base64: #str
      // mimeType: #str
      2
    }
  
    def baboonDomainVersion: String = ToolImage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolImage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolImage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolImage]] = Lazy(ToolImage_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ToolImage]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ToolImage] = LazyInstance.value
  }
}