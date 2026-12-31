import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class RetryFailedCounts(
    eligibleCurrentFailed: Long,
    supersededRevisionFailed: Long,
    obsoleteProfileFailed: Long,
    supersededRevisionAndProfileFailed: Long,
    unchangedQueued: Long,
    unchangedRunning: Long,
    unchangedComplete: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RetryFailedCounts.baboonDomainVersion
    override def baboonDomainIdentifier: String = RetryFailedCounts.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RetryFailedCounts.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RetryFailedCounts.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RetryFailedCounts.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RetryFailedCounts.baboonMinReaderVersions
  }
  
  object RetryFailedCounts {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#RetryFailedCounts"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RetryFailedCounts] = RetryFailedCounts_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RetryFailedCounts] = RetryFailedCounts_UEBACodec.instance
  }
  
  object RetryFailedCounts_JsonCodec extends BaboonJsonCodec.BaseGenerated[RetryFailedCounts, BaboonJsonCodec[RetryFailedCounts]] {
    def encode(ctx: BaboonCodecContext, value: RetryFailedCounts): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "eligibleCurrentFailed" -> Json.fromString(value.eligibleCurrentFailed.toString),
        "supersededRevisionFailed" -> Json.fromString(value.supersededRevisionFailed.toString),
        "obsoleteProfileFailed" -> Json.fromString(value.obsoleteProfileFailed.toString),
        "supersededRevisionAndProfileFailed" -> Json.fromString(value.supersededRevisionAndProfileFailed.toString),
        "unchangedQueued" -> Json.fromString(value.unchangedQueued.toString),
        "unchangedRunning" -> Json.fromString(value.unchangedRunning.toString),
        "unchangedComplete" -> Json.fromString(value.unchangedComplete.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RetryFailedCounts] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            eligibleCurrentFailed <- getField(jsonObject, "eligibleCurrentFailed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            supersededRevisionFailed <- getField(jsonObject, "supersededRevisionFailed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            obsoleteProfileFailed <- getField(jsonObject, "obsoleteProfileFailed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            supersededRevisionAndProfileFailed <- getField(jsonObject, "supersededRevisionAndProfileFailed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            unchangedQueued <- getField(jsonObject, "unchangedQueued").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            unchangedRunning <- getField(jsonObject, "unchangedRunning").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            unchangedComplete <- getField(jsonObject, "unchangedComplete").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield RetryFailedCounts(eligibleCurrentFailed,supersededRevisionFailed,obsoleteProfileFailed,supersededRevisionAndProfileFailed,unchangedQueued,unchangedRunning,unchangedComplete)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetryFailedCounts: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RetryFailedCounts.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetryFailedCounts.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetryFailedCounts.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RetryFailedCounts]] = Lazy(RetryFailedCounts_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RetryFailedCounts]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RetryFailedCounts] = LazyInstance.value
  }
  
  
  object RetryFailedCounts_UEBACodec extends BaboonBinCodec.BaseGenerated[RetryFailedCounts, BaboonBinCodec[RetryFailedCounts]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RetryFailedCounts): Unit = {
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
              // eligibleCurrentFailed: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.eligibleCurrentFailed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // supersededRevisionFailed: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.supersededRevisionFailed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // obsoleteProfileFailed: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.obsoleteProfileFailed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // supersededRevisionAndProfileFailed: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.supersededRevisionAndProfileFailed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // unchangedQueued: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.unchangedQueued)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // unchangedRunning: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.unchangedRunning)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // unchangedComplete: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.unchangedComplete)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        writer.writeLong(value.eligibleCurrentFailed)
        writer.writeLong(value.supersededRevisionFailed)
        writer.writeLong(value.obsoleteProfileFailed)
        writer.writeLong(value.supersededRevisionAndProfileFailed)
        writer.writeLong(value.unchangedQueued)
        writer.writeLong(value.unchangedRunning)
        writer.writeLong(value.unchangedComplete)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RetryFailedCounts] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RetryFailedCounts(
            eligibleCurrentFailed = wire.readLong(),
            supersededRevisionFailed = wire.readLong(),
            obsoleteProfileFailed = wire.readLong(),
            supersededRevisionAndProfileFailed = wire.readLong(),
            unchangedQueued = wire.readLong(),
            unchangedRunning = wire.readLong(),
            unchangedComplete = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = RetryFailedCounts.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetryFailedCounts.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetryFailedCounts.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RetryFailedCounts]] = Lazy(RetryFailedCounts_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RetryFailedCounts]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RetryFailedCounts] = LazyInstance.value
  }
}