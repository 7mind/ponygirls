import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package chronicle.api {
  sealed trait McpTestItem extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = McpTestItem.baboonDomainVersion
    override def baboonDomainIdentifier: String = McpTestItem.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = McpTestItem.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = McpTestItem.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = McpTestItem.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = McpTestItem.baboonMinReaderVersions
  }
  
  object McpTestItem {
    final case class ToolCall(
      callId: String,
      tool: String,
      partIndex: Int,
      partCount: Int,
      argumentsJsonPart: String
    ) extends McpTestItem with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = McpTestItem.ToolCall.baboonDomainVersion
      override def baboonDomainIdentifier: String = McpTestItem.ToolCall.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = McpTestItem.ToolCall.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = McpTestItem.ToolCall.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = McpTestItem.ToolCall.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = McpTestItem.ToolCall.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = McpTestItem.ToolCall.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.ToolCall.baboonAdtType
    }
    
    object ToolCall {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#McpTestItem]#ToolCall"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#McpTestItem"
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.getClass
      def codecJson: BaboonJsonCodec[McpTestItem.ToolCall] = McpTestItem.ToolCall_JsonCodec.instance
      def codecUeba: BaboonBinCodec[McpTestItem.ToolCall] = McpTestItem.ToolCall_UEBACodec.instance
    }
    
    object ToolCall_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[McpTestItem.ToolCall, BaboonJsonCodec[McpTestItem.ToolCall]] {
      def encode(ctx: BaboonCodecContext, value: McpTestItem.ToolCall): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "callId" -> Json.fromString(value.callId),
          "tool" -> Json.fromString(value.tool),
          "partIndex" -> Json.fromInt(value.partIndex),
          "partCount" -> Json.fromInt(value.partCount),
          "argumentsJsonPart" -> Json.fromString(value.argumentsJsonPart)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestItem.ToolCall] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              callId <- getField(jsonObject, "callId").flatMap(v => decodeString(v.hcursor))
              tool <- getField(jsonObject, "tool").flatMap(v => decodeString(v.hcursor))
              partIndex <- getField(jsonObject, "partIndex").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              partCount <- getField(jsonObject, "partCount").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              argumentsJsonPart <- getField(jsonObject, "argumentsJsonPart").flatMap(v => decodeString(v.hcursor))
            } yield McpTestItem.ToolCall(callId,tool,partIndex,partCount,argumentsJsonPart)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ToolCall: object expected"))
        }
      }
    
      def baboonDomainVersion: String = McpTestItem.ToolCall.baboonDomainVersion
      
      def baboonDomainIdentifier: String = McpTestItem.ToolCall.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = McpTestItem.ToolCall.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = McpTestItem.ToolCall.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.ToolCall.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestItem.ToolCall]] = Lazy(McpTestItem.ToolCall_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestItem.ToolCall]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[McpTestItem.ToolCall] = LazyInstance.value
    }
    
    
    object ToolCall_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[McpTestItem.ToolCall, BaboonBinCodec[McpTestItem.ToolCall]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestItem.ToolCall): Unit = {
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
                // callId: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.callId)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // tool: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.tool)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // partIndex: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.partIndex)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // partCount: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.partCount)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // argumentsJsonPart: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.argumentsJsonPart)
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
          BaboonBinTools.writeString(writer, value.callId)
          BaboonBinTools.writeString(writer, value.tool)
          writer.writeInt(value.partIndex)
          writer.writeInt(value.partCount)
          BaboonBinTools.writeString(writer, value.argumentsJsonPart)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestItem.ToolCall] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            McpTestItem.ToolCall(
              callId = _root_.ponygirls.wire.Ueba.string(wire),
              tool = _root_.ponygirls.wire.Ueba.string(wire),
              partIndex = wire.readInt(),
              partCount = wire.readInt(),
              argumentsJsonPart = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // callId: #str
        // tool: #str
        // argumentsJsonPart: #str
        3
      }
    
      def baboonDomainVersion: String = McpTestItem.ToolCall.baboonDomainVersion
      
      def baboonDomainIdentifier: String = McpTestItem.ToolCall.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = McpTestItem.ToolCall.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = McpTestItem.ToolCall.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.ToolCall.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestItem.ToolCall]] = Lazy(McpTestItem.ToolCall_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestItem.ToolCall]] = cachedLazyInstance
      override def instance: BaboonBinCodec[McpTestItem.ToolCall] = LazyInstance.value
    }
         
    
    final case class ToolResult(
      callId: String,
      partIndex: Int,
      partCount: Int,
      resultJsonPart: String
    ) extends McpTestItem with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = McpTestItem.ToolResult.baboonDomainVersion
      override def baboonDomainIdentifier: String = McpTestItem.ToolResult.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = McpTestItem.ToolResult.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = McpTestItem.ToolResult.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = McpTestItem.ToolResult.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = McpTestItem.ToolResult.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = McpTestItem.ToolResult.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.ToolResult.baboonAdtType
    }
    
    object ToolResult {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#McpTestItem]#ToolResult"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#McpTestItem"
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.getClass
      def codecJson: BaboonJsonCodec[McpTestItem.ToolResult] = McpTestItem.ToolResult_JsonCodec.instance
      def codecUeba: BaboonBinCodec[McpTestItem.ToolResult] = McpTestItem.ToolResult_UEBACodec.instance
    }
    
    object ToolResult_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[McpTestItem.ToolResult, BaboonJsonCodec[McpTestItem.ToolResult]] {
      def encode(ctx: BaboonCodecContext, value: McpTestItem.ToolResult): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "callId" -> Json.fromString(value.callId),
          "partIndex" -> Json.fromInt(value.partIndex),
          "partCount" -> Json.fromInt(value.partCount),
          "resultJsonPart" -> Json.fromString(value.resultJsonPart)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestItem.ToolResult] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              callId <- getField(jsonObject, "callId").flatMap(v => decodeString(v.hcursor))
              partIndex <- getField(jsonObject, "partIndex").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              partCount <- getField(jsonObject, "partCount").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              resultJsonPart <- getField(jsonObject, "resultJsonPart").flatMap(v => decodeString(v.hcursor))
            } yield McpTestItem.ToolResult(callId,partIndex,partCount,resultJsonPart)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to ToolResult: object expected"))
        }
      }
    
      def baboonDomainVersion: String = McpTestItem.ToolResult.baboonDomainVersion
      
      def baboonDomainIdentifier: String = McpTestItem.ToolResult.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = McpTestItem.ToolResult.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = McpTestItem.ToolResult.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.ToolResult.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestItem.ToolResult]] = Lazy(McpTestItem.ToolResult_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestItem.ToolResult]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[McpTestItem.ToolResult] = LazyInstance.value
    }
    
    
    object ToolResult_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[McpTestItem.ToolResult, BaboonBinCodec[McpTestItem.ToolResult]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestItem.ToolResult): Unit = {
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
                // callId: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.callId)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
              {
                // partIndex: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.partIndex)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // partCount: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.partCount)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // resultJsonPart: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.resultJsonPart)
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
          BaboonBinTools.writeString(writer, value.callId)
          writer.writeInt(value.partIndex)
          writer.writeInt(value.partCount)
          BaboonBinTools.writeString(writer, value.resultJsonPart)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestItem.ToolResult] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            McpTestItem.ToolResult(
              callId = _root_.ponygirls.wire.Ueba.string(wire),
              partIndex = wire.readInt(),
              partCount = wire.readInt(),
              resultJsonPart = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // callId: #str
        // resultJsonPart: #str
        2
      }
    
      def baboonDomainVersion: String = McpTestItem.ToolResult.baboonDomainVersion
      
      def baboonDomainIdentifier: String = McpTestItem.ToolResult.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = McpTestItem.ToolResult.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = McpTestItem.ToolResult.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.ToolResult.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestItem.ToolResult]] = Lazy(McpTestItem.ToolResult_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestItem.ToolResult]] = cachedLazyInstance
      override def instance: BaboonBinCodec[McpTestItem.ToolResult] = LazyInstance.value
    }
         
    
    final case class Response(
      partIndex: Int,
      partCount: Int,
      textPart: String
    ) extends McpTestItem with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = McpTestItem.Response.baboonDomainVersion
      override def baboonDomainIdentifier: String = McpTestItem.Response.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = McpTestItem.Response.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = McpTestItem.Response.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = McpTestItem.Response.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = McpTestItem.Response.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = McpTestItem.Response.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.Response.baboonAdtType
    }
    
    object Response {
      def baboonDomainVersion: String = "1.9.0"
      def baboonDomainIdentifier: String = "chronicle.api"
      def baboonTypeIdentifier: String = "chronicle.api/[chronicle.api/:#McpTestItem]#Response"
      private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "chronicle.api/:#McpTestItem"
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.getClass
      def codecJson: BaboonJsonCodec[McpTestItem.Response] = McpTestItem.Response_JsonCodec.instance
      def codecUeba: BaboonBinCodec[McpTestItem.Response] = McpTestItem.Response_UEBACodec.instance
    }
    
    object Response_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[McpTestItem.Response, BaboonJsonCodec[McpTestItem.Response]] {
      def encode(ctx: BaboonCodecContext, value: McpTestItem.Response): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "partIndex" -> Json.fromInt(value.partIndex),
          "partCount" -> Json.fromInt(value.partCount),
          "textPart" -> Json.fromString(value.textPart)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestItem.Response] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              partIndex <- getField(jsonObject, "partIndex").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              partCount <- getField(jsonObject, "partCount").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              textPart <- getField(jsonObject, "textPart").flatMap(v => decodeString(v.hcursor))
            } yield McpTestItem.Response(partIndex,partCount,textPart)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Response: object expected"))
        }
      }
    
      def baboonDomainVersion: String = McpTestItem.Response.baboonDomainVersion
      
      def baboonDomainIdentifier: String = McpTestItem.Response.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = McpTestItem.Response.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = McpTestItem.Response.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.Response.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestItem.Response]] = Lazy(McpTestItem.Response_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestItem.Response]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[McpTestItem.Response] = LazyInstance.value
    }
    
    
    object Response_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[McpTestItem.Response, BaboonBinCodec[McpTestItem.Response]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestItem.Response): Unit = {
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
                // partIndex: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.partIndex)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // partCount: #i32
                val before = writeMemoryStream.size()
                fakeWriter.writeInt(value.partCount)
                val after = writeMemoryStream.size()
                val length = after - before
                require(length == 4, "Invalid UEBA field length: " + length)
              }
              {
                // textPart: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.textPart)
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
          writer.writeInt(value.partIndex)
          writer.writeInt(value.partCount)
          BaboonBinTools.writeString(writer, value.textPart)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestItem.Response] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            McpTestItem.Response(
              partIndex = wire.readInt(),
              partCount = wire.readInt(),
              textPart = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // textPart: #str
        1
      }
    
      def baboonDomainVersion: String = McpTestItem.Response.baboonDomainVersion
      
      def baboonDomainIdentifier: String = McpTestItem.Response.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = McpTestItem.Response.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = McpTestItem.Response.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = McpTestItem.Response.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestItem.Response]] = Lazy(McpTestItem.Response_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestItem.Response]] = cachedLazyInstance
      override def instance: BaboonBinCodec[McpTestItem.Response] = LazyInstance.value
    }
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#McpTestItem"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[McpTestItem] = McpTestItem_JsonCodec.instance
    def codecUeba: BaboonBinCodec[McpTestItem] = McpTestItem_UEBACodec.instance
  }
  
  object McpTestItem_JsonCodec extends BaboonJsonCodec.BaseGenerated[McpTestItem, BaboonJsonCodec[McpTestItem]] {
    def encode(ctx: BaboonCodecContext, value: McpTestItem): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case toolcall: McpTestItem.ToolCall => Json.obj("ToolCall" -> McpTestItem.ToolCall_JsonCodec.instance.encode(ctx, toolcall))
        
        case toolresult: McpTestItem.ToolResult => Json.obj("ToolResult" -> McpTestItem.ToolResult_JsonCodec.instance.encode(ctx, toolresult))
        
        case response: McpTestItem.Response => Json.obj("Response" -> McpTestItem.Response_JsonCodec.instance.encode(ctx, response))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestItem] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "ToolCall" =>
                  McpTestItem.ToolCall_JsonCodec.instance.decode(ctx, json)
                
                case "ToolResult" =>
                  McpTestItem.ToolResult_JsonCodec.instance.decode(ctx, json)
                
                case "Response" =>
                  McpTestItem.Response_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to McpTestItem: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to McpTestItem: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to McpTestItem: object expected"))
      }
    }
  
    def baboonDomainVersion: String = McpTestItem.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestItem.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestItem.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestItem]] = Lazy(McpTestItem_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestItem]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[McpTestItem] = LazyInstance.value
  }
  
  
  object McpTestItem_UEBACodec extends BaboonBinCodec.BaseGenerated[McpTestItem, BaboonBinCodec[McpTestItem]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestItem): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case toolcall: McpTestItem.ToolCall => writer.writeByte(0)
          McpTestItem.ToolCall_UEBACodec.instance.encode(ctx, writer, toolcall)
        case toolresult: McpTestItem.ToolResult => writer.writeByte(1)
          McpTestItem.ToolResult_UEBACodec.instance.encode(ctx, writer, toolresult)
        case response: McpTestItem.Response => writer.writeByte(2)
          McpTestItem.Response_UEBACodec.instance.encode(ctx, writer, response)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestItem] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => McpTestItem.ToolCall_UEBACodec.instance.decode(ctx, wire)
        case 1 => McpTestItem.ToolResult_UEBACodec.instance.decode(ctx, wire)
        case 2 => McpTestItem.Response_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to McpTestItem: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = McpTestItem.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestItem.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestItem.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestItem]] = Lazy(McpTestItem_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestItem]] = cachedLazyInstance
    override def instance: BaboonBinCodec[McpTestItem] = LazyInstance.value
  }
}