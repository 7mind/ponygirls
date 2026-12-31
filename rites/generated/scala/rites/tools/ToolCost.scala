import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeDouble, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.tools {
  final case class ToolCost(
    input: Double,
    output: Double,
    cacheRead: Double,
    cacheWrite: Double,
    total: Double,
    totalFromProvider: Option[Boolean]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ToolCost.baboonDomainVersion
    override def baboonDomainIdentifier: String = ToolCost.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ToolCost.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ToolCost.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ToolCost.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ToolCost.baboonMinReaderVersions
  }
  
  object ToolCost {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#ToolCost"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ToolCost] = ToolCost_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ToolCost] = ToolCost_UEBACodec.instance
  }
  
  object ToolCost_JsonCodec extends BaboonJsonCodec.BaseGenerated[ToolCost, BaboonJsonCodec[ToolCost]] {
    def encode(ctx: BaboonCodecContext, value: ToolCost): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "input" -> Json.fromDouble(value.input).get,
        "output" -> Json.fromDouble(value.output).get,
        "cacheRead" -> Json.fromDouble(value.cacheRead).get,
        "cacheWrite" -> Json.fromDouble(value.cacheWrite).get,
        "total" -> Json.fromDouble(value.total).get,
        "totalFromProvider" -> value.totalFromProvider.map(v => Json.fromBoolean(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ToolCost] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            input <- getField(jsonObject, "input").flatMap(v => decodeDouble(v.hcursor))
            output <- getField(jsonObject, "output").flatMap(v => decodeDouble(v.hcursor))
            cacheRead <- getField(jsonObject, "cacheRead").flatMap(v => decodeDouble(v.hcursor))
            cacheWrite <- getField(jsonObject, "cacheWrite").flatMap(v => decodeDouble(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => decodeDouble(v.hcursor))
            totalFromProvider <- getField(jsonObject, "totalFromProvider").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
          } yield ToolCost(input,output,cacheRead,cacheWrite,total,totalFromProvider)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ToolCost: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ToolCost.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolCost.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolCost.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ToolCost]] = Lazy(ToolCost_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ToolCost]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ToolCost] = LazyInstance.value
  }
  
  
  object ToolCost_UEBACodec extends BaboonBinCodec.BaseGenerated[ToolCost, BaboonBinCodec[ToolCost]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ToolCost): Unit = {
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
              // total: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // totalFromProvider: #opt[#bit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.totalFromProvider.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeBoolean(value.totalFromProvider.get)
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
        writer.writeDouble(value.input)
        writer.writeDouble(value.output)
        writer.writeDouble(value.cacheRead)
        writer.writeDouble(value.cacheWrite)
        writer.writeDouble(value.total)
        if (value.totalFromProvider.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeBoolean(value.totalFromProvider.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ToolCost] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ToolCost(
            input = wire.readDouble(),
            output = wire.readDouble(),
            cacheRead = wire.readDouble(),
            cacheWrite = wire.readDouble(),
            total = wire.readDouble(),
            totalFromProvider = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // totalFromProvider: #opt[#bit]
      1
    }
  
    def baboonDomainVersion: String = ToolCost.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ToolCost.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ToolCost.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ToolCost]] = Lazy(ToolCost_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ToolCost]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ToolCost] = LazyInstance.value
  }
}