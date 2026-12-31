import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ContextExcerpt(
    source: PassageSourceSpan,
    role: String,
    text: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ContextExcerpt.baboonDomainVersion
    override def baboonDomainIdentifier: String = ContextExcerpt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ContextExcerpt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ContextExcerpt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ContextExcerpt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ContextExcerpt.baboonMinReaderVersions
  }
  
  object ContextExcerpt {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ContextExcerpt"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ContextExcerpt] = ContextExcerpt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ContextExcerpt] = ContextExcerpt_UEBACodec.instance
  }
  
  object ContextExcerpt_JsonCodec extends BaboonJsonCodec.BaseGenerated[ContextExcerpt, BaboonJsonCodec[ContextExcerpt]] {
    def encode(ctx: BaboonCodecContext, value: ContextExcerpt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "source" -> PassageSourceSpan_JsonCodec.instance.encode(ctx, value.source),
        "role" -> Json.fromString(value.role),
        "text" -> Json.fromString(value.text)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContextExcerpt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            source <- getField(jsonObject, "source").flatMap(v => PassageSourceSpan_JsonCodec.circeDecoder(v.hcursor))
            role <- getField(jsonObject, "role").flatMap(v => decodeString(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
          } yield ContextExcerpt(source,role,text)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ContextExcerpt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ContextExcerpt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContextExcerpt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContextExcerpt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContextExcerpt]] = Lazy(ContextExcerpt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ContextExcerpt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ContextExcerpt] = LazyInstance.value
  }
  
  
  object ContextExcerpt_UEBACodec extends BaboonBinCodec.BaseGenerated[ContextExcerpt, BaboonBinCodec[ContextExcerpt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContextExcerpt): Unit = {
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
              // source: chronicle.api/:#PassageSourceSpan
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              PassageSourceSpan_UEBACodec.instance.encode(ctx, fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // role: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.role)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // text: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.text)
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
        PassageSourceSpan_UEBACodec.instance.encode(ctx, writer, value.source)
        BaboonBinTools.writeString(writer, value.role)
        BaboonBinTools.writeString(writer, value.text)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContextExcerpt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ContextExcerpt(
            source = PassageSourceSpan_UEBACodec.instance.decode(ctx, wire).toTry.get,
            role = _root_.ponygirls.wire.Ueba.string(wire),
            text = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // source: chronicle.api/:#PassageSourceSpan
      // role: #str
      // text: #str
      3
    }
  
    def baboonDomainVersion: String = ContextExcerpt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContextExcerpt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContextExcerpt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContextExcerpt]] = Lazy(ContextExcerpt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ContextExcerpt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ContextExcerpt] = LazyInstance.value
  }
}