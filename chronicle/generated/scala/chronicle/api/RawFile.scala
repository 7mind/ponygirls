import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class RawFile(
    path: String,
    sha256: String,
    content: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RawFile.baboonDomainVersion
    override def baboonDomainIdentifier: String = RawFile.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RawFile.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RawFile.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RawFile.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RawFile.baboonMinReaderVersions
  }
  
  object RawFile {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#RawFile"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RawFile] = RawFile_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RawFile] = RawFile_UEBACodec.instance
  }
  
  object RawFile_JsonCodec extends BaboonJsonCodec.BaseGenerated[RawFile, BaboonJsonCodec[RawFile]] {
    def encode(ctx: BaboonCodecContext, value: RawFile): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "path" -> Json.fromString(value.path),
        "sha256" -> Json.fromString(value.sha256),
        "content" -> Json.fromString(value.content)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RawFile] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            path <- getField(jsonObject, "path").flatMap(v => decodeString(v.hcursor))
            sha256 <- getField(jsonObject, "sha256").flatMap(v => decodeString(v.hcursor))
            content <- getField(jsonObject, "content").flatMap(v => decodeString(v.hcursor))
          } yield RawFile(path,sha256,content)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RawFile: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RawFile.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RawFile.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RawFile.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RawFile]] = Lazy(RawFile_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RawFile]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RawFile] = LazyInstance.value
  }
  
  
  object RawFile_UEBACodec extends BaboonBinCodec.BaseGenerated[RawFile, BaboonBinCodec[RawFile]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RawFile): Unit = {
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
              // path: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.path)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sha256: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sha256)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // content: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.content)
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
        BaboonBinTools.writeString(writer, value.path)
        BaboonBinTools.writeString(writer, value.sha256)
        BaboonBinTools.writeString(writer, value.content)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RawFile] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RawFile(
            path = _root_.ponygirls.wire.Ueba.string(wire),
            sha256 = _root_.ponygirls.wire.Ueba.string(wire),
            content = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // path: #str
      // sha256: #str
      // content: #str
      3
    }
  
    def baboonDomainVersion: String = RawFile.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RawFile.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RawFile.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RawFile]] = Lazy(RawFile_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RawFile]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RawFile] = LazyInstance.value
  }
}