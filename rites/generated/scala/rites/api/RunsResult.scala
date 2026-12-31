import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class RunsResult(
    items: List[RunInfo]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RunsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RunsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RunsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RunsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RunsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RunsResult.baboonMinReaderVersions
  }
  
  object RunsResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#RunsResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RunsResult] = RunsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RunsResult] = RunsResult_UEBACodec.instance
  }
  
  object RunsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RunsResult, BaboonJsonCodec[RunsResult]] {
    def encode(ctx: BaboonCodecContext, value: RunsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "items" -> Json.fromValues(value.items.map(e => RunInfo_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RunsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            items <- getField(jsonObject, "items").flatMap(v => decodeList(RunInfo_JsonCodec.circeDecoder)(v.hcursor))
          } yield RunsResult(items)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RunsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RunsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RunsResult]] = Lazy(RunsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RunsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RunsResult] = LazyInstance.value
  }
  
  
  object RunsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RunsResult, BaboonBinCodec[RunsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RunsResult): Unit = {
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
              // items: #lst[rites.api/:#RunInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.items.size)
              value.items.foreach {
                i =>
                  RunInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.items.size)
        value.items.foreach {
          i =>
            RunInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RunsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RunsResult(
            items = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RunInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // items: #lst[rites.api/:#RunInfo]
      1
    }
  
    def baboonDomainVersion: String = RunsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RunsResult]] = Lazy(RunsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RunsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RunsResult] = LazyInstance.value
  }
}