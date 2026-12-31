import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class ModelInfo(
    id: String,
    provider: String,
    model: String,
    thinkingLevel: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ModelInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = ModelInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ModelInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ModelInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ModelInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ModelInfo.baboonMinReaderVersions
  }
  
  object ModelInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#ModelInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ModelInfo] = ModelInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ModelInfo] = ModelInfo_UEBACodec.instance
  }
  
  object ModelInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[ModelInfo, BaboonJsonCodec[ModelInfo]] {
    def encode(ctx: BaboonCodecContext, value: ModelInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "provider" -> Json.fromString(value.provider),
        "model" -> Json.fromString(value.model),
        "thinkingLevel" -> Json.fromString(value.thinkingLevel)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ModelInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            provider <- getField(jsonObject, "provider").flatMap(v => decodeString(v.hcursor))
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            thinkingLevel <- getField(jsonObject, "thinkingLevel").flatMap(v => decodeString(v.hcursor))
          } yield ModelInfo(id,provider,model,thinkingLevel)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ModelInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ModelInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ModelInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ModelInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ModelInfo]] = Lazy(ModelInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ModelInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ModelInfo] = LazyInstance.value
  }
  
  
  object ModelInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[ModelInfo, BaboonBinCodec[ModelInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ModelInfo): Unit = {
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
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // provider: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.provider)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
              // thinkingLevel: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.thinkingLevel)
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
        BaboonBinTools.writeString(writer, value.id)
        BaboonBinTools.writeString(writer, value.provider)
        BaboonBinTools.writeString(writer, value.model)
        BaboonBinTools.writeString(writer, value.thinkingLevel)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ModelInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ModelInfo(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            provider = _root_.ponygirls.wire.Ueba.string(wire),
            model = _root_.ponygirls.wire.Ueba.string(wire),
            thinkingLevel = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // provider: #str
      // model: #str
      // thinkingLevel: #str
      4
    }
  
    def baboonDomainVersion: String = ModelInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ModelInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ModelInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ModelInfo]] = Lazy(ModelInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ModelInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ModelInfo] = LazyInstance.value
  }
}