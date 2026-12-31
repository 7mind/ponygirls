import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingProvenance(
    model: String,
    count: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingProvenance.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingProvenance.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingProvenance.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingProvenance.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingProvenance.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingProvenance.baboonMinReaderVersions
  }
  
  object IndexingProvenance {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingProvenance"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingProvenance] = IndexingProvenance_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingProvenance] = IndexingProvenance_UEBACodec.instance
  }
  
  object IndexingProvenance_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingProvenance, BaboonJsonCodec[IndexingProvenance]] {
    def encode(ctx: BaboonCodecContext, value: IndexingProvenance): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "model" -> Json.fromString(value.model),
        "count" -> Json.fromString(value.count.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingProvenance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            count <- getField(jsonObject, "count").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield IndexingProvenance(model,count)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingProvenance: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingProvenance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingProvenance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingProvenance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingProvenance]] = Lazy(IndexingProvenance_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingProvenance]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingProvenance] = LazyInstance.value
  }
  
  
  object IndexingProvenance_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingProvenance, BaboonBinCodec[IndexingProvenance]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingProvenance): Unit = {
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
              // count: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.count)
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
        writer.writeLong(value.count)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingProvenance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingProvenance(
            model = _root_.ponygirls.wire.Ueba.string(wire),
            count = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // model: #str
      1
    }
  
    def baboonDomainVersion: String = IndexingProvenance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingProvenance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingProvenance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingProvenance]] = Lazy(IndexingProvenance_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingProvenance]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingProvenance] = LazyInstance.value
  }
}