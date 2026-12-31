import scala.util.Try
import io.circe.Decoder.{decodeDouble, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.tools {
  final case class ToolUsage(
    input: Double,
    output: Double,
    cacheRead: Double,
    cacheWrite: Double,
    cacheWrite1h: Option[Double],
    reasoning: Option[Double],
    imageOutput: Option[Double],
    totalTokens: Double,
    cost: ToolCost
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ToolUsage.baboonDomainVersion
    override def baboonDomainIdentifier: String = ToolUsage.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ToolUsage.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ToolUsage.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ToolUsage.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ToolUsage.baboonMinReaderVersions
  }
  
  object ToolUsage {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#ToolUsage"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ToolUsage] = ToolUsage_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ToolUsage] = ToolUsage_UEBACodec.instance
  }
  
  object ToolUsage_JsonCodec extends BaboonJsonCodec.BaseGenerated[ToolUsage, BaboonJsonCodec[ToolUsage]] {
    def encode(ctx: BaboonCodecContext, value: ToolUsage): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "input" -> Json.fromDouble(value.input).get,
        "output" -> Json.fromDouble(value.output).get,
        "cacheRead" -> Json.fromDouble(value.cacheRead).get,
        "cacheWrite" -> Json.fromDouble(value.cacheWrite).get,
        "cacheWrite1h" -> value.cacheWrite1h.map(v => Json.fromDouble(v).get).getOrElse(Json.Null),
        "reasoning" -> value.reasoning.map(v => Json.fromDouble(v).get).getOrElse(Json.Null),
        "imageOutput" -> value.imageOutput.map(v => Json.fromDouble(v).get).getOrElse(Json.Null),
        "totalTokens" -> Json.fromDouble(value.totalTokens).get,
        "cost" -> ToolCost_JsonCodec.instance.encode(ctx, value.cost)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolUsage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            input <- getField(jsonObject, "input").flatMap(v => decodeDouble(v.hcursor))
            output <- getField(jsonObject, "output").flatMap(v => decodeDouble(v.hcursor))
            cacheRead <- getField(jsonObject, "cacheRead").flatMap(v => decodeDouble(v.hcursor))
            cacheWrite <- getField(jsonObject, "cacheWrite").flatMap(v => decodeDouble(v.hcursor))
            cacheWrite1h <- getField(jsonObject, "cacheWrite1h").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            reasoning <- getField(jsonObject, "reasoning").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            imageOutput <- getField(jsonObject, "imageOutput").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            totalTokens <- getField(jsonObject, "totalTokens").flatMap(v => decodeDouble(v.hcursor))
            cost <- getField(jsonObject, "cost").flatMap(v => ToolCost_JsonCodec.circeDecoder(v.hcursor))
          } yield ToolUsage(input,output,cacheRead,cacheWrite,cacheWrite1h,reasoning,imageOutput,totalTokens,cost)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ToolUsage: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ToolUsage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolUsage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolUsage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolUsage]] = Lazy(ToolUsage_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolUsage]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ToolUsage] = LazyInstance.value
  }
  
  
  object ToolUsage_UEBACodec extends BaboonBinCodec.BaseGenerated[ToolUsage, BaboonBinCodec[ToolUsage]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolUsage): Unit = {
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
              // input: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.input)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // output: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.output)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // cacheRead: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.cacheRead)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // cacheWrite: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.cacheWrite)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // cacheWrite1h: #opt[#f64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.cacheWrite1h.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeDouble(value.cacheWrite1h.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // reasoning: #opt[#f64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.reasoning.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeDouble(value.reasoning.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // imageOutput: #opt[#f64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.imageOutput.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeDouble(value.imageOutput.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // totalTokens: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.totalTokens)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // cost: rites.tools/:#ToolCost
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ToolCost_UEBACodec.instance.encode(ctx, fakeWriter, value.cost)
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
        writer.writeDouble(value.input)
        writer.writeDouble(value.output)
        writer.writeDouble(value.cacheRead)
        writer.writeDouble(value.cacheWrite)
        if (value.cacheWrite1h.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeDouble(value.cacheWrite1h.get)
        }
        if (value.reasoning.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeDouble(value.reasoning.get)
        }
        if (value.imageOutput.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeDouble(value.imageOutput.get)
        }
        writer.writeDouble(value.totalTokens)
        ToolCost_UEBACodec.instance.encode(ctx, writer, value.cost)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolUsage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ToolUsage(
            input = wire.readDouble(),
            output = wire.readDouble(),
            cacheRead = wire.readDouble(),
            cacheWrite = wire.readDouble(),
            cacheWrite1h = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble())),
            reasoning = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble())),
            imageOutput = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble())),
            totalTokens = wire.readDouble(),
            cost = ToolCost_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // cacheWrite1h: #opt[#f64]
      // reasoning: #opt[#f64]
      // imageOutput: #opt[#f64]
      // cost: rites.tools/:#ToolCost
      4
    }
  
    def baboonDomainVersion: String = ToolUsage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolUsage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolUsage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolUsage]] = Lazy(ToolUsage_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ToolUsage]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ToolUsage] = LazyInstance.value
  }
}