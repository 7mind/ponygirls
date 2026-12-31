import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class PassageSourceSpan(
    messageId: String,
    messagePosition: Int,
    start: Int,
    `end`: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PassageSourceSpan.baboonDomainVersion
    override def baboonDomainIdentifier: String = PassageSourceSpan.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PassageSourceSpan.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PassageSourceSpan.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PassageSourceSpan.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PassageSourceSpan.baboonMinReaderVersions
  }
  
  object PassageSourceSpan {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#PassageSourceSpan"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PassageSourceSpan] = PassageSourceSpan_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PassageSourceSpan] = PassageSourceSpan_UEBACodec.instance
  }
  
  object PassageSourceSpan_JsonCodec extends BaboonJsonCodec.BaseGenerated[PassageSourceSpan, BaboonJsonCodec[PassageSourceSpan]] {
    def encode(ctx: BaboonCodecContext, value: PassageSourceSpan): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "messageId" -> Json.fromString(value.messageId),
        "messagePosition" -> Json.fromInt(value.messagePosition),
        "start" -> Json.fromInt(value.start),
        "end" -> Json.fromInt(value.`end`)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PassageSourceSpan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            messageId <- getField(jsonObject, "messageId").flatMap(v => decodeString(v.hcursor))
            messagePosition <- getField(jsonObject, "messagePosition").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            start <- getField(jsonObject, "start").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            `end` <- getField(jsonObject, "end").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield PassageSourceSpan(messageId,messagePosition,start,`end`)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PassageSourceSpan: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PassageSourceSpan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassageSourceSpan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassageSourceSpan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PassageSourceSpan]] = Lazy(PassageSourceSpan_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PassageSourceSpan]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PassageSourceSpan] = LazyInstance.value
  }
  
  
  object PassageSourceSpan_UEBACodec extends BaboonBinCodec.BaseGenerated[PassageSourceSpan, BaboonBinCodec[PassageSourceSpan]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PassageSourceSpan): Unit = {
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
              // messageId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.messageId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // messagePosition: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.messagePosition)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // start: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.start)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // end: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.`end`)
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
        BaboonBinTools.writeString(writer, value.messageId)
        writer.writeInt(value.messagePosition)
        writer.writeInt(value.start)
        writer.writeInt(value.`end`)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PassageSourceSpan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PassageSourceSpan(
            messageId = _root_.ponygirls.wire.Ueba.string(wire),
            messagePosition = wire.readInt(),
            start = wire.readInt(),
            `end` = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // messageId: #str
      1
    }
  
    def baboonDomainVersion: String = PassageSourceSpan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassageSourceSpan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassageSourceSpan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PassageSourceSpan]] = Lazy(PassageSourceSpan_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PassageSourceSpan]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PassageSourceSpan] = LazyInstance.value
  }
}