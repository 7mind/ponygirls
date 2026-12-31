import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class IndexReading(
    minute: String,
    sources: Long,
    embedded: Long,
    pending: Long,
    failed: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexReading.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexReading.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexReading.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexReading.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexReading.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexReading.baboonMinReaderVersions
  }
  
  object IndexReading {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#IndexReading"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexReading] = IndexReading_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexReading] = IndexReading_UEBACodec.instance
  }
  
  object IndexReading_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexReading, BaboonJsonCodec[IndexReading]] {
    def encode(ctx: BaboonCodecContext, value: IndexReading): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "minute" -> Json.fromString(value.minute),
        "sources" -> Json.fromString(value.sources.toString),
        "embedded" -> Json.fromString(value.embedded.toString),
        "pending" -> Json.fromString(value.pending.toString),
        "failed" -> Json.fromString(value.failed.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexReading] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            minute <- getField(jsonObject, "minute").flatMap(v => decodeString(v.hcursor))
            sources <- getField(jsonObject, "sources").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            embedded <- getField(jsonObject, "embedded").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield IndexReading(minute,sources,embedded,pending,failed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexReading: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexReading.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexReading.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexReading.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexReading]] = Lazy(IndexReading_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexReading]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexReading] = LazyInstance.value
  }
  
  
  object IndexReading_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexReading, BaboonBinCodec[IndexReading]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexReading): Unit = {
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
              // minute: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.minute)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sources: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.sources)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // embedded: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.embedded)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // pending: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.pending)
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
        BaboonBinTools.writeString(writer, value.minute)
        writer.writeLong(value.sources)
        writer.writeLong(value.embedded)
        writer.writeLong(value.pending)
        writer.writeLong(value.failed)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexReading] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexReading(
            minute = _root_.ponygirls.wire.Ueba.string(wire),
            sources = wire.readLong(),
            embedded = wire.readLong(),
            pending = wire.readLong(),
            failed = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // minute: #str
      1
    }
  
    def baboonDomainVersion: String = IndexReading.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexReading.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexReading.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexReading]] = Lazy(IndexReading_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexReading]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexReading] = LazyInstance.value
  }
}