import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class UploadPart(
    ordinal: Int,
    sha256: String,
    raw: String,
    messages: List[Message]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = UploadPart.baboonDomainVersion
    override def baboonDomainIdentifier: String = UploadPart.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = UploadPart.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = UploadPart.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = UploadPart.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = UploadPart.baboonMinReaderVersions
  }
  
  object UploadPart {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#UploadPart"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[UploadPart] = UploadPart_JsonCodec.instance
    def codecUeba: BaboonBinCodec[UploadPart] = UploadPart_UEBACodec.instance
  }
  
  object UploadPart_JsonCodec extends BaboonJsonCodec.BaseGenerated[UploadPart, BaboonJsonCodec[UploadPart]] {
    def encode(ctx: BaboonCodecContext, value: UploadPart): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ordinal" -> Json.fromInt(value.ordinal),
        "sha256" -> Json.fromString(value.sha256),
        "raw" -> Json.fromString(value.raw),
        "messages" -> Json.fromValues(value.messages.map(e => Message_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, UploadPart] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ordinal <- getField(jsonObject, "ordinal").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            sha256 <- getField(jsonObject, "sha256").flatMap(v => decodeString(v.hcursor))
            raw <- getField(jsonObject, "raw").flatMap(v => decodeString(v.hcursor))
            messages <- getField(jsonObject, "messages").flatMap(v => decodeList(Message_JsonCodec.circeDecoder)(v.hcursor))
          } yield UploadPart(ordinal,sha256,raw,messages)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to UploadPart: object expected"))
      }
    }
  
    def baboonDomainVersion: String = UploadPart.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadPart.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadPart.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[UploadPart]] = Lazy(UploadPart_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[UploadPart]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[UploadPart] = LazyInstance.value
  }
  
  
  object UploadPart_UEBACodec extends BaboonBinCodec.BaseGenerated[UploadPart, BaboonBinCodec[UploadPart]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: UploadPart): Unit = {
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
              // ordinal: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.ordinal)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
              // raw: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.raw)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // messages: #lst[chronicle.api/:#Message]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.messages.size)
              value.messages.foreach {
                i =>
                  Message_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.ordinal)
        BaboonBinTools.writeString(writer, value.sha256)
        BaboonBinTools.writeString(writer, value.raw)
        writer.writeInt(value.messages.size)
        value.messages.foreach {
          i =>
            Message_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, UploadPart] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          UploadPart(
            ordinal = wire.readInt(),
            sha256 = _root_.ponygirls.wire.Ueba.string(wire),
            raw = _root_.ponygirls.wire.Ueba.string(wire),
            messages = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Message_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // sha256: #str
      // raw: #str
      // messages: #lst[chronicle.api/:#Message]
      3
    }
  
    def baboonDomainVersion: String = UploadPart.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadPart.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadPart.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[UploadPart]] = Lazy(UploadPart_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[UploadPart]] = cachedLazyInstance
    override def instance: BaboonBinCodec[UploadPart] = LazyInstance.value
  }
}