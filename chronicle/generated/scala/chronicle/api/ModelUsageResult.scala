import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ModelUsageResult(
    observedAt: String,
    processStartedAt: String,
    windowStartAt: String,
    windowEndAt: String,
    coveredMillis: Int,
    basis: ModelRateBasis,
    settings: IndexingSettings,
    samples: List[ModelUsageSlice]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ModelUsageResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ModelUsageResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ModelUsageResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ModelUsageResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ModelUsageResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ModelUsageResult.baboonMinReaderVersions
  }
  
  object ModelUsageResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ModelUsageResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ModelUsageResult] = ModelUsageResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ModelUsageResult] = ModelUsageResult_UEBACodec.instance
  }
  
  object ModelUsageResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ModelUsageResult, BaboonJsonCodec[ModelUsageResult]] {
    def encode(ctx: BaboonCodecContext, value: ModelUsageResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "observedAt" -> Json.fromString(value.observedAt),
        "processStartedAt" -> Json.fromString(value.processStartedAt),
        "windowStartAt" -> Json.fromString(value.windowStartAt),
        "windowEndAt" -> Json.fromString(value.windowEndAt),
        "coveredMillis" -> Json.fromInt(value.coveredMillis),
        "basis" -> ModelRateBasis_JsonCodec.instance.encode(ctx, value.basis),
        "settings" -> IndexingSettings_JsonCodec.instance.encode(ctx, value.settings),
        "samples" -> Json.fromValues(value.samples.map(e => ModelUsageSlice_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ModelUsageResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeString(v.hcursor))
            processStartedAt <- getField(jsonObject, "processStartedAt").flatMap(v => decodeString(v.hcursor))
            windowStartAt <- getField(jsonObject, "windowStartAt").flatMap(v => decodeString(v.hcursor))
            windowEndAt <- getField(jsonObject, "windowEndAt").flatMap(v => decodeString(v.hcursor))
            coveredMillis <- getField(jsonObject, "coveredMillis").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            basis <- getField(jsonObject, "basis").flatMap(v => ModelRateBasis_JsonCodec.circeDecoder(v.hcursor))
            settings <- getField(jsonObject, "settings").flatMap(v => IndexingSettings_JsonCodec.circeDecoder(v.hcursor))
            samples <- getField(jsonObject, "samples").flatMap(v => decodeList(ModelUsageSlice_JsonCodec.circeDecoder)(v.hcursor))
          } yield ModelUsageResult(observedAt,processStartedAt,windowStartAt,windowEndAt,coveredMillis,basis,settings,samples)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ModelUsageResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ModelUsageResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ModelUsageResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ModelUsageResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ModelUsageResult]] = Lazy(ModelUsageResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ModelUsageResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ModelUsageResult] = LazyInstance.value
  }
  
  
  object ModelUsageResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ModelUsageResult, BaboonBinCodec[ModelUsageResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ModelUsageResult): Unit = {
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
              // observedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.observedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // processStartedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.processStartedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // windowStartAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.windowStartAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // windowEndAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.windowEndAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // coveredMillis: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.coveredMillis)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // basis: chronicle.api/:#ModelRateBasis
              val before = writeMemoryStream.size()
              ModelRateBasis_UEBACodec.instance.encode(ctx, fakeWriter, value.basis)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // settings: chronicle.api/:#IndexingSettings
              val before = writeMemoryStream.size()
              IndexingSettings_UEBACodec.instance.encode(ctx, fakeWriter, value.settings)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 13, "Invalid UEBA field length: " + length)
            }
            {
              // samples: #lst[chronicle.api/:#ModelUsageSlice]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.samples.size)
              value.samples.foreach {
                i =>
                  ModelUsageSlice_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeString(writer, value.observedAt)
        BaboonBinTools.writeString(writer, value.processStartedAt)
        BaboonBinTools.writeString(writer, value.windowStartAt)
        BaboonBinTools.writeString(writer, value.windowEndAt)
        writer.writeInt(value.coveredMillis)
        ModelRateBasis_UEBACodec.instance.encode(ctx, writer, value.basis)
        IndexingSettings_UEBACodec.instance.encode(ctx, writer, value.settings)
        writer.writeInt(value.samples.size)
        value.samples.foreach {
          i =>
            ModelUsageSlice_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ModelUsageResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ModelUsageResult(
            observedAt = _root_.ponygirls.wire.Ueba.string(wire),
            processStartedAt = _root_.ponygirls.wire.Ueba.string(wire),
            windowStartAt = _root_.ponygirls.wire.Ueba.string(wire),
            windowEndAt = _root_.ponygirls.wire.Ueba.string(wire),
            coveredMillis = wire.readInt(),
            basis = ModelRateBasis_UEBACodec.instance.decode(ctx, wire).toTry.get,
            settings = IndexingSettings_UEBACodec.instance.decode(ctx, wire).toTry.get,
            samples = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ModelUsageSlice_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // observedAt: #str
      // processStartedAt: #str
      // windowStartAt: #str
      // windowEndAt: #str
      // samples: #lst[chronicle.api/:#ModelUsageSlice]
      5
    }
  
    def baboonDomainVersion: String = ModelUsageResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ModelUsageResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ModelUsageResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ModelUsageResult]] = Lazy(ModelUsageResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ModelUsageResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ModelUsageResult] = LazyInstance.value
  }
}