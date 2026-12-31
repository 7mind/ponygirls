import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Provider(
    name: String,
    label: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Provider.baboonDomainVersion
    override def baboonDomainIdentifier: String = Provider.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Provider.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Provider.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Provider.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Provider.baboonMinReaderVersions
  }
  
  object Provider {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Provider"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Provider] = Provider_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Provider] = Provider_UEBACodec.instance
  }
  
  object Provider_JsonCodec extends BaboonJsonCodec.BaseGenerated[Provider, BaboonJsonCodec[Provider]] {
    def encode(ctx: BaboonCodecContext, value: Provider): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "name" -> Json.fromString(value.name),
        "label" -> Json.fromString(value.label)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Provider] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
          } yield Provider(name,label)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Provider: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Provider.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Provider.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Provider.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Provider]] = Lazy(Provider_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Provider]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Provider] = LazyInstance.value
  }
  
  
  object Provider_UEBACodec extends BaboonBinCodec.BaseGenerated[Provider, BaboonBinCodec[Provider]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Provider): Unit = {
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
              // label: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.label)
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
        BaboonBinTools.writeString(writer, value.label)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Provider] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Provider(
            name = _root_.ponygirls.wire.Ueba.string(wire),
            label = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // label: #str
      2
    }
  
    def baboonDomainVersion: String = Provider.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Provider.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Provider.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Provider]] = Lazy(Provider_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Provider]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Provider] = LazyInstance.value
  }
}