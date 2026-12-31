import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class McpTestLimits(
    maximumRounds: Int,
    maximumToolCalls: Int,
    maximumPromptBytes: Int,
    maximumSourceBytes: Int,
    maximumResultBytes: Int,
    maximumRequestBytes: Int,
    maximumTraceBytes: Int,
    maximumEvents: Int,
    pageBytes: Int,
    deadlineSeconds: Int,
    retentionSeconds: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = McpTestLimits.baboonDomainVersion
    override def baboonDomainIdentifier: String = McpTestLimits.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = McpTestLimits.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = McpTestLimits.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = McpTestLimits.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = McpTestLimits.baboonMinReaderVersions
  }
  
  object McpTestLimits {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#McpTestLimits"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[McpTestLimits] = McpTestLimits_JsonCodec.instance
    def codecUeba: BaboonBinCodec[McpTestLimits] = McpTestLimits_UEBACodec.instance
  }
  
  object McpTestLimits_JsonCodec extends BaboonJsonCodec.BaseGenerated[McpTestLimits, BaboonJsonCodec[McpTestLimits]] {
    def encode(ctx: BaboonCodecContext, value: McpTestLimits): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "maximumRounds" -> Json.fromInt(value.maximumRounds),
        "maximumToolCalls" -> Json.fromInt(value.maximumToolCalls),
        "maximumPromptBytes" -> Json.fromInt(value.maximumPromptBytes),
        "maximumSourceBytes" -> Json.fromInt(value.maximumSourceBytes),
        "maximumResultBytes" -> Json.fromInt(value.maximumResultBytes),
        "maximumRequestBytes" -> Json.fromInt(value.maximumRequestBytes),
        "maximumTraceBytes" -> Json.fromInt(value.maximumTraceBytes),
        "maximumEvents" -> Json.fromInt(value.maximumEvents),
        "pageBytes" -> Json.fromInt(value.pageBytes),
        "deadlineSeconds" -> Json.fromInt(value.deadlineSeconds),
        "retentionSeconds" -> Json.fromInt(value.retentionSeconds)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestLimits] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            maximumRounds <- getField(jsonObject, "maximumRounds").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maximumToolCalls <- getField(jsonObject, "maximumToolCalls").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maximumPromptBytes <- getField(jsonObject, "maximumPromptBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maximumSourceBytes <- getField(jsonObject, "maximumSourceBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maximumResultBytes <- getField(jsonObject, "maximumResultBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maximumRequestBytes <- getField(jsonObject, "maximumRequestBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maximumTraceBytes <- getField(jsonObject, "maximumTraceBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maximumEvents <- getField(jsonObject, "maximumEvents").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            pageBytes <- getField(jsonObject, "pageBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            deadlineSeconds <- getField(jsonObject, "deadlineSeconds").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            retentionSeconds <- getField(jsonObject, "retentionSeconds").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield McpTestLimits(maximumRounds,maximumToolCalls,maximumPromptBytes,maximumSourceBytes,maximumResultBytes,maximumRequestBytes,maximumTraceBytes,maximumEvents,pageBytes,deadlineSeconds,retentionSeconds)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to McpTestLimits: object expected"))
      }
    }
  
    def baboonDomainVersion: String = McpTestLimits.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestLimits.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestLimits.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestLimits]] = Lazy(McpTestLimits_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestLimits]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[McpTestLimits] = LazyInstance.value
  }
  
  
  object McpTestLimits_UEBACodec extends BaboonBinCodec.BaseGenerated[McpTestLimits, BaboonBinCodec[McpTestLimits]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestLimits): Unit = {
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
              // maximumRounds: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumRounds)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maximumToolCalls: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumToolCalls)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maximumPromptBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumPromptBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maximumSourceBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumSourceBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maximumResultBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumResultBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maximumRequestBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumRequestBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maximumTraceBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumTraceBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maximumEvents: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumEvents)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // pageBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.pageBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // deadlineSeconds: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.deadlineSeconds)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // retentionSeconds: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.retentionSeconds)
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
        writer.writeInt(value.maximumRounds)
        writer.writeInt(value.maximumToolCalls)
        writer.writeInt(value.maximumPromptBytes)
        writer.writeInt(value.maximumSourceBytes)
        writer.writeInt(value.maximumResultBytes)
        writer.writeInt(value.maximumRequestBytes)
        writer.writeInt(value.maximumTraceBytes)
        writer.writeInt(value.maximumEvents)
        writer.writeInt(value.pageBytes)
        writer.writeInt(value.deadlineSeconds)
        writer.writeInt(value.retentionSeconds)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestLimits] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          McpTestLimits(
            maximumRounds = wire.readInt(),
            maximumToolCalls = wire.readInt(),
            maximumPromptBytes = wire.readInt(),
            maximumSourceBytes = wire.readInt(),
            maximumResultBytes = wire.readInt(),
            maximumRequestBytes = wire.readInt(),
            maximumTraceBytes = wire.readInt(),
            maximumEvents = wire.readInt(),
            pageBytes = wire.readInt(),
            deadlineSeconds = wire.readInt(),
            retentionSeconds = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = McpTestLimits.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestLimits.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestLimits.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestLimits]] = Lazy(McpTestLimits_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestLimits]] = cachedLazyInstance
    override def instance: BaboonBinCodec[McpTestLimits] = LazyInstance.value
  }
}