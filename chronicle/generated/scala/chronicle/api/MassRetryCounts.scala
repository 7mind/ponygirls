import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class MassRetryCounts(
    requeued: Long,
    renewed: Long,
    renewedWindows: Long,
    renewedWithoutWindowCount: Long,
    retry: RetryFailedCounts
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MassRetryCounts.baboonDomainVersion
    override def baboonDomainIdentifier: String = MassRetryCounts.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MassRetryCounts.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MassRetryCounts.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MassRetryCounts.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MassRetryCounts.baboonMinReaderVersions
  }
  
  object MassRetryCounts {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MassRetryCounts"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MassRetryCounts] = MassRetryCounts_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MassRetryCounts] = MassRetryCounts_UEBACodec.instance
  }
  
  object MassRetryCounts_JsonCodec extends BaboonJsonCodec.BaseGenerated[MassRetryCounts, BaboonJsonCodec[MassRetryCounts]] {
    def encode(ctx: BaboonCodecContext, value: MassRetryCounts): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requeued" -> Json.fromString(value.requeued.toString),
        "renewed" -> Json.fromString(value.renewed.toString),
        "renewedWindows" -> Json.fromString(value.renewedWindows.toString),
        "renewedWithoutWindowCount" -> Json.fromString(value.renewedWithoutWindowCount.toString),
        "retry" -> RetryFailedCounts_JsonCodec.instance.encode(ctx, value.retry)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MassRetryCounts] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requeued <- getField(jsonObject, "requeued").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            renewed <- getField(jsonObject, "renewed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            renewedWindows <- getField(jsonObject, "renewedWindows").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            renewedWithoutWindowCount <- getField(jsonObject, "renewedWithoutWindowCount").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            retry <- getField(jsonObject, "retry").flatMap(v => RetryFailedCounts_JsonCodec.circeDecoder(v.hcursor))
          } yield MassRetryCounts(requeued,renewed,renewedWindows,renewedWithoutWindowCount,retry)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MassRetryCounts: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MassRetryCounts.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryCounts.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryCounts.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MassRetryCounts]] = Lazy(MassRetryCounts_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MassRetryCounts]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MassRetryCounts] = LazyInstance.value
  }
  
  
  object MassRetryCounts_UEBACodec extends BaboonBinCodec.BaseGenerated[MassRetryCounts, BaboonBinCodec[MassRetryCounts]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MassRetryCounts): Unit = {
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
              // requeued: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.requeued)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // renewed: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.renewed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // renewedWindows: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.renewedWindows)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // renewedWithoutWindowCount: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.renewedWithoutWindowCount)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // retry: chronicle.api/:#RetryFailedCounts
              val before = writeMemoryStream.size()
              RetryFailedCounts_UEBACodec.instance.encode(ctx, fakeWriter, value.retry)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 57, "Invalid UEBA field length: " + length)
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
        writer.writeLong(value.requeued)
        writer.writeLong(value.renewed)
        writer.writeLong(value.renewedWindows)
        writer.writeLong(value.renewedWithoutWindowCount)
        RetryFailedCounts_UEBACodec.instance.encode(ctx, writer, value.retry)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MassRetryCounts] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MassRetryCounts(
            requeued = wire.readLong(),
            renewed = wire.readLong(),
            renewedWindows = wire.readLong(),
            renewedWithoutWindowCount = wire.readLong(),
            retry = RetryFailedCounts_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = MassRetryCounts.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryCounts.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryCounts.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MassRetryCounts]] = Lazy(MassRetryCounts_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MassRetryCounts]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MassRetryCounts] = LazyInstance.value
  }
}