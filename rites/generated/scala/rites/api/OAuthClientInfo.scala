import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class OAuthClientInfo(
    id: String,
    forge: ForgeKind,
    host: String,
    label: String,
    expiryLeadSeconds: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = OAuthClientInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = OAuthClientInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = OAuthClientInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = OAuthClientInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = OAuthClientInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = OAuthClientInfo.baboonMinReaderVersions
  }
  
  object OAuthClientInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#OAuthClientInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[OAuthClientInfo] = OAuthClientInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[OAuthClientInfo] = OAuthClientInfo_UEBACodec.instance
  }
  
  object OAuthClientInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[OAuthClientInfo, BaboonJsonCodec[OAuthClientInfo]] {
    def encode(ctx: BaboonCodecContext, value: OAuthClientInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "forge" -> ForgeKind_JsonCodec.instance.encode(ctx, value.forge),
        "host" -> Json.fromString(value.host),
        "label" -> Json.fromString(value.label),
        "expiryLeadSeconds" -> Json.fromInt(value.expiryLeadSeconds)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, OAuthClientInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            forge <- getField(jsonObject, "forge").flatMap(v => ForgeKind_JsonCodec.circeDecoder(v.hcursor))
            host <- getField(jsonObject, "host").flatMap(v => decodeString(v.hcursor))
            label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
            expiryLeadSeconds <- getField(jsonObject, "expiryLeadSeconds").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield OAuthClientInfo(id,forge,host,label,expiryLeadSeconds)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to OAuthClientInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = OAuthClientInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OAuthClientInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OAuthClientInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[OAuthClientInfo]] = Lazy(OAuthClientInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[OAuthClientInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[OAuthClientInfo] = LazyInstance.value
  }
  
  
  object OAuthClientInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[OAuthClientInfo, BaboonBinCodec[OAuthClientInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: OAuthClientInfo): Unit = {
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
              // forge: rites.api/:#ForgeKind
              val before = writeMemoryStream.size()
              ForgeKind_UEBACodec.instance.encode(ctx, fakeWriter, value.forge)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // host: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.host)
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
            {
              // expiryLeadSeconds: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.expiryLeadSeconds)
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
        BaboonBinTools.writeString(writer, value.id)
        ForgeKind_UEBACodec.instance.encode(ctx, writer, value.forge)
        BaboonBinTools.writeString(writer, value.host)
        BaboonBinTools.writeString(writer, value.label)
        writer.writeInt(value.expiryLeadSeconds)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, OAuthClientInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          OAuthClientInfo(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            forge = ForgeKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            host = _root_.ponygirls.wire.Ueba.string(wire),
            label = _root_.ponygirls.wire.Ueba.string(wire),
            expiryLeadSeconds = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // host: #str
      // label: #str
      3
    }
  
    def baboonDomainVersion: String = OAuthClientInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OAuthClientInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OAuthClientInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[OAuthClientInfo]] = Lazy(OAuthClientInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[OAuthClientInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[OAuthClientInfo] = LazyInstance.value
  }
}