import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class JobCounts(
    total: Long,
    queued: Long,
    running: Long,
    failed: Long,
    complete: Long,
    activeRunning: Long,
    expiredRunning: Long,
    unleasedRunning: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = JobCounts.baboonDomainVersion
    override def baboonDomainIdentifier: String = JobCounts.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = JobCounts.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = JobCounts.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = JobCounts.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = JobCounts.baboonMinReaderVersions
  }
  
  object JobCounts {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#JobCounts"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[JobCounts] = JobCounts_JsonCodec.instance
    def codecUeba: BaboonBinCodec[JobCounts] = JobCounts_UEBACodec.instance
  }
  
  object JobCounts_JsonCodec extends BaboonJsonCodec.BaseGenerated[JobCounts, BaboonJsonCodec[JobCounts]] {
    def encode(ctx: BaboonCodecContext, value: JobCounts): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "total" -> Json.fromString(value.total.toString),
        "queued" -> Json.fromString(value.queued.toString),
        "running" -> Json.fromString(value.running.toString),
        "failed" -> Json.fromString(value.failed.toString),
        "complete" -> Json.fromString(value.complete.toString),
        "activeRunning" -> Json.fromString(value.activeRunning.toString),
        "expiredRunning" -> Json.fromString(value.expiredRunning.toString),
        "unleasedRunning" -> Json.fromString(value.unleasedRunning.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, JobCounts] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            queued <- getField(jsonObject, "queued").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            running <- getField(jsonObject, "running").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            complete <- getField(jsonObject, "complete").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            activeRunning <- getField(jsonObject, "activeRunning").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            expiredRunning <- getField(jsonObject, "expiredRunning").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            unleasedRunning <- getField(jsonObject, "unleasedRunning").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield JobCounts(total,queued,running,failed,complete,activeRunning,expiredRunning,unleasedRunning)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to JobCounts: object expected"))
      }
    }
  
    def baboonDomainVersion: String = JobCounts.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JobCounts.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JobCounts.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[JobCounts]] = Lazy(JobCounts_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[JobCounts]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[JobCounts] = LazyInstance.value
  }
  
  
  object JobCounts_UEBACodec extends BaboonBinCodec.BaseGenerated[JobCounts, BaboonBinCodec[JobCounts]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: JobCounts): Unit = {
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
              // total: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // queued: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.queued)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // running: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.running)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // failed: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.failed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // complete: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.complete)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // activeRunning: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.activeRunning)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // expiredRunning: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.expiredRunning)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // unleasedRunning: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.unleasedRunning)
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
        writer.writeLong(value.total)
        writer.writeLong(value.queued)
        writer.writeLong(value.running)
        writer.writeLong(value.failed)
        writer.writeLong(value.complete)
        writer.writeLong(value.activeRunning)
        writer.writeLong(value.expiredRunning)
        writer.writeLong(value.unleasedRunning)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, JobCounts] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          JobCounts(
            total = wire.readLong(),
            queued = wire.readLong(),
            running = wire.readLong(),
            failed = wire.readLong(),
            complete = wire.readLong(),
            activeRunning = wire.readLong(),
            expiredRunning = wire.readLong(),
            unleasedRunning = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = JobCounts.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JobCounts.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JobCounts.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[JobCounts]] = Lazy(JobCounts_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[JobCounts]] = cachedLazyInstance
    override def instance: BaboonBinCodec[JobCounts] = LazyInstance.value
  }
}