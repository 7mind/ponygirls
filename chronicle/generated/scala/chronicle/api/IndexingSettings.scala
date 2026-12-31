import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingSettings(
    annotationSessions: Int,
    embeddingRequests: Int,
    embeddingBatchSize: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingSettings.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingSettings.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingSettings.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingSettings.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingSettings.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingSettings.baboonMinReaderVersions
  }
  
  object IndexingSettings {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingSettings"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingSettings] = IndexingSettings_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingSettings] = IndexingSettings_UEBACodec.instance
  }
  
  object IndexingSettings_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingSettings, BaboonJsonCodec[IndexingSettings]] {
    def encode(ctx: BaboonCodecContext, value: IndexingSettings): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "annotationSessions" -> Json.fromInt(value.annotationSessions),
        "embeddingRequests" -> Json.fromInt(value.embeddingRequests),
        "embeddingBatchSize" -> Json.fromInt(value.embeddingBatchSize)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingSettings] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            annotationSessions <- getField(jsonObject, "annotationSessions").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            embeddingRequests <- getField(jsonObject, "embeddingRequests").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            embeddingBatchSize <- getField(jsonObject, "embeddingBatchSize").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield IndexingSettings(annotationSessions,embeddingRequests,embeddingBatchSize)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingSettings: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingSettings.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingSettings.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingSettings.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingSettings]] = Lazy(IndexingSettings_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingSettings]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingSettings] = LazyInstance.value
  }
  
  
  object IndexingSettings_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingSettings, BaboonBinCodec[IndexingSettings]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingSettings): Unit = {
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
              // annotationSessions: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.annotationSessions)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // embeddingRequests: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.embeddingRequests)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // embeddingBatchSize: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.embeddingBatchSize)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.annotationSessions)
        writer.writeInt(value.embeddingRequests)
        writer.writeInt(value.embeddingBatchSize)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingSettings] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingSettings(
            annotationSessions = wire.readInt(),
            embeddingRequests = wire.readInt(),
            embeddingBatchSize = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = IndexingSettings.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingSettings.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingSettings.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingSettings]] = Lazy(IndexingSettings_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingSettings]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingSettings] = LazyInstance.value
  }
}