import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class ChunkReceipt(
    path: String,
    offset: Long,
    length: Int,
    receivedBytes: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ChunkReceipt.baboonDomainVersion
    override def baboonDomainIdentifier: String = ChunkReceipt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ChunkReceipt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ChunkReceipt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ChunkReceipt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ChunkReceipt.baboonMinReaderVersions
  }
  
  object ChunkReceipt {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ChunkReceipt"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ChunkReceipt] = ChunkReceipt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ChunkReceipt] = ChunkReceipt_UEBACodec.instance
  }
  
  object ChunkReceipt_JsonCodec extends BaboonJsonCodec.BaseGenerated[ChunkReceipt, BaboonJsonCodec[ChunkReceipt]] {
    def encode(ctx: BaboonCodecContext, value: ChunkReceipt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "path" -> Json.fromString(value.path),
        "offset" -> Json.fromString(value.offset.toString),
        "length" -> Json.fromInt(value.length),
        "receivedBytes" -> Json.fromString(value.receivedBytes.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ChunkReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            path <- getField(jsonObject, "path").flatMap(v => decodeString(v.hcursor))
            offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            length <- getField(jsonObject, "length").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            receivedBytes <- getField(jsonObject, "receivedBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield ChunkReceipt(path,offset,length,receivedBytes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ChunkReceipt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ChunkReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ChunkReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ChunkReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ChunkReceipt]] = Lazy(ChunkReceipt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ChunkReceipt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ChunkReceipt] = LazyInstance.value
  }
  
  
  object ChunkReceipt_UEBACodec extends BaboonBinCodec.BaseGenerated[ChunkReceipt, BaboonBinCodec[ChunkReceipt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ChunkReceipt): Unit = {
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
              // path: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.path)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // offset: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.offset)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // length: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.length)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // receivedBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.receivedBytes)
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
        BaboonBinTools.writeString(writer, value.path)
        writer.writeLong(value.offset)
        writer.writeInt(value.length)
        writer.writeLong(value.receivedBytes)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ChunkReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ChunkReceipt(
            path = _root_.ponygirls.wire.Ueba.string(wire),
            offset = wire.readLong(),
            length = wire.readInt(),
            receivedBytes = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // path: #str
      1
    }
  
    def baboonDomainVersion: String = ChunkReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ChunkReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ChunkReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ChunkReceipt]] = Lazy(ChunkReceipt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ChunkReceipt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ChunkReceipt] = LazyInstance.value
  }
}