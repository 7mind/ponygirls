import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class PassagesResult(
    view: ContentView,
    format: PassageFormat,
    passages: List[PassageInfo],
    total: Long,
    offset: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PassagesResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = PassagesResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PassagesResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PassagesResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PassagesResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PassagesResult.baboonMinReaderVersions
  }
  
  object PassagesResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#PassagesResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PassagesResult] = PassagesResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PassagesResult] = PassagesResult_UEBACodec.instance
  }
  
  object PassagesResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[PassagesResult, BaboonJsonCodec[PassagesResult]] {
    def encode(ctx: BaboonCodecContext, value: PassagesResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
        "format" -> PassageFormat_JsonCodec.instance.encode(ctx, value.format),
        "passages" -> Json.fromValues(value.passages.map(e => PassageInfo_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromString(value.total.toString),
        "offset" -> Json.fromInt(value.offset)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PassagesResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
            format <- getField(jsonObject, "format").flatMap(v => PassageFormat_JsonCodec.circeDecoder(v.hcursor))
            passages <- getField(jsonObject, "passages").flatMap(v => decodeList(PassageInfo_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield PassagesResult(view,format,passages,total,offset)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PassagesResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PassagesResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassagesResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassagesResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PassagesResult]] = Lazy(PassagesResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PassagesResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PassagesResult] = LazyInstance.value
  }
  
  
  object PassagesResult_UEBACodec extends BaboonBinCodec.BaseGenerated[PassagesResult, BaboonBinCodec[PassagesResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PassagesResult): Unit = {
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
              // view: chronicle.api/:#ContentView
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // format: chronicle.api/:#PassageFormat
              val before = writeMemoryStream.size()
              PassageFormat_UEBACodec.instance.encode(ctx, fakeWriter, value.format)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // passages: #lst[chronicle.api/:#PassageInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.passages.size)
              value.passages.foreach {
                i =>
                  PassageInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // total: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // offset: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.offset)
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
        ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
        PassageFormat_UEBACodec.instance.encode(ctx, writer, value.format)
        writer.writeInt(value.passages.size)
        value.passages.foreach {
          i =>
            PassageInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.total)
        writer.writeInt(value.offset)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PassagesResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PassagesResult(
            view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
            format = PassageFormat_UEBACodec.instance.decode(ctx, wire).toTry.get,
            passages = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => PassageInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readLong(),
            offset = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // view: chronicle.api/:#ContentView
      // passages: #lst[chronicle.api/:#PassageInfo]
      2
    }
  
    def baboonDomainVersion: String = PassagesResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassagesResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassagesResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PassagesResult]] = Lazy(PassagesResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PassagesResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PassagesResult] = LazyInstance.value
  }
}