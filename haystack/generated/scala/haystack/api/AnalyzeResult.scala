import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class AnalyzeResult(
    valid: Boolean,
    spans: List[Span]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AnalyzeResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = AnalyzeResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AnalyzeResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AnalyzeResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AnalyzeResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AnalyzeResult.baboonMinReaderVersions
  }
  
  object AnalyzeResult {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#AnalyzeResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AnalyzeResult] = AnalyzeResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[AnalyzeResult] = AnalyzeResult_UEBACodec.instance
  }
  
  object AnalyzeResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[AnalyzeResult, BaboonJsonCodec[AnalyzeResult]] {
    def encode(ctx: BaboonCodecContext, value: AnalyzeResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "valid" -> Json.fromBoolean(value.valid),
        "spans" -> Json.fromValues(value.spans.map(e => Span_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AnalyzeResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            valid <- getField(jsonObject, "valid").flatMap(v => decodeBoolean(v.hcursor))
            spans <- getField(jsonObject, "spans").flatMap(v => decodeList(Span_JsonCodec.circeDecoder)(v.hcursor))
          } yield AnalyzeResult(valid,spans)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AnalyzeResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AnalyzeResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AnalyzeResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AnalyzeResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AnalyzeResult]] = Lazy(AnalyzeResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AnalyzeResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AnalyzeResult] = LazyInstance.value
  }
  
  
  object AnalyzeResult_UEBACodec extends BaboonBinCodec.BaseGenerated[AnalyzeResult, BaboonBinCodec[AnalyzeResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AnalyzeResult): Unit = {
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
              // valid: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.valid)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // spans: #lst[haystack.api/:#Span]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.spans.size)
              value.spans.foreach {
                i =>
                  Span_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeBoolean(value.valid)
        writer.writeInt(value.spans.size)
        value.spans.foreach {
          i =>
            Span_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AnalyzeResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          AnalyzeResult(
            valid = _root_.ponygirls.wire.Ueba.flag(wire),
            spans = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Span_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // spans: #lst[haystack.api/:#Span]
      1
    }
  
    def baboonDomainVersion: String = AnalyzeResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AnalyzeResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AnalyzeResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AnalyzeResult]] = Lazy(AnalyzeResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AnalyzeResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AnalyzeResult] = LazyInstance.value
  }
}