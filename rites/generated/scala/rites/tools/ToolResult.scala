import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.tools {
  final case class ToolResult(
    text: String,
    textSignature: Option[String],
    image: Option[ToolImage],
    details: Option[ToolDetails],
    structuredContent: Option[ToolOutput],
    usage: Option[ToolUsage],
    isError: Option[Boolean],
    terminate: Option[Boolean]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ToolResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ToolResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ToolResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ToolResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ToolResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ToolResult.baboonMinReaderVersions
  }
  
  object ToolResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#ToolResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ToolResult] = ToolResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ToolResult] = ToolResult_UEBACodec.instance
  }
  
  object ToolResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ToolResult, BaboonJsonCodec[ToolResult]] {
    def encode(ctx: BaboonCodecContext, value: ToolResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "text" -> Json.fromString(value.text),
        "textSignature" -> value.textSignature.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "image" -> value.image.map(v => ToolImage_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "details" -> value.details.map(v => ToolDetails_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "structuredContent" -> value.structuredContent.map(v => ToolOutput_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "usage" -> value.usage.map(v => ToolUsage_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "isError" -> value.isError.map(v => Json.fromBoolean(v)).getOrElse(Json.Null),
        "terminate" -> value.terminate.map(v => Json.fromBoolean(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            textSignature <- getField(jsonObject, "textSignature").flatMap(v => decodeOption(decodeString)(v.hcursor))
            image <- getField(jsonObject, "image").flatMap(v => decodeOption(ToolImage_JsonCodec.circeDecoder)(v.hcursor))
            details <- getField(jsonObject, "details").flatMap(v => decodeOption(ToolDetails_JsonCodec.circeDecoder)(v.hcursor))
            structuredContent <- getField(jsonObject, "structuredContent").flatMap(v => decodeOption(ToolOutput_JsonCodec.circeDecoder)(v.hcursor))
            usage <- getField(jsonObject, "usage").flatMap(v => decodeOption(ToolUsage_JsonCodec.circeDecoder)(v.hcursor))
            isError <- getField(jsonObject, "isError").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
            terminate <- getField(jsonObject, "terminate").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
          } yield ToolResult(text,textSignature,image,details,structuredContent,usage,isError,terminate)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ToolResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ToolResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolResult]] = Lazy(ToolResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ToolResult] = LazyInstance.value
  }
  
  
  object ToolResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ToolResult, BaboonBinCodec[ToolResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolResult): Unit = {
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
            {
              // textSignature: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.textSignature.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.textSignature.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // image: #opt[rites.tools/:#ToolImage]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.image.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ToolImage_UEBACodec.instance.encode(ctx, fakeWriter, value.image.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // details: #opt[rites.tools/:#ToolDetails]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.details.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ToolDetails_UEBACodec.instance.encode(ctx, fakeWriter, value.details.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // structuredContent: #opt[rites.tools/:#ToolOutput]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.structuredContent.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ToolOutput_UEBACodec.instance.encode(ctx, fakeWriter, value.structuredContent.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // usage: #opt[rites.tools/:#ToolUsage]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.usage.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ToolUsage_UEBACodec.instance.encode(ctx, fakeWriter, value.usage.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // isError: #opt[#bit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.isError.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeBoolean(value.isError.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // terminate: #opt[#bit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.terminate.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeBoolean(value.terminate.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.text)
        if (value.textSignature.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.textSignature.get)
        }
        if (value.image.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ToolImage_UEBACodec.instance.encode(ctx, writer, value.image.get)
        }
        if (value.details.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ToolDetails_UEBACodec.instance.encode(ctx, writer, value.details.get)
        }
        if (value.structuredContent.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ToolOutput_UEBACodec.instance.encode(ctx, writer, value.structuredContent.get)
        }
        if (value.usage.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ToolUsage_UEBACodec.instance.encode(ctx, writer, value.usage.get)
        }
        if (value.isError.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeBoolean(value.isError.get)
        }
        if (value.terminate.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeBoolean(value.terminate.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ToolResult(
            text = _root_.ponygirls.wire.Ueba.string(wire),
            textSignature = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            image = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ToolImage_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            details = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ToolDetails_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            structuredContent = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ToolOutput_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            usage = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ToolUsage_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            isError = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire))),
            terminate = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // text: #str
      // textSignature: #opt[#str]
      // image: #opt[rites.tools/:#ToolImage]
      // details: #opt[rites.tools/:#ToolDetails]
      // structuredContent: #opt[rites.tools/:#ToolOutput]
      // usage: #opt[rites.tools/:#ToolUsage]
      // isError: #opt[#bit]
      // terminate: #opt[#bit]
      8
    }
  
    def baboonDomainVersion: String = ToolResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolResult]] = Lazy(ToolResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ToolResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ToolResult] = LazyInstance.value
  }
}