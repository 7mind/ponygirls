import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingTagging(
    totalPassages: Long,
    taggedSessions: Long,
    totalTags: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingTagging.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingTagging.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingTagging.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingTagging.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingTagging.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingTagging.baboonMinReaderVersions
  }
  
  object IndexingTagging {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingTagging"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingTagging] = IndexingTagging_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingTagging] = IndexingTagging_UEBACodec.instance
  }
  
  object IndexingTagging_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingTagging, BaboonJsonCodec[IndexingTagging]] {
    def encode(ctx: BaboonCodecContext, value: IndexingTagging): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "totalPassages" -> Json.fromString(value.totalPassages.toString),
        "taggedSessions" -> Json.fromString(value.taggedSessions.toString),
        "totalTags" -> Json.fromString(value.totalTags.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingTagging] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            totalPassages <- getField(jsonObject, "totalPassages").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            taggedSessions <- getField(jsonObject, "taggedSessions").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            totalTags <- getField(jsonObject, "totalTags").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield IndexingTagging(totalPassages,taggedSessions,totalTags)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingTagging: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingTagging.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingTagging.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingTagging.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingTagging]] = Lazy(IndexingTagging_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingTagging]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingTagging] = LazyInstance.value
  }
  
  
  object IndexingTagging_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingTagging, BaboonBinCodec[IndexingTagging]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingTagging): Unit = {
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
              // totalPassages: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.totalPassages)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // taggedSessions: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.taggedSessions)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // totalTags: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.totalTags)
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
        writer.writeLong(value.totalPassages)
        writer.writeLong(value.taggedSessions)
        writer.writeLong(value.totalTags)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingTagging] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingTagging(
            totalPassages = wire.readLong(),
            taggedSessions = wire.readLong(),
            totalTags = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = IndexingTagging.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingTagging.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingTagging.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingTagging]] = Lazy(IndexingTagging_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingTagging]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingTagging] = LazyInstance.value
  }
}