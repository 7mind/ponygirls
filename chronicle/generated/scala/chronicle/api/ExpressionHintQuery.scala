import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ExpressionHintQuery(
    target: ExpressionHintTarget,
    expression: String,
    caretUtf16: Int,
    limit: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ExpressionHintQuery.baboonDomainVersion
    override def baboonDomainIdentifier: String = ExpressionHintQuery.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ExpressionHintQuery.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ExpressionHintQuery.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ExpressionHintQuery.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ExpressionHintQuery.baboonMinReaderVersions
  }
  
  object ExpressionHintQuery {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ExpressionHintQuery"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ExpressionHintQuery] = ExpressionHintQuery_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ExpressionHintQuery] = ExpressionHintQuery_UEBACodec.instance
  }
  
  object ExpressionHintQuery_JsonCodec extends BaboonJsonCodec.BaseGenerated[ExpressionHintQuery, BaboonJsonCodec[ExpressionHintQuery]] {
    def encode(ctx: BaboonCodecContext, value: ExpressionHintQuery): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "target" -> ExpressionHintTarget_JsonCodec.instance.encode(ctx, value.target),
        "expression" -> Json.fromString(value.expression),
        "caretUtf16" -> Json.fromInt(value.caretUtf16),
        "limit" -> Json.fromInt(value.limit)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ExpressionHintQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            target <- getField(jsonObject, "target").flatMap(v => ExpressionHintTarget_JsonCodec.circeDecoder(v.hcursor))
            expression <- getField(jsonObject, "expression").flatMap(v => decodeString(v.hcursor))
            caretUtf16 <- getField(jsonObject, "caretUtf16").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield ExpressionHintQuery(target,expression,caretUtf16,limit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ExpressionHintQuery: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ExpressionHintQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ExpressionHintQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ExpressionHintQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ExpressionHintQuery]] = Lazy(ExpressionHintQuery_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ExpressionHintQuery]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ExpressionHintQuery] = LazyInstance.value
  }
  
  
  object ExpressionHintQuery_UEBACodec extends BaboonBinCodec.BaseGenerated[ExpressionHintQuery, BaboonBinCodec[ExpressionHintQuery]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ExpressionHintQuery): Unit = {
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
              // target: chronicle.api/:#ExpressionHintTarget
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ExpressionHintTarget_UEBACodec.instance.encode(ctx, fakeWriter, value.target)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expression: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.expression)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // caretUtf16: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.caretUtf16)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // limit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.limit)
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
        ExpressionHintTarget_UEBACodec.instance.encode(ctx, writer, value.target)
        BaboonBinTools.writeString(writer, value.expression)
        writer.writeInt(value.caretUtf16)
        writer.writeInt(value.limit)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ExpressionHintQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ExpressionHintQuery(
            target = ExpressionHintTarget_UEBACodec.instance.decode(ctx, wire).toTry.get,
            expression = _root_.ponygirls.wire.Ueba.string(wire),
            caretUtf16 = wire.readInt(),
            limit = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // target: chronicle.api/:#ExpressionHintTarget
      // expression: #str
      2
    }
  
    def baboonDomainVersion: String = ExpressionHintQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ExpressionHintQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ExpressionHintQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ExpressionHintQuery]] = Lazy(ExpressionHintQuery_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ExpressionHintQuery]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ExpressionHintQuery] = LazyInstance.value
  }
}