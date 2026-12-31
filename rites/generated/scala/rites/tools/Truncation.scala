import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeDouble, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.tools {
  final case class Truncation(
    content: String,
    truncated: Boolean,
    truncatedBy: Option[TruncationLimit],
    totalLines: Double,
    totalBytes: Double,
    outputLines: Double,
    outputBytes: Double,
    lastLinePartial: Boolean,
    firstLineExceedsLimit: Boolean,
    maxLines: Double,
    maxBytes: Double
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Truncation.baboonDomainVersion
    override def baboonDomainIdentifier: String = Truncation.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Truncation.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Truncation.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Truncation.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Truncation.baboonMinReaderVersions
  }
  
  object Truncation {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#Truncation"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Truncation] = Truncation_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Truncation] = Truncation_UEBACodec.instance
  }
  
  object Truncation_JsonCodec extends BaboonJsonCodec.BaseGenerated[Truncation, BaboonJsonCodec[Truncation]] {
    def encode(ctx: BaboonCodecContext, value: Truncation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "content" -> Json.fromString(value.content),
        "truncated" -> Json.fromBoolean(value.truncated),
        "truncatedBy" -> value.truncatedBy.map(v => TruncationLimit_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "totalLines" -> Json.fromDouble(value.totalLines).get,
        "totalBytes" -> Json.fromDouble(value.totalBytes).get,
        "outputLines" -> Json.fromDouble(value.outputLines).get,
        "outputBytes" -> Json.fromDouble(value.outputBytes).get,
        "lastLinePartial" -> Json.fromBoolean(value.lastLinePartial),
        "firstLineExceedsLimit" -> Json.fromBoolean(value.firstLineExceedsLimit),
        "maxLines" -> Json.fromDouble(value.maxLines).get,
        "maxBytes" -> Json.fromDouble(value.maxBytes).get
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Truncation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            content <- getField(jsonObject, "content").flatMap(v => decodeString(v.hcursor))
            truncated <- getField(jsonObject, "truncated").flatMap(v => decodeBoolean(v.hcursor))
            truncatedBy <- getField(jsonObject, "truncatedBy").flatMap(v => decodeOption(TruncationLimit_JsonCodec.circeDecoder)(v.hcursor))
            totalLines <- getField(jsonObject, "totalLines").flatMap(v => decodeDouble(v.hcursor))
            totalBytes <- getField(jsonObject, "totalBytes").flatMap(v => decodeDouble(v.hcursor))
            outputLines <- getField(jsonObject, "outputLines").flatMap(v => decodeDouble(v.hcursor))
            outputBytes <- getField(jsonObject, "outputBytes").flatMap(v => decodeDouble(v.hcursor))
            lastLinePartial <- getField(jsonObject, "lastLinePartial").flatMap(v => decodeBoolean(v.hcursor))
            firstLineExceedsLimit <- getField(jsonObject, "firstLineExceedsLimit").flatMap(v => decodeBoolean(v.hcursor))
            maxLines <- getField(jsonObject, "maxLines").flatMap(v => decodeDouble(v.hcursor))
            maxBytes <- getField(jsonObject, "maxBytes").flatMap(v => decodeDouble(v.hcursor))
          } yield Truncation(content,truncated,truncatedBy,totalLines,totalBytes,outputLines,outputBytes,lastLinePartial,firstLineExceedsLimit,maxLines,maxBytes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Truncation: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Truncation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Truncation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Truncation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Truncation]] = Lazy(Truncation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Truncation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Truncation] = LazyInstance.value
  }
  
  
  object Truncation_UEBACodec extends BaboonBinCodec.BaseGenerated[Truncation, BaboonBinCodec[Truncation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Truncation): Unit = {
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
              // content: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.content)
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
            {
              // truncatedBy: #opt[rites.tools/:#TruncationLimit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.truncatedBy.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                TruncationLimit_UEBACodec.instance.encode(ctx, fakeWriter, value.truncatedBy.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // totalLines: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.totalLines)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // totalBytes: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.totalBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // outputLines: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.outputLines)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // outputBytes: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.outputBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // lastLinePartial: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.lastLinePartial)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // firstLineExceedsLimit: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.firstLineExceedsLimit)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // maxLines: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.maxLines)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // maxBytes: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.maxBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.content)
        writer.writeBoolean(value.truncated)
        if (value.truncatedBy.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          TruncationLimit_UEBACodec.instance.encode(ctx, writer, value.truncatedBy.get)
        }
        writer.writeDouble(value.totalLines)
        writer.writeDouble(value.totalBytes)
        writer.writeDouble(value.outputLines)
        writer.writeDouble(value.outputBytes)
        writer.writeBoolean(value.lastLinePartial)
        writer.writeBoolean(value.firstLineExceedsLimit)
        writer.writeDouble(value.maxLines)
        writer.writeDouble(value.maxBytes)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Truncation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Truncation(
            content = _root_.ponygirls.wire.Ueba.string(wire),
            truncated = _root_.ponygirls.wire.Ueba.flag(wire),
            truncatedBy = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(TruncationLimit_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            totalLines = wire.readDouble(),
            totalBytes = wire.readDouble(),
            outputLines = wire.readDouble(),
            outputBytes = wire.readDouble(),
            lastLinePartial = _root_.ponygirls.wire.Ueba.flag(wire),
            firstLineExceedsLimit = _root_.ponygirls.wire.Ueba.flag(wire),
            maxLines = wire.readDouble(),
            maxBytes = wire.readDouble()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // content: #str
      // truncatedBy: #opt[rites.tools/:#TruncationLimit]
      2
    }
  
    def baboonDomainVersion: String = Truncation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Truncation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Truncation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Truncation]] = Lazy(Truncation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Truncation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Truncation] = LazyInstance.value
  }
}