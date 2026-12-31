import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class VersionInfo(
    current: String,
    minimum: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = VersionInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = VersionInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = VersionInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = VersionInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = VersionInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = VersionInfo.baboonMinReaderVersions
  }
  
  object VersionInfo {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#VersionInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[VersionInfo] = VersionInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[VersionInfo] = VersionInfo_UEBACodec.instance
  }
  
  object VersionInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[VersionInfo, BaboonJsonCodec[VersionInfo]] {
    def encode(ctx: BaboonCodecContext, value: VersionInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "current" -> Json.fromString(value.current),
        "minimum" -> Json.fromString(value.minimum)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, VersionInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            current <- getField(jsonObject, "current").flatMap(v => decodeString(v.hcursor))
            minimum <- getField(jsonObject, "minimum").flatMap(v => decodeString(v.hcursor))
          } yield VersionInfo(current,minimum)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to VersionInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = VersionInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = VersionInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = VersionInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[VersionInfo]] = Lazy(VersionInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[VersionInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[VersionInfo] = LazyInstance.value
  }
  
  
  object VersionInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[VersionInfo, BaboonBinCodec[VersionInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: VersionInfo): Unit = {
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
              // current: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.current)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // minimum: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.minimum)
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
        BaboonBinTools.writeString(writer, value.current)
        BaboonBinTools.writeString(writer, value.minimum)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, VersionInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          VersionInfo(
            current = _root_.ponygirls.wire.Ueba.string(wire),
            minimum = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // current: #str
      // minimum: #str
      2
    }
  
    def baboonDomainVersion: String = VersionInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = VersionInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = VersionInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[VersionInfo]] = Lazy(VersionInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[VersionInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[VersionInfo] = LazyInstance.value
  }
}