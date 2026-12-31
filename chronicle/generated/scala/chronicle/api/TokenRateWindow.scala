import scala.util.Try
import io.circe.Decoder.{decodeDouble, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class TokenRateWindow(
    knownTokens: Long,
    reportedCalls: Long,
    unknownCalls: Long,
    tokensPerSecond: Option[Double],
    sampleAgeMillis: Option[Long]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = TokenRateWindow.baboonDomainVersion
    override def baboonDomainIdentifier: String = TokenRateWindow.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = TokenRateWindow.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = TokenRateWindow.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = TokenRateWindow.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = TokenRateWindow.baboonMinReaderVersions
  }
  
  object TokenRateWindow {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#TokenRateWindow"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[TokenRateWindow] = TokenRateWindow_JsonCodec.instance
    def codecUeba: BaboonBinCodec[TokenRateWindow] = TokenRateWindow_UEBACodec.instance
  }
  
  object TokenRateWindow_JsonCodec extends BaboonJsonCodec.BaseGenerated[TokenRateWindow, BaboonJsonCodec[TokenRateWindow]] {
    def encode(ctx: BaboonCodecContext, value: TokenRateWindow): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "knownTokens" -> Json.fromString(value.knownTokens.toString),
        "reportedCalls" -> Json.fromString(value.reportedCalls.toString),
        "unknownCalls" -> Json.fromString(value.unknownCalls.toString),
        "tokensPerSecond" -> value.tokensPerSecond.map(v => Json.fromDouble(v).get).getOrElse(Json.Null),
        "sampleAgeMillis" -> value.sampleAgeMillis.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, TokenRateWindow] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            knownTokens <- getField(jsonObject, "knownTokens").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            reportedCalls <- getField(jsonObject, "reportedCalls").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            unknownCalls <- getField(jsonObject, "unknownCalls").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            tokensPerSecond <- getField(jsonObject, "tokensPerSecond").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            sampleAgeMillis <- getField(jsonObject, "sampleAgeMillis").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
          } yield TokenRateWindow(knownTokens,reportedCalls,unknownCalls,tokensPerSecond,sampleAgeMillis)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to TokenRateWindow: object expected"))
      }
    }
  
    def baboonDomainVersion: String = TokenRateWindow.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TokenRateWindow.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TokenRateWindow.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[TokenRateWindow]] = Lazy(TokenRateWindow_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[TokenRateWindow]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[TokenRateWindow] = LazyInstance.value
  }
  
  
  object TokenRateWindow_UEBACodec extends BaboonBinCodec.BaseGenerated[TokenRateWindow, BaboonBinCodec[TokenRateWindow]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: TokenRateWindow): Unit = {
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
              // knownTokens: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.knownTokens)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // reportedCalls: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.reportedCalls)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // unknownCalls: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.unknownCalls)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // tokensPerSecond: #opt[#f64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.tokensPerSecond.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeDouble(value.tokensPerSecond.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // sampleAgeMillis: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.sampleAgeMillis.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.sampleAgeMillis.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
        writer.writeLong(value.knownTokens)
        writer.writeLong(value.reportedCalls)
        writer.writeLong(value.unknownCalls)
        if (value.tokensPerSecond.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeDouble(value.tokensPerSecond.get)
        }
        if (value.sampleAgeMillis.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.sampleAgeMillis.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, TokenRateWindow] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          TokenRateWindow(
            knownTokens = wire.readLong(),
            reportedCalls = wire.readLong(),
            unknownCalls = wire.readLong(),
            tokensPerSecond = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble())),
            sampleAgeMillis = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // tokensPerSecond: #opt[#f64]
      // sampleAgeMillis: #opt[#i64]
      2
    }
  
    def baboonDomainVersion: String = TokenRateWindow.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TokenRateWindow.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TokenRateWindow.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[TokenRateWindow]] = Lazy(TokenRateWindow_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[TokenRateWindow]] = cachedLazyInstance
    override def instance: BaboonBinCodec[TokenRateWindow] = LazyInstance.value
  }
}