import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class CollectorCounters(
    discovered: Int,
    scanned: Int,
    waiting: Int,
    excluded: Int,
    unchanged: Int,
    enqueued: Int,
    uploaded: Int,
    uploadFailures: Int,
    quarantined: Int,
    pending: Int,
    stopped: Int,
    conflicts: Int,
    scannedBytes: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CollectorCounters.baboonDomainVersion
    override def baboonDomainIdentifier: String = CollectorCounters.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CollectorCounters.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CollectorCounters.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CollectorCounters.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CollectorCounters.baboonMinReaderVersions
  }
  
  object CollectorCounters {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#CollectorCounters"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CollectorCounters] = CollectorCounters_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CollectorCounters] = CollectorCounters_UEBACodec.instance
  }
  
  object CollectorCounters_JsonCodec extends BaboonJsonCodec.BaseGenerated[CollectorCounters, BaboonJsonCodec[CollectorCounters]] {
    def encode(ctx: BaboonCodecContext, value: CollectorCounters): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "discovered" -> Json.fromInt(value.discovered),
        "scanned" -> Json.fromInt(value.scanned),
        "waiting" -> Json.fromInt(value.waiting),
        "excluded" -> Json.fromInt(value.excluded),
        "unchanged" -> Json.fromInt(value.unchanged),
        "enqueued" -> Json.fromInt(value.enqueued),
        "uploaded" -> Json.fromInt(value.uploaded),
        "uploadFailures" -> Json.fromInt(value.uploadFailures),
        "quarantined" -> Json.fromInt(value.quarantined),
        "pending" -> Json.fromInt(value.pending),
        "stopped" -> Json.fromInt(value.stopped),
        "conflicts" -> Json.fromInt(value.conflicts),
        "scannedBytes" -> Json.fromString(value.scannedBytes.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CollectorCounters] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            discovered <- getField(jsonObject, "discovered").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            scanned <- getField(jsonObject, "scanned").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            waiting <- getField(jsonObject, "waiting").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            excluded <- getField(jsonObject, "excluded").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            unchanged <- getField(jsonObject, "unchanged").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            enqueued <- getField(jsonObject, "enqueued").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            uploaded <- getField(jsonObject, "uploaded").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            uploadFailures <- getField(jsonObject, "uploadFailures").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            quarantined <- getField(jsonObject, "quarantined").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            stopped <- getField(jsonObject, "stopped").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            conflicts <- getField(jsonObject, "conflicts").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            scannedBytes <- getField(jsonObject, "scannedBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield CollectorCounters(discovered,scanned,waiting,excluded,unchanged,enqueued,uploaded,uploadFailures,quarantined,pending,stopped,conflicts,scannedBytes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CollectorCounters: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CollectorCounters.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorCounters.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorCounters.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CollectorCounters]] = Lazy(CollectorCounters_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CollectorCounters]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CollectorCounters] = LazyInstance.value
  }
  
  
  object CollectorCounters_UEBACodec extends BaboonBinCodec.BaseGenerated[CollectorCounters, BaboonBinCodec[CollectorCounters]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CollectorCounters): Unit = {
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
              // discovered: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.discovered)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // scanned: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.scanned)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // waiting: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.waiting)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // excluded: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.excluded)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // unchanged: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.unchanged)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // enqueued: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.enqueued)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // uploaded: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.uploaded)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // uploadFailures: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.uploadFailures)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // quarantined: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.quarantined)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // pending: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.pending)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // stopped: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.stopped)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // conflicts: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.conflicts)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // scannedBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.scannedBytes)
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
        writer.writeInt(value.discovered)
        writer.writeInt(value.scanned)
        writer.writeInt(value.waiting)
        writer.writeInt(value.excluded)
        writer.writeInt(value.unchanged)
        writer.writeInt(value.enqueued)
        writer.writeInt(value.uploaded)
        writer.writeInt(value.uploadFailures)
        writer.writeInt(value.quarantined)
        writer.writeInt(value.pending)
        writer.writeInt(value.stopped)
        writer.writeInt(value.conflicts)
        writer.writeLong(value.scannedBytes)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CollectorCounters] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CollectorCounters(
            discovered = wire.readInt(),
            scanned = wire.readInt(),
            waiting = wire.readInt(),
            excluded = wire.readInt(),
            unchanged = wire.readInt(),
            enqueued = wire.readInt(),
            uploaded = wire.readInt(),
            uploadFailures = wire.readInt(),
            quarantined = wire.readInt(),
            pending = wire.readInt(),
            stopped = wire.readInt(),
            conflicts = wire.readInt(),
            scannedBytes = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = CollectorCounters.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorCounters.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorCounters.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CollectorCounters]] = Lazy(CollectorCounters_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CollectorCounters]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CollectorCounters] = LazyInstance.value
  }
}