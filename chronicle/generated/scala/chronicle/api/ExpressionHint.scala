import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ExpressionHint(
    kind: ExpressionHintKind,
    label: String,
    insertText: String,
    caretOffsetUtf16: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ExpressionHint.baboonDomainVersion
    override def baboonDomainIdentifier: String = ExpressionHint.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ExpressionHint.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ExpressionHint.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ExpressionHint.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ExpressionHint.baboonMinReaderVersions
  }
  
  object ExpressionHint {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ExpressionHint"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ExpressionHint] = ExpressionHint_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ExpressionHint] = ExpressionHint_UEBACodec.instance
  }
  
  object ExpressionHint_JsonCodec extends BaboonJsonCodec.BaseGenerated[ExpressionHint, BaboonJsonCodec[ExpressionHint]] {
    def encode(ctx: BaboonCodecContext, value: ExpressionHint): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "kind" -> ExpressionHintKind_JsonCodec.instance.encode(ctx, value.kind),
        "label" -> Json.fromString(value.label),
        "insertText" -> Json.fromString(value.insertText),
        "caretOffsetUtf16" -> Json.fromInt(value.caretOffsetUtf16)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ExpressionHint] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            kind <- getField(jsonObject, "kind").flatMap(v => ExpressionHintKind_JsonCodec.circeDecoder(v.hcursor))
            label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
            insertText <- getField(jsonObject, "insertText").flatMap(v => decodeString(v.hcursor))
            caretOffsetUtf16 <- getField(jsonObject, "caretOffsetUtf16").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield ExpressionHint(kind,label,insertText,caretOffsetUtf16)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ExpressionHint: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ExpressionHint.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ExpressionHint.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ExpressionHint.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ExpressionHint]] = Lazy(ExpressionHint_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ExpressionHint]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ExpressionHint] = LazyInstance.value
  }
  
  
  object ExpressionHint_UEBACodec extends BaboonBinCodec.BaseGenerated[ExpressionHint, BaboonBinCodec[ExpressionHint]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ExpressionHint): Unit = {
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
              // kind: chronicle.api/:#ExpressionHintKind
              val before = writeMemoryStream.size()
              ExpressionHintKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
              // insertText: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.insertText)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // caretOffsetUtf16: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.caretOffsetUtf16)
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
        ExpressionHintKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        BaboonBinTools.writeString(writer, value.label)
        BaboonBinTools.writeString(writer, value.insertText)
        writer.writeInt(value.caretOffsetUtf16)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ExpressionHint] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ExpressionHint(
            kind = ExpressionHintKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            label = _root_.ponygirls.wire.Ueba.string(wire),
            insertText = _root_.ponygirls.wire.Ueba.string(wire),
            caretOffsetUtf16 = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // label: #str
      // insertText: #str
      2
    }
  
    def baboonDomainVersion: String = ExpressionHint.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ExpressionHint.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ExpressionHint.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ExpressionHint]] = Lazy(ExpressionHint_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ExpressionHint]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ExpressionHint] = LazyInstance.value
  }
}