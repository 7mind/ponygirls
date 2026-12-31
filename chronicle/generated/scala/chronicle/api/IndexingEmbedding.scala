import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingEmbedding(
    model: String,
    revision: String,
    embeddedPieces: Long,
    pendingPieces: Long,
    waitingSessions: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingEmbedding.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingEmbedding.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingEmbedding.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingEmbedding.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingEmbedding.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingEmbedding.baboonMinReaderVersions
  }
  
  object IndexingEmbedding {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingEmbedding"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingEmbedding] = IndexingEmbedding_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingEmbedding] = IndexingEmbedding_UEBACodec.instance
  }
  
  object IndexingEmbedding_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingEmbedding, BaboonJsonCodec[IndexingEmbedding]] {
    def encode(ctx: BaboonCodecContext, value: IndexingEmbedding): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "model" -> Json.fromString(value.model),
        "revision" -> Json.fromString(value.revision),
        "embeddedPieces" -> Json.fromString(value.embeddedPieces.toString),
        "pendingPieces" -> Json.fromString(value.pendingPieces.toString),
        "waitingSessions" -> Json.fromString(value.waitingSessions.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingEmbedding] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => decodeString(v.hcursor))
            embeddedPieces <- getField(jsonObject, "embeddedPieces").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            pendingPieces <- getField(jsonObject, "pendingPieces").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            waitingSessions <- getField(jsonObject, "waitingSessions").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield IndexingEmbedding(model,revision,embeddedPieces,pendingPieces,waitingSessions)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingEmbedding: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingEmbedding.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingEmbedding.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingEmbedding.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingEmbedding]] = Lazy(IndexingEmbedding_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingEmbedding]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingEmbedding] = LazyInstance.value
  }
  
  
  object IndexingEmbedding_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingEmbedding, BaboonBinCodec[IndexingEmbedding]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingEmbedding): Unit = {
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
              // model: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.model)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // embeddedPieces: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.embeddedPieces)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // pendingPieces: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.pendingPieces)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // waitingSessions: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.waitingSessions)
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
        BaboonBinTools.writeString(writer, value.model)
        BaboonBinTools.writeString(writer, value.revision)
        writer.writeLong(value.embeddedPieces)
        writer.writeLong(value.pendingPieces)
        writer.writeLong(value.waitingSessions)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingEmbedding] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingEmbedding(
            model = _root_.ponygirls.wire.Ueba.string(wire),
            revision = _root_.ponygirls.wire.Ueba.string(wire),
            embeddedPieces = wire.readLong(),
            pendingPieces = wire.readLong(),
            waitingSessions = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // model: #str
      // revision: #str
      2
    }
  
    def baboonDomainVersion: String = IndexingEmbedding.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingEmbedding.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingEmbedding.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingEmbedding]] = Lazy(IndexingEmbedding_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingEmbedding]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingEmbedding] = LazyInstance.value
  }
}