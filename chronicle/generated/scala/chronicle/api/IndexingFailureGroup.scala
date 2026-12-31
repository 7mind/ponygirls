import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingFailureGroup(
    stage: String,
    error: String,
    count: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingFailureGroup.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingFailureGroup.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingFailureGroup.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingFailureGroup.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingFailureGroup.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingFailureGroup.baboonMinReaderVersions
  }
  
  object IndexingFailureGroup {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingFailureGroup"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingFailureGroup] = IndexingFailureGroup_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingFailureGroup] = IndexingFailureGroup_UEBACodec.instance
  }
  
  object IndexingFailureGroup_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingFailureGroup, BaboonJsonCodec[IndexingFailureGroup]] {
    def encode(ctx: BaboonCodecContext, value: IndexingFailureGroup): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "stage" -> Json.fromString(value.stage),
        "error" -> Json.fromString(value.error),
        "count" -> Json.fromString(value.count.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingFailureGroup] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            stage <- getField(jsonObject, "stage").flatMap(v => decodeString(v.hcursor))
            error <- getField(jsonObject, "error").flatMap(v => decodeString(v.hcursor))
            count <- getField(jsonObject, "count").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield IndexingFailureGroup(stage,error,count)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingFailureGroup: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingFailureGroup.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingFailureGroup.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingFailureGroup.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingFailureGroup]] = Lazy(IndexingFailureGroup_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingFailureGroup]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingFailureGroup] = LazyInstance.value
  }
  
  
  object IndexingFailureGroup_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingFailureGroup, BaboonBinCodec[IndexingFailureGroup]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingFailureGroup): Unit = {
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
              // stage: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.stage)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // error: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.error)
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
        BaboonBinTools.writeString(writer, value.stage)
        BaboonBinTools.writeString(writer, value.error)
        writer.writeLong(value.count)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingFailureGroup] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingFailureGroup(
            stage = _root_.ponygirls.wire.Ueba.string(wire),
            error = _root_.ponygirls.wire.Ueba.string(wire),
            count = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // stage: #str
      // error: #str
      2
    }
  
    def baboonDomainVersion: String = IndexingFailureGroup.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingFailureGroup.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingFailureGroup.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingFailureGroup]] = Lazy(IndexingFailureGroup_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingFailureGroup]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingFailureGroup] = LazyInstance.value
  }
}