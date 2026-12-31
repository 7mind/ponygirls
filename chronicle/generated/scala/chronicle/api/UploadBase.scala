import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class UploadBase(
    digest: String,
    rawBytes: Long,
    messageCount: Int,
    messageChain: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = UploadBase.baboonDomainVersion
    override def baboonDomainIdentifier: String = UploadBase.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = UploadBase.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = UploadBase.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = UploadBase.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = UploadBase.baboonMinReaderVersions
  }
  
  object UploadBase {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#UploadBase"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[UploadBase] = UploadBase_JsonCodec.instance
    def codecUeba: BaboonBinCodec[UploadBase] = UploadBase_UEBACodec.instance
  }
  
  object UploadBase_JsonCodec extends BaboonJsonCodec.BaseGenerated[UploadBase, BaboonJsonCodec[UploadBase]] {
    def encode(ctx: BaboonCodecContext, value: UploadBase): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "digest" -> Json.fromString(value.digest),
        "rawBytes" -> Json.fromString(value.rawBytes.toString),
        "messageCount" -> Json.fromInt(value.messageCount),
        "messageChain" -> Json.fromString(value.messageChain)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, UploadBase] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
            rawBytes <- getField(jsonObject, "rawBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            messageCount <- getField(jsonObject, "messageCount").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            messageChain <- getField(jsonObject, "messageChain").flatMap(v => decodeString(v.hcursor))
          } yield UploadBase(digest,rawBytes,messageCount,messageChain)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to UploadBase: object expected"))
      }
    }
  
    def baboonDomainVersion: String = UploadBase.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadBase.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadBase.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[UploadBase]] = Lazy(UploadBase_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[UploadBase]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[UploadBase] = LazyInstance.value
  }
  
  
  object UploadBase_UEBACodec extends BaboonBinCodec.BaseGenerated[UploadBase, BaboonBinCodec[UploadBase]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: UploadBase): Unit = {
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
              // digest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.digest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rawBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.rawBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // messageCount: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.messageCount)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // messageChain: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.messageChain)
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
        BaboonBinTools.writeString(writer, value.digest)
        writer.writeLong(value.rawBytes)
        writer.writeInt(value.messageCount)
        BaboonBinTools.writeString(writer, value.messageChain)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, UploadBase] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          UploadBase(
            digest = _root_.ponygirls.wire.Ueba.string(wire),
            rawBytes = wire.readLong(),
            messageCount = wire.readInt(),
            messageChain = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // digest: #str
      // messageChain: #str
      2
    }
  
    def baboonDomainVersion: String = UploadBase.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadBase.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadBase.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[UploadBase]] = Lazy(UploadBase_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[UploadBase]] = cachedLazyInstance
    override def instance: BaboonBinCodec[UploadBase] = LazyInstance.value
  }
}