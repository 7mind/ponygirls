import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class RawFileInfo(
    index: Int,
    path: String,
    sha256: String,
    bytes: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RawFileInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = RawFileInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RawFileInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RawFileInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RawFileInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RawFileInfo.baboonMinReaderVersions
  }
  
  object RawFileInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#RawFileInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RawFileInfo] = RawFileInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RawFileInfo] = RawFileInfo_UEBACodec.instance
  }
  
  object RawFileInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[RawFileInfo, BaboonJsonCodec[RawFileInfo]] {
    def encode(ctx: BaboonCodecContext, value: RawFileInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "index" -> Json.fromInt(value.index),
        "path" -> Json.fromString(value.path),
        "sha256" -> Json.fromString(value.sha256),
        "bytes" -> Json.fromString(value.bytes.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RawFileInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            index <- getField(jsonObject, "index").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            path <- getField(jsonObject, "path").flatMap(v => decodeString(v.hcursor))
            sha256 <- getField(jsonObject, "sha256").flatMap(v => decodeString(v.hcursor))
            bytes <- getField(jsonObject, "bytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield RawFileInfo(index,path,sha256,bytes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RawFileInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RawFileInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RawFileInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RawFileInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RawFileInfo]] = Lazy(RawFileInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RawFileInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RawFileInfo] = LazyInstance.value
  }
  
  
  object RawFileInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[RawFileInfo, BaboonBinCodec[RawFileInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RawFileInfo): Unit = {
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
              // index: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.index)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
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
              // bytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.bytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.index)
        BaboonBinTools.writeString(writer, value.path)
        BaboonBinTools.writeString(writer, value.sha256)
        writer.writeLong(value.bytes)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RawFileInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RawFileInfo(
            index = wire.readInt(),
            path = _root_.ponygirls.wire.Ueba.string(wire),
            sha256 = _root_.ponygirls.wire.Ueba.string(wire),
            bytes = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // path: #str
      // sha256: #str
      2
    }
  
    def baboonDomainVersion: String = RawFileInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RawFileInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RawFileInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RawFileInfo]] = Lazy(RawFileInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RawFileInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RawFileInfo] = LazyInstance.value
  }
}