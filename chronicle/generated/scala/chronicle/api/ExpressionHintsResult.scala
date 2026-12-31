import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ExpressionHintsResult(
    queryHash: String,
    observedAt: String,
    replaceStartUtf16: Int,
    replaceEndUtf16: Int,
    hints: List[ExpressionHint],
    truncated: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ExpressionHintsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ExpressionHintsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ExpressionHintsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ExpressionHintsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ExpressionHintsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ExpressionHintsResult.baboonMinReaderVersions
  }
  
  object ExpressionHintsResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ExpressionHintsResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ExpressionHintsResult] = ExpressionHintsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ExpressionHintsResult] = ExpressionHintsResult_UEBACodec.instance
  }
  
  object ExpressionHintsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ExpressionHintsResult, BaboonJsonCodec[ExpressionHintsResult]] {
    def encode(ctx: BaboonCodecContext, value: ExpressionHintsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "queryHash" -> Json.fromString(value.queryHash),
        "observedAt" -> Json.fromString(value.observedAt),
        "replaceStartUtf16" -> Json.fromInt(value.replaceStartUtf16),
        "replaceEndUtf16" -> Json.fromInt(value.replaceEndUtf16),
        "hints" -> Json.fromValues(value.hints.map(e => ExpressionHint_JsonCodec.instance.encode(ctx, e))),
        "truncated" -> Json.fromBoolean(value.truncated)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ExpressionHintsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            queryHash <- getField(jsonObject, "queryHash").flatMap(v => decodeString(v.hcursor))
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeString(v.hcursor))
            replaceStartUtf16 <- getField(jsonObject, "replaceStartUtf16").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            replaceEndUtf16 <- getField(jsonObject, "replaceEndUtf16").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            hints <- getField(jsonObject, "hints").flatMap(v => decodeList(ExpressionHint_JsonCodec.circeDecoder)(v.hcursor))
            truncated <- getField(jsonObject, "truncated").flatMap(v => decodeBoolean(v.hcursor))
          } yield ExpressionHintsResult(queryHash,observedAt,replaceStartUtf16,replaceEndUtf16,hints,truncated)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ExpressionHintsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ExpressionHintsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ExpressionHintsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ExpressionHintsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ExpressionHintsResult]] = Lazy(ExpressionHintsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ExpressionHintsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ExpressionHintsResult] = LazyInstance.value
  }
  
  
  object ExpressionHintsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ExpressionHintsResult, BaboonBinCodec[ExpressionHintsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ExpressionHintsResult): Unit = {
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
              // queryHash: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.queryHash)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // observedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.observedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // replaceStartUtf16: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.replaceStartUtf16)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // replaceEndUtf16: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.replaceEndUtf16)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // hints: #lst[chronicle.api/:#ExpressionHint]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.hints.size)
              value.hints.foreach {
                i =>
                  ExpressionHint_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // truncated: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.truncated)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.queryHash)
        BaboonBinTools.writeString(writer, value.observedAt)
        writer.writeInt(value.replaceStartUtf16)
        writer.writeInt(value.replaceEndUtf16)
        writer.writeInt(value.hints.size)
        value.hints.foreach {
          i =>
            ExpressionHint_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeBoolean(value.truncated)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ExpressionHintsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ExpressionHintsResult(
            queryHash = _root_.ponygirls.wire.Ueba.string(wire),
            observedAt = _root_.ponygirls.wire.Ueba.string(wire),
            replaceStartUtf16 = wire.readInt(),
            replaceEndUtf16 = wire.readInt(),
            hints = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ExpressionHint_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            truncated = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // queryHash: #str
      // observedAt: #str
      // hints: #lst[chronicle.api/:#ExpressionHint]
      3
    }
  
    def baboonDomainVersion: String = ExpressionHintsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ExpressionHintsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ExpressionHintsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ExpressionHintsResult]] = Lazy(ExpressionHintsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ExpressionHintsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ExpressionHintsResult] = LazyInstance.value
  }
}