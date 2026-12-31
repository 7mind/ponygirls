import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class VersionInfo(
    current: String,
    minimum: String,
    supported: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = VersionInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = VersionInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = VersionInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = VersionInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = VersionInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = VersionInfo.baboonMinReaderVersions
  }
  
  object VersionInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#VersionInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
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
        "minimum" -> Json.fromString(value.minimum),
        "supported" -> Json.fromValues(value.supported.map(e => Json.fromString(e)))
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
            supported <- getField(jsonObject, "supported").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield VersionInfo(current,minimum,supported)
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
            {
              // supported: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.supported.size)
              value.supported.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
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
        writer.writeInt(value.supported.size)
        value.supported.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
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
            minimum = _root_.ponygirls.wire.Ueba.string(wire),
            supported = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // current: #str
      // minimum: #str
      // supported: #lst[#str]
      3
    }
  
    def baboonDomainVersion: String = VersionInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = VersionInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = VersionInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[VersionInfo]] = Lazy(VersionInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[VersionInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[VersionInfo] = LazyInstance.value
  }
}