import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.worker {
  final case class ModelSelection(
    provider: String,
    model: String,
    thinkingLevel: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ModelSelection.baboonDomainVersion
    override def baboonDomainIdentifier: String = ModelSelection.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ModelSelection.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ModelSelection.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ModelSelection.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ModelSelection.baboonMinReaderVersions
  }
  
  object ModelSelection {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.worker"
    def baboonTypeIdentifier: String = "rites.worker/:#ModelSelection"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ModelSelection] = ModelSelection_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ModelSelection] = ModelSelection_UEBACodec.instance
  }
  
  object ModelSelection_JsonCodec extends BaboonJsonCodec.BaseGenerated[ModelSelection, BaboonJsonCodec[ModelSelection]] {
    def encode(ctx: BaboonCodecContext, value: ModelSelection): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "provider" -> Json.fromString(value.provider),
        "model" -> Json.fromString(value.model),
        "thinkingLevel" -> Json.fromString(value.thinkingLevel)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ModelSelection] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            provider <- getField(jsonObject, "provider").flatMap(v => decodeString(v.hcursor))
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            thinkingLevel <- getField(jsonObject, "thinkingLevel").flatMap(v => decodeString(v.hcursor))
          } yield ModelSelection(provider,model,thinkingLevel)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ModelSelection: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ModelSelection.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ModelSelection.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ModelSelection.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ModelSelection]] = Lazy(ModelSelection_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ModelSelection]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ModelSelection] = LazyInstance.value
  }
  
  
  object ModelSelection_UEBACodec extends BaboonBinCodec.BaseGenerated[ModelSelection, BaboonBinCodec[ModelSelection]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ModelSelection): Unit = {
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
        BaboonBinTools.writeString(writer, value.provider)
        BaboonBinTools.writeString(writer, value.model)
        BaboonBinTools.writeString(writer, value.thinkingLevel)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ModelSelection] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ModelSelection(
            provider = _root_.ponygirls.wire.Ueba.string(wire),
            model = _root_.ponygirls.wire.Ueba.string(wire),
            thinkingLevel = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // provider: #str
      // model: #str
      // thinkingLevel: #str
      3
    }
  
    def baboonDomainVersion: String = ModelSelection.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ModelSelection.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ModelSelection.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ModelSelection]] = Lazy(ModelSelection_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ModelSelection]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ModelSelection] = LazyInstance.value
  }
}