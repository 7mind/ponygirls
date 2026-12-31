import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package manure.api {
  final case class ContentEnvelope(
    requestId: UUID,
    apiVersion: String,
    command: ContentCommand
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ContentEnvelope.baboonDomainVersion
    override def baboonDomainIdentifier: String = ContentEnvelope.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ContentEnvelope.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ContentEnvelope.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ContentEnvelope.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ContentEnvelope.baboonMinReaderVersions
  }
  
  object ContentEnvelope {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ContentEnvelope"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ContentEnvelope] = ContentEnvelope_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ContentEnvelope] = ContentEnvelope_UEBACodec.instance
  }
  
  object ContentEnvelope_JsonCodec extends BaboonJsonCodec.BaseGenerated[ContentEnvelope, BaboonJsonCodec[ContentEnvelope]] {
    def encode(ctx: BaboonCodecContext, value: ContentEnvelope): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "apiVersion" -> Json.fromString(value.apiVersion),
        "command" -> ContentCommand_JsonCodec.instance.encode(ctx, value.command)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentEnvelope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            apiVersion <- getField(jsonObject, "apiVersion").flatMap(v => decodeString(v.hcursor))
            command <- getField(jsonObject, "command").flatMap(v => ContentCommand_JsonCodec.circeDecoder(v.hcursor))
          } yield ContentEnvelope(requestId,apiVersion,command)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ContentEnvelope: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ContentEnvelope.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContentEnvelope.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContentEnvelope.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentEnvelope]] = Lazy(ContentEnvelope_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentEnvelope]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ContentEnvelope] = LazyInstance.value
  }
  
  
  object ContentEnvelope_UEBACodec extends BaboonBinCodec.BaseGenerated[ContentEnvelope, BaboonBinCodec[ContentEnvelope]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentEnvelope): Unit = {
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // apiVersion: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.apiVersion)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // command: manure.api/:#ContentCommand
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ContentCommand_UEBACodec.instance.encode(ctx, fakeWriter, value.command)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeString(writer, value.apiVersion)
        ContentCommand_UEBACodec.instance.encode(ctx, writer, value.command)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentEnvelope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ContentEnvelope(
            requestId = BaboonBinTools.readUid(wire),
            apiVersion = _root_.ponygirls.wire.Ueba.string(wire),
            command = ContentCommand_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // apiVersion: #str
      // command: manure.api/:#ContentCommand
      2
    }
  
    def baboonDomainVersion: String = ContentEnvelope.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContentEnvelope.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContentEnvelope.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentEnvelope]] = Lazy(ContentEnvelope_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ContentEnvelope]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ContentEnvelope] = LazyInstance.value
  }
}