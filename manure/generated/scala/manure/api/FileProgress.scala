import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class FileProgress(
    path: String,
    size: Long,
    receivedBytes: Long,
    receivedRanges: List[ByteRange]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FileProgress.baboonDomainVersion
    override def baboonDomainIdentifier: String = FileProgress.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FileProgress.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FileProgress.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FileProgress.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FileProgress.baboonMinReaderVersions
  }
  
  object FileProgress {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#FileProgress"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FileProgress] = FileProgress_JsonCodec.instance
    def codecUeba: BaboonBinCodec[FileProgress] = FileProgress_UEBACodec.instance
  }
  
  object FileProgress_JsonCodec extends BaboonJsonCodec.BaseGenerated[FileProgress, BaboonJsonCodec[FileProgress]] {
    def encode(ctx: BaboonCodecContext, value: FileProgress): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "path" -> Json.fromString(value.path),
        "size" -> Json.fromString(value.size.toString),
        "receivedBytes" -> Json.fromString(value.receivedBytes.toString),
        "receivedRanges" -> Json.fromValues(value.receivedRanges.map(e => ByteRange_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FileProgress] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            path <- getField(jsonObject, "path").flatMap(v => decodeString(v.hcursor))
            size <- getField(jsonObject, "size").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            receivedBytes <- getField(jsonObject, "receivedBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            receivedRanges <- getField(jsonObject, "receivedRanges").flatMap(v => decodeList(ByteRange_JsonCodec.circeDecoder)(v.hcursor))
          } yield FileProgress(path,size,receivedBytes,receivedRanges)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FileProgress: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FileProgress.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FileProgress.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FileProgress.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FileProgress]] = Lazy(FileProgress_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FileProgress]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FileProgress] = LazyInstance.value
  }
  
  
  object FileProgress_UEBACodec extends BaboonBinCodec.BaseGenerated[FileProgress, BaboonBinCodec[FileProgress]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: FileProgress): Unit = {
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
              // size: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.size)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // receivedBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.receivedBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // receivedRanges: #lst[manure.api/:#ByteRange]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.receivedRanges.size)
              value.receivedRanges.foreach {
                i =>
                  ByteRange_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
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
        BaboonBinTools.writeString(writer, value.path)
        writer.writeLong(value.size)
        writer.writeLong(value.receivedBytes)
        writer.writeInt(value.receivedRanges.size)
        value.receivedRanges.foreach {
          i =>
            ByteRange_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, FileProgress] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          FileProgress(
            path = _root_.ponygirls.wire.Ueba.string(wire),
            size = wire.readLong(),
            receivedBytes = wire.readLong(),
            receivedRanges = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ByteRange_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // path: #str
      // receivedRanges: #lst[manure.api/:#ByteRange]
      2
    }
  
    def baboonDomainVersion: String = FileProgress.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FileProgress.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FileProgress.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[FileProgress]] = Lazy(FileProgress_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[FileProgress]] = cachedLazyInstance
    override def instance: BaboonBinCodec[FileProgress] = LazyInstance.value
  }
}