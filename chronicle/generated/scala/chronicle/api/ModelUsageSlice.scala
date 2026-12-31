import scala.util.Try
import io.circe.Decoder.decodeOption
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ModelUsageSlice(
    purpose: ModelPurpose,
    inFlight: Int,
    finishedCalls: Long,
    failedCalls: Long,
    cancelledCalls: Long,
    invalidUsageCalls: Long,
    input: TokenRateWindow,
    output: Option[TokenRateWindow],
    reasoningSubset: Option[TokenRateWindow]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ModelUsageSlice.baboonDomainVersion
    override def baboonDomainIdentifier: String = ModelUsageSlice.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ModelUsageSlice.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ModelUsageSlice.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ModelUsageSlice.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ModelUsageSlice.baboonMinReaderVersions
  }
  
  object ModelUsageSlice {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ModelUsageSlice"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ModelUsageSlice] = ModelUsageSlice_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ModelUsageSlice] = ModelUsageSlice_UEBACodec.instance
  }
  
  object ModelUsageSlice_JsonCodec extends BaboonJsonCodec.BaseGenerated[ModelUsageSlice, BaboonJsonCodec[ModelUsageSlice]] {
    def encode(ctx: BaboonCodecContext, value: ModelUsageSlice): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "purpose" -> ModelPurpose_JsonCodec.instance.encode(ctx, value.purpose),
        "inFlight" -> Json.fromInt(value.inFlight),
        "finishedCalls" -> Json.fromString(value.finishedCalls.toString),
        "failedCalls" -> Json.fromString(value.failedCalls.toString),
        "cancelledCalls" -> Json.fromString(value.cancelledCalls.toString),
        "invalidUsageCalls" -> Json.fromString(value.invalidUsageCalls.toString),
        "input" -> TokenRateWindow_JsonCodec.instance.encode(ctx, value.input),
        "output" -> value.output.map(v => TokenRateWindow_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "reasoningSubset" -> value.reasoningSubset.map(v => TokenRateWindow_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ModelUsageSlice] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            purpose <- getField(jsonObject, "purpose").flatMap(v => ModelPurpose_JsonCodec.circeDecoder(v.hcursor))
            inFlight <- getField(jsonObject, "inFlight").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            finishedCalls <- getField(jsonObject, "finishedCalls").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            failedCalls <- getField(jsonObject, "failedCalls").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            cancelledCalls <- getField(jsonObject, "cancelledCalls").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            invalidUsageCalls <- getField(jsonObject, "invalidUsageCalls").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            input <- getField(jsonObject, "input").flatMap(v => TokenRateWindow_JsonCodec.circeDecoder(v.hcursor))
            output <- getField(jsonObject, "output").flatMap(v => decodeOption(TokenRateWindow_JsonCodec.circeDecoder)(v.hcursor))
            reasoningSubset <- getField(jsonObject, "reasoningSubset").flatMap(v => decodeOption(TokenRateWindow_JsonCodec.circeDecoder)(v.hcursor))
          } yield ModelUsageSlice(purpose,inFlight,finishedCalls,failedCalls,cancelledCalls,invalidUsageCalls,input,output,reasoningSubset)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ModelUsageSlice: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ModelUsageSlice.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ModelUsageSlice.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ModelUsageSlice.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ModelUsageSlice]] = Lazy(ModelUsageSlice_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ModelUsageSlice]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ModelUsageSlice] = LazyInstance.value
  }
  
  
  object ModelUsageSlice_UEBACodec extends BaboonBinCodec.BaseGenerated[ModelUsageSlice, BaboonBinCodec[ModelUsageSlice]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ModelUsageSlice): Unit = {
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
              // purpose: chronicle.api/:#ModelPurpose
              val before = writeMemoryStream.size()
              ModelPurpose_UEBACodec.instance.encode(ctx, fakeWriter, value.purpose)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // inFlight: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.inFlight)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // finishedCalls: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.finishedCalls)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // failedCalls: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.failedCalls)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // cancelledCalls: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.cancelledCalls)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // invalidUsageCalls: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.invalidUsageCalls)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // input: chronicle.api/:#TokenRateWindow
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              TokenRateWindow_UEBACodec.instance.encode(ctx, fakeWriter, value.input)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // output: #opt[chronicle.api/:#TokenRateWindow]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.output.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                TokenRateWindow_UEBACodec.instance.encode(ctx, fakeWriter, value.output.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // reasoningSubset: #opt[chronicle.api/:#TokenRateWindow]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.reasoningSubset.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                TokenRateWindow_UEBACodec.instance.encode(ctx, fakeWriter, value.reasoningSubset.get)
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
        ModelPurpose_UEBACodec.instance.encode(ctx, writer, value.purpose)
        writer.writeInt(value.inFlight)
        writer.writeLong(value.finishedCalls)
        writer.writeLong(value.failedCalls)
        writer.writeLong(value.cancelledCalls)
        writer.writeLong(value.invalidUsageCalls)
        TokenRateWindow_UEBACodec.instance.encode(ctx, writer, value.input)
        if (value.output.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          TokenRateWindow_UEBACodec.instance.encode(ctx, writer, value.output.get)
        }
        if (value.reasoningSubset.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          TokenRateWindow_UEBACodec.instance.encode(ctx, writer, value.reasoningSubset.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ModelUsageSlice] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ModelUsageSlice(
            purpose = ModelPurpose_UEBACodec.instance.decode(ctx, wire).toTry.get,
            inFlight = wire.readInt(),
            finishedCalls = wire.readLong(),
            failedCalls = wire.readLong(),
            cancelledCalls = wire.readLong(),
            invalidUsageCalls = wire.readLong(),
            input = TokenRateWindow_UEBACodec.instance.decode(ctx, wire).toTry.get,
            output = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(TokenRateWindow_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            reasoningSubset = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(TokenRateWindow_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // input: chronicle.api/:#TokenRateWindow
      // output: #opt[chronicle.api/:#TokenRateWindow]
      // reasoningSubset: #opt[chronicle.api/:#TokenRateWindow]
      3
    }
  
    def baboonDomainVersion: String = ModelUsageSlice.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ModelUsageSlice.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ModelUsageSlice.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ModelUsageSlice]] = Lazy(ModelUsageSlice_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ModelUsageSlice]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ModelUsageSlice] = LazyInstance.value
  }
}