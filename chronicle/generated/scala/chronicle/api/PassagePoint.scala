import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class PassagePoint(
    messageId: String,
    messagePosition: Int,
    byteOffset: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PassagePoint.baboonDomainVersion
    override def baboonDomainIdentifier: String = PassagePoint.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PassagePoint.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PassagePoint.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PassagePoint.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PassagePoint.baboonMinReaderVersions
  }
  
  object PassagePoint {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#PassagePoint"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PassagePoint] = PassagePoint_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PassagePoint] = PassagePoint_UEBACodec.instance
  }
  
  object PassagePoint_JsonCodec extends BaboonJsonCodec.BaseGenerated[PassagePoint, BaboonJsonCodec[PassagePoint]] {
    def encode(ctx: BaboonCodecContext, value: PassagePoint): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "messageId" -> Json.fromString(value.messageId),
        "messagePosition" -> Json.fromInt(value.messagePosition),
        "byteOffset" -> Json.fromInt(value.byteOffset)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PassagePoint] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            messageId <- getField(jsonObject, "messageId").flatMap(v => decodeString(v.hcursor))
            messagePosition <- getField(jsonObject, "messagePosition").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            byteOffset <- getField(jsonObject, "byteOffset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield PassagePoint(messageId,messagePosition,byteOffset)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PassagePoint: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PassagePoint.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassagePoint.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassagePoint.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PassagePoint]] = Lazy(PassagePoint_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PassagePoint]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PassagePoint] = LazyInstance.value
  }
  
  
  object PassagePoint_UEBACodec extends BaboonBinCodec.BaseGenerated[PassagePoint, BaboonBinCodec[PassagePoint]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PassagePoint): Unit = {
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
              // byteOffset: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.byteOffset)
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
        writer.writeInt(value.byteOffset)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PassagePoint] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PassagePoint(
            messageId = _root_.ponygirls.wire.Ueba.string(wire),
            messagePosition = wire.readInt(),
            byteOffset = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // messageId: #str
      1
    }
  
    def baboonDomainVersion: String = PassagePoint.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassagePoint.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassagePoint.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PassagePoint]] = Lazy(PassagePoint_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PassagePoint]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PassagePoint] = LazyInstance.value
  }
}