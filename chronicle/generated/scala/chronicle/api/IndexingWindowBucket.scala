import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingWindowBucket(
    label: String,
    done: Long,
    queued: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingWindowBucket.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingWindowBucket.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingWindowBucket.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingWindowBucket.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingWindowBucket.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingWindowBucket.baboonMinReaderVersions
  }
  
  object IndexingWindowBucket {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingWindowBucket"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingWindowBucket] = IndexingWindowBucket_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingWindowBucket] = IndexingWindowBucket_UEBACodec.instance
  }
  
  object IndexingWindowBucket_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingWindowBucket, BaboonJsonCodec[IndexingWindowBucket]] {
    def encode(ctx: BaboonCodecContext, value: IndexingWindowBucket): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "label" -> Json.fromString(value.label),
        "done" -> Json.fromString(value.done.toString),
        "queued" -> Json.fromString(value.queued.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingWindowBucket] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
            done <- getField(jsonObject, "done").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            queued <- getField(jsonObject, "queued").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield IndexingWindowBucket(label,done,queued)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingWindowBucket: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingWindowBucket.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingWindowBucket.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingWindowBucket.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingWindowBucket]] = Lazy(IndexingWindowBucket_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingWindowBucket]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingWindowBucket] = LazyInstance.value
  }
  
  
  object IndexingWindowBucket_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingWindowBucket, BaboonBinCodec[IndexingWindowBucket]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingWindowBucket): Unit = {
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
              // label: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.label)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // done: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.done)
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
        BaboonBinTools.writeString(writer, value.label)
        writer.writeLong(value.done)
        writer.writeLong(value.queued)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingWindowBucket] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingWindowBucket(
            label = _root_.ponygirls.wire.Ueba.string(wire),
            done = wire.readLong(),
            queued = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // label: #str
      1
    }
  
    def baboonDomainVersion: String = IndexingWindowBucket.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingWindowBucket.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingWindowBucket.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingWindowBucket]] = Lazy(IndexingWindowBucket_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingWindowBucket]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingWindowBucket] = LazyInstance.value
  }
}