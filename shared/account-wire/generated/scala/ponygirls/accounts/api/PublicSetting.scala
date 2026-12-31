import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class PublicSetting(
    name: String,
    value: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PublicSetting.baboonDomainVersion
    override def baboonDomainIdentifier: String = PublicSetting.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PublicSetting.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PublicSetting.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PublicSetting.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PublicSetting.baboonMinReaderVersions
  }
  
  object PublicSetting {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#PublicSetting"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PublicSetting] = PublicSetting_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PublicSetting] = PublicSetting_UEBACodec.instance
  }
  
  object PublicSetting_JsonCodec extends BaboonJsonCodec.BaseGenerated[PublicSetting, BaboonJsonCodec[PublicSetting]] {
    def encode(ctx: BaboonCodecContext, value: PublicSetting): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "name" -> Json.fromString(value.name),
        "value" -> Json.fromString(value.value)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PublicSetting] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            value <- getField(jsonObject, "value").flatMap(v => decodeString(v.hcursor))
          } yield PublicSetting(name,value)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PublicSetting: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PublicSetting.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PublicSetting.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PublicSetting.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PublicSetting]] = Lazy(PublicSetting_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PublicSetting]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PublicSetting] = LazyInstance.value
  }
  
  
  object PublicSetting_UEBACodec extends BaboonBinCodec.BaseGenerated[PublicSetting, BaboonBinCodec[PublicSetting]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PublicSetting): Unit = {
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
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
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
        BaboonBinTools.writeString(writer, value.name)
        BaboonBinTools.writeString(writer, value.value)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PublicSetting] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PublicSetting(
            name = _root_.ponygirls.wire.Ueba.string(wire),
            value = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // value: #str
      2
    }
  
    def baboonDomainVersion: String = PublicSetting.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PublicSetting.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PublicSetting.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PublicSetting]] = Lazy(PublicSetting_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PublicSetting]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PublicSetting] = LazyInstance.value
  }
}