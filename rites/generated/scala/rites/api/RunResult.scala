import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class RunResult(
    run: RunInfo
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RunResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RunResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RunResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RunResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RunResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RunResult.baboonMinReaderVersions
  }
  
  object RunResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#RunResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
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
        "run" -> RunInfo_JsonCodec.instance.encode(ctx, value.run)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RunResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            run <- getField(jsonObject, "run").flatMap(v => RunInfo_JsonCodec.circeDecoder(v.hcursor))
          } yield RunResult(run)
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
              // run: rites.api/:#RunInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RunInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.run)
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
        RunInfo_UEBACodec.instance.encode(ctx, writer, value.run)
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
            run = RunInfo_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // run: rites.api/:#RunInfo
      1
    }
  
    def baboonDomainVersion: String = RunResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RunResult]] = Lazy(RunResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RunResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RunResult] = LazyInstance.value
  }
}