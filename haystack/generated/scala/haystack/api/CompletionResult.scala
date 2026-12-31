import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class CompletionResult(
    suggestions: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CompletionResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = CompletionResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CompletionResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CompletionResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CompletionResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CompletionResult.baboonMinReaderVersions
  }
  
  object CompletionResult {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#CompletionResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CompletionResult] = CompletionResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CompletionResult] = CompletionResult_UEBACodec.instance
  }
  
  object CompletionResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[CompletionResult, BaboonJsonCodec[CompletionResult]] {
    def encode(ctx: BaboonCodecContext, value: CompletionResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "suggestions" -> Json.fromValues(value.suggestions.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CompletionResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            suggestions <- getField(jsonObject, "suggestions").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield CompletionResult(suggestions)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CompletionResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CompletionResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CompletionResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CompletionResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CompletionResult]] = Lazy(CompletionResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CompletionResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CompletionResult] = LazyInstance.value
  }
  
  
  object CompletionResult_UEBACodec extends BaboonBinCodec.BaseGenerated[CompletionResult, BaboonBinCodec[CompletionResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CompletionResult): Unit = {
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
              // suggestions: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.suggestions.size)
              value.suggestions.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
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
        writer.writeInt(value.suggestions.size)
        value.suggestions.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CompletionResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CompletionResult(
            suggestions = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // suggestions: #lst[#str]
      1
    }
  
    def baboonDomainVersion: String = CompletionResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CompletionResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CompletionResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CompletionResult]] = Lazy(CompletionResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CompletionResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CompletionResult] = LazyInstance.value
  }
}