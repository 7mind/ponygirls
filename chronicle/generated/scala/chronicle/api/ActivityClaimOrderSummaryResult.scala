import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ActivityClaimOrderSummaryResult(
    observedAt: String,
    queue: ActivityQueue
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityClaimOrderSummaryResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityClaimOrderSummaryResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityClaimOrderSummaryResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityClaimOrderSummaryResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityClaimOrderSummaryResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityClaimOrderSummaryResult.baboonMinReaderVersions
  }
  
  object ActivityClaimOrderSummaryResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityClaimOrderSummaryResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityClaimOrderSummaryResult] = ActivityClaimOrderSummaryResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityClaimOrderSummaryResult] = ActivityClaimOrderSummaryResult_UEBACodec.instance
  }
  
  object ActivityClaimOrderSummaryResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityClaimOrderSummaryResult, BaboonJsonCodec[ActivityClaimOrderSummaryResult]] {
    def encode(ctx: BaboonCodecContext, value: ActivityClaimOrderSummaryResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "observedAt" -> Json.fromString(value.observedAt),
        "queue" -> ActivityQueue_JsonCodec.instance.encode(ctx, value.queue)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityClaimOrderSummaryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeString(v.hcursor))
            queue <- getField(jsonObject, "queue").flatMap(v => ActivityQueue_JsonCodec.circeDecoder(v.hcursor))
          } yield ActivityClaimOrderSummaryResult(observedAt,queue)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityClaimOrderSummaryResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityClaimOrderSummaryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityClaimOrderSummaryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityClaimOrderSummaryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityClaimOrderSummaryResult]] = Lazy(ActivityClaimOrderSummaryResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityClaimOrderSummaryResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityClaimOrderSummaryResult] = LazyInstance.value
  }
  
  
  object ActivityClaimOrderSummaryResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityClaimOrderSummaryResult, BaboonBinCodec[ActivityClaimOrderSummaryResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityClaimOrderSummaryResult): Unit = {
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
              // queue: chronicle.api/:#ActivityQueue
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ActivityQueue_UEBACodec.instance.encode(ctx, fakeWriter, value.queue)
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
        ActivityQueue_UEBACodec.instance.encode(ctx, writer, value.queue)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityClaimOrderSummaryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityClaimOrderSummaryResult(
            observedAt = _root_.ponygirls.wire.Ueba.string(wire),
            queue = ActivityQueue_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // observedAt: #str
      // queue: chronicle.api/:#ActivityQueue
      2
    }
  
    def baboonDomainVersion: String = ActivityClaimOrderSummaryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityClaimOrderSummaryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityClaimOrderSummaryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityClaimOrderSummaryResult]] = Lazy(ActivityClaimOrderSummaryResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityClaimOrderSummaryResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityClaimOrderSummaryResult] = LazyInstance.value
  }
}