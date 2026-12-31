import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.worker {
  final case class RunResult(
    protocolVersion: String,
    runId: UUID,
    outcome: RunOutcome,
    failureCode: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RunResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RunResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RunResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RunResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RunResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RunResult.baboonMinReaderVersions
  }
  
  object RunResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.worker"
    def baboonTypeIdentifier: String = "rites.worker/:#RunResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RunResult] = RunResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RunResult] = RunResult_UEBACodec.instance
  }
  
  object RunResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RunResult, BaboonJsonCodec[RunResult]] {
    def encode(ctx: BaboonCodecContext, value: RunResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "protocolVersion" -> Json.fromString(value.protocolVersion),
        "runId" -> Json.fromString(value.runId.toString()),
        "outcome" -> RunOutcome_JsonCodec.instance.encode(ctx, value.outcome),
        "failureCode" -> value.failureCode.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RunResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            protocolVersion <- getField(jsonObject, "protocolVersion").flatMap(v => decodeString(v.hcursor))
            runId <- getField(jsonObject, "runId").flatMap(v => decodeUUID(v.hcursor))
            outcome <- getField(jsonObject, "outcome").flatMap(v => RunOutcome_JsonCodec.circeDecoder(v.hcursor))
            failureCode <- getField(jsonObject, "failureCode").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield RunResult(protocolVersion,runId,outcome,failureCode)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RunResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RunResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RunResult]] = Lazy(RunResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RunResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RunResult] = LazyInstance.value
  }
  
  
  object RunResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RunResult, BaboonBinCodec[RunResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RunResult): Unit = {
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
              // outcome: rites.worker/:#RunOutcome
              val before = writeMemoryStream.size()
              RunOutcome_UEBACodec.instance.encode(ctx, fakeWriter, value.outcome)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // failureCode: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.failureCode.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.failureCode.get)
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
        BaboonBinTools.writeString(writer, value.protocolVersion)
        BaboonBinTools.writeUid(writer, value.runId)
        RunOutcome_UEBACodec.instance.encode(ctx, writer, value.outcome)
        if (value.failureCode.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.failureCode.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RunResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RunResult(
            protocolVersion = _root_.ponygirls.wire.Ueba.string(wire),
            runId = BaboonBinTools.readUid(wire),
            outcome = RunOutcome_UEBACodec.instance.decode(ctx, wire).toTry.get,
            failureCode = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // protocolVersion: #str
      // failureCode: #opt[#str]
      2
    }
  
    def baboonDomainVersion: String = RunResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RunResult]] = Lazy(RunResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RunResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RunResult] = LazyInstance.value
  }
}