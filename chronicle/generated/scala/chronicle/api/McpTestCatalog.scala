import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class McpTestCatalog(
    instanceId: UUID,
    model: String,
    modelRevision: String,
    maximumOutputTokens: Int,
    reasoningPolicy: String,
    limits: McpTestLimits,
    tools: List[McpToolDefinition]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = McpTestCatalog.baboonDomainVersion
    override def baboonDomainIdentifier: String = McpTestCatalog.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = McpTestCatalog.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = McpTestCatalog.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = McpTestCatalog.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = McpTestCatalog.baboonMinReaderVersions
  }
  
  object McpTestCatalog {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#McpTestCatalog"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[McpTestCatalog] = McpTestCatalog_JsonCodec.instance
    def codecUeba: BaboonBinCodec[McpTestCatalog] = McpTestCatalog_UEBACodec.instance
  }
  
  object McpTestCatalog_JsonCodec extends BaboonJsonCodec.BaseGenerated[McpTestCatalog, BaboonJsonCodec[McpTestCatalog]] {
    def encode(ctx: BaboonCodecContext, value: McpTestCatalog): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "instanceId" -> Json.fromString(value.instanceId.toString()),
        "model" -> Json.fromString(value.model),
        "modelRevision" -> Json.fromString(value.modelRevision),
        "maximumOutputTokens" -> Json.fromInt(value.maximumOutputTokens),
        "reasoningPolicy" -> Json.fromString(value.reasoningPolicy),
        "limits" -> McpTestLimits_JsonCodec.instance.encode(ctx, value.limits),
        "tools" -> Json.fromValues(value.tools.map(e => McpToolDefinition_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestCatalog] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            instanceId <- getField(jsonObject, "instanceId").flatMap(v => decodeUUID(v.hcursor))
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            modelRevision <- getField(jsonObject, "modelRevision").flatMap(v => decodeString(v.hcursor))
            maximumOutputTokens <- getField(jsonObject, "maximumOutputTokens").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            reasoningPolicy <- getField(jsonObject, "reasoningPolicy").flatMap(v => decodeString(v.hcursor))
            limits <- getField(jsonObject, "limits").flatMap(v => McpTestLimits_JsonCodec.circeDecoder(v.hcursor))
            tools <- getField(jsonObject, "tools").flatMap(v => decodeList(McpToolDefinition_JsonCodec.circeDecoder)(v.hcursor))
          } yield McpTestCatalog(instanceId,model,modelRevision,maximumOutputTokens,reasoningPolicy,limits,tools)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to McpTestCatalog: object expected"))
      }
    }
  
    def baboonDomainVersion: String = McpTestCatalog.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestCatalog.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestCatalog.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestCatalog]] = Lazy(McpTestCatalog_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestCatalog]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[McpTestCatalog] = LazyInstance.value
  }
  
  
  object McpTestCatalog_UEBACodec extends BaboonBinCodec.BaseGenerated[McpTestCatalog, BaboonBinCodec[McpTestCatalog]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestCatalog): Unit = {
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
              // instanceId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.instanceId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // model: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.model)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // modelRevision: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.modelRevision)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // maximumOutputTokens: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maximumOutputTokens)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // reasoningPolicy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.reasoningPolicy)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // limits: chronicle.api/:#McpTestLimits
              val before = writeMemoryStream.size()
              McpTestLimits_UEBACodec.instance.encode(ctx, fakeWriter, value.limits)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 45, "Invalid UEBA field length: " + length)
            }
            {
              // tools: #lst[chronicle.api/:#McpToolDefinition]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tools.size)
              value.tools.foreach {
                i =>
                  McpToolDefinition_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeUid(writer, value.instanceId)
        BaboonBinTools.writeString(writer, value.model)
        BaboonBinTools.writeString(writer, value.modelRevision)
        writer.writeInt(value.maximumOutputTokens)
        BaboonBinTools.writeString(writer, value.reasoningPolicy)
        McpTestLimits_UEBACodec.instance.encode(ctx, writer, value.limits)
        writer.writeInt(value.tools.size)
        value.tools.foreach {
          i =>
            McpToolDefinition_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestCatalog] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          McpTestCatalog(
            instanceId = BaboonBinTools.readUid(wire),
            model = _root_.ponygirls.wire.Ueba.string(wire),
            modelRevision = _root_.ponygirls.wire.Ueba.string(wire),
            maximumOutputTokens = wire.readInt(),
            reasoningPolicy = _root_.ponygirls.wire.Ueba.string(wire),
            limits = McpTestLimits_UEBACodec.instance.decode(ctx, wire).toTry.get,
            tools = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => McpToolDefinition_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // model: #str
      // modelRevision: #str
      // reasoningPolicy: #str
      // tools: #lst[chronicle.api/:#McpToolDefinition]
      4
    }
  
    def baboonDomainVersion: String = McpTestCatalog.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestCatalog.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestCatalog.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestCatalog]] = Lazy(McpTestCatalog_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestCatalog]] = cachedLazyInstance
    override def instance: BaboonBinCodec[McpTestCatalog] = LazyInstance.value
  }
}