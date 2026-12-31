import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingSessions(
    total: Long,
    indexedCurrent: Long,
    olderProfile: Long,
    awaiting: Long,
    queued: Long,
    running: Long,
    failed: Long,
    orphaned: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingSessions.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingSessions.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingSessions.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingSessions.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingSessions.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingSessions.baboonMinReaderVersions
  }
  
  object IndexingSessions {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingSessions"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingSessions] = IndexingSessions_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingSessions] = IndexingSessions_UEBACodec.instance
  }
  
  object IndexingSessions_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingSessions, BaboonJsonCodec[IndexingSessions]] {
    def encode(ctx: BaboonCodecContext, value: IndexingSessions): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "total" -> Json.fromString(value.total.toString),
        "indexedCurrent" -> Json.fromString(value.indexedCurrent.toString),
        "olderProfile" -> Json.fromString(value.olderProfile.toString),
        "awaiting" -> Json.fromString(value.awaiting.toString),
        "queued" -> Json.fromString(value.queued.toString),
        "running" -> Json.fromString(value.running.toString),
        "failed" -> Json.fromString(value.failed.toString),
        "orphaned" -> Json.fromString(value.orphaned.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingSessions] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            indexedCurrent <- getField(jsonObject, "indexedCurrent").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            olderProfile <- getField(jsonObject, "olderProfile").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            awaiting <- getField(jsonObject, "awaiting").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            queued <- getField(jsonObject, "queued").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            running <- getField(jsonObject, "running").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            orphaned <- getField(jsonObject, "orphaned").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield IndexingSessions(total,indexedCurrent,olderProfile,awaiting,queued,running,failed,orphaned)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingSessions: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingSessions.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingSessions.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingSessions.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingSessions]] = Lazy(IndexingSessions_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingSessions]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingSessions] = LazyInstance.value
  }
  
  
  object IndexingSessions_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingSessions, BaboonBinCodec[IndexingSessions]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingSessions): Unit = {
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
              // indexedCurrent: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.indexedCurrent)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // olderProfile: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.olderProfile)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // awaiting: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.awaiting)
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
              // orphaned: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.orphaned)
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
        writer.writeLong(value.indexedCurrent)
        writer.writeLong(value.olderProfile)
        writer.writeLong(value.awaiting)
        writer.writeLong(value.queued)
        writer.writeLong(value.running)
        writer.writeLong(value.failed)
        writer.writeLong(value.orphaned)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingSessions] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingSessions(
            total = wire.readLong(),
            indexedCurrent = wire.readLong(),
            olderProfile = wire.readLong(),
            awaiting = wire.readLong(),
            queued = wire.readLong(),
            running = wire.readLong(),
            failed = wire.readLong(),
            orphaned = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = IndexingSessions.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingSessions.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingSessions.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingSessions]] = Lazy(IndexingSessions_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingSessions]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingSessions] = LazyInstance.value
  }
}