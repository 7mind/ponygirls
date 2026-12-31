import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class SearchSort(
    field: String,
    direction: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchSort.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchSort.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchSort.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchSort.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchSort.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchSort.baboonMinReaderVersions
  }
  
  object SearchSort {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#SearchSort"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchSort] = SearchSort_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchSort] = SearchSort_UEBACodec.instance
  }
  
  object SearchSort_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchSort, BaboonJsonCodec[SearchSort]] {
    def encode(ctx: BaboonCodecContext, value: SearchSort): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "field" -> Json.fromString(value.field),
        "direction" -> Json.fromString(value.direction)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            field <- getField(jsonObject, "field").flatMap(v => decodeString(v.hcursor))
            direction <- getField(jsonObject, "direction").flatMap(v => decodeString(v.hcursor))
          } yield SearchSort(field,direction)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchSort: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchSort.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchSort.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchSort.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchSort]] = Lazy(SearchSort_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchSort]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchSort] = LazyInstance.value
  }
  
  
  object SearchSort_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchSort, BaboonBinCodec[SearchSort]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchSort): Unit = {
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
              // field: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.field)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // direction: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.direction)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.field)
        BaboonBinTools.writeString(writer, value.direction)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchSort(
            field = _root_.ponygirls.wire.Ueba.string(wire),
            direction = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // field: #str
      // direction: #str
      2
    }
  
    def baboonDomainVersion: String = SearchSort.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchSort.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchSort.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchSort]] = Lazy(SearchSort_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchSort]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchSort] = LazyInstance.value
  }
}