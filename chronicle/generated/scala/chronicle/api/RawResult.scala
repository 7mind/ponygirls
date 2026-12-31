import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class RawResult(
    files: List[RawFile],
    revision: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RawResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RawResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RawResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RawResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RawResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RawResult.baboonMinReaderVersions
  }
  
  object RawResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#RawResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RawResult] = RawResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RawResult] = RawResult_UEBACodec.instance
  }
  
  object RawResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RawResult, BaboonJsonCodec[RawResult]] {
    def encode(ctx: BaboonCodecContext, value: RawResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "files" -> Json.fromValues(value.files.map(e => RawFile_JsonCodec.instance.encode(ctx, e))),
        "revision" -> Json.fromInt(value.revision)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RawResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            files <- getField(jsonObject, "files").flatMap(v => decodeList(RawFile_JsonCodec.circeDecoder)(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield RawResult(files,revision)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RawResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RawResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RawResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RawResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RawResult]] = Lazy(RawResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RawResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RawResult] = LazyInstance.value
  }
  
  
  object RawResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RawResult, BaboonBinCodec[RawResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RawResult): Unit = {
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
              // files: #lst[chronicle.api/:#RawFile]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.files.size)
              value.files.foreach {
                i =>
                  RawFile_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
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
        writer.writeInt(value.files.size)
        value.files.foreach {
          i =>
            RawFile_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.revision)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RawResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RawResult(
            files = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RawFile_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            revision = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // files: #lst[chronicle.api/:#RawFile]
      1
    }
  
    def baboonDomainVersion: String = RawResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RawResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RawResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RawResult]] = Lazy(RawResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RawResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RawResult] = LazyInstance.value
  }
}