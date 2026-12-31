import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.worker {
  final case class RunRequest(
    protocolVersion: String,
    runId: UUID,
    prompt: String,
    model: ModelSelection
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RunRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = RunRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RunRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RunRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RunRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RunRequest.baboonMinReaderVersions
  }
  
  object RunRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.worker"
    def baboonTypeIdentifier: String = "rites.worker/:#RunRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RunRequest] = RunRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RunRequest] = RunRequest_UEBACodec.instance
  }
  
  object RunRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[RunRequest, BaboonJsonCodec[RunRequest]] {
    def encode(ctx: BaboonCodecContext, value: RunRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "protocolVersion" -> Json.fromString(value.protocolVersion),
        "runId" -> Json.fromString(value.runId.toString()),
        "prompt" -> Json.fromString(value.prompt),
        "model" -> ModelSelection_JsonCodec.instance.encode(ctx, value.model)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RunRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            protocolVersion <- getField(jsonObject, "protocolVersion").flatMap(v => decodeString(v.hcursor))
            runId <- getField(jsonObject, "runId").flatMap(v => decodeUUID(v.hcursor))
            prompt <- getField(jsonObject, "prompt").flatMap(v => decodeString(v.hcursor))
            model <- getField(jsonObject, "model").flatMap(v => ModelSelection_JsonCodec.circeDecoder(v.hcursor))
          } yield RunRequest(protocolVersion,runId,prompt,model)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RunRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RunRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RunRequest]] = Lazy(RunRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RunRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RunRequest] = LazyInstance.value
  }
  
  
  object RunRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[RunRequest, BaboonBinCodec[RunRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RunRequest): Unit = {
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
              // protocolVersion: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.protocolVersion)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // runId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.runId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // prompt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.prompt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // model: rites.worker/:#ModelSelection
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ModelSelection_UEBACodec.instance.encode(ctx, fakeWriter, value.model)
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
        BaboonBinTools.writeString(writer, value.protocolVersion)
        BaboonBinTools.writeUid(writer, value.runId)
        BaboonBinTools.writeString(writer, value.prompt)
        ModelSelection_UEBACodec.instance.encode(ctx, writer, value.model)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RunRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RunRequest(
            protocolVersion = _root_.ponygirls.wire.Ueba.string(wire),
            runId = BaboonBinTools.readUid(wire),
            prompt = _root_.ponygirls.wire.Ueba.string(wire),
            model = ModelSelection_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // protocolVersion: #str
      // prompt: #str
      // model: rites.worker/:#ModelSelection
      3
    }
  
    def baboonDomainVersion: String = RunRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RunRequest]] = Lazy(RunRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RunRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RunRequest] = LazyInstance.value
  }
}