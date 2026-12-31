import scala.util.Try
import io.circe.Decoder.{decodeList, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class PassageSpansResult(
    view: ContentView,
    passageId: UUID,
    spans: List[PassageSourceSpan],
    total: Long,
    offset: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PassageSpansResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = PassageSpansResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PassageSpansResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PassageSpansResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PassageSpansResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PassageSpansResult.baboonMinReaderVersions
  }
  
  object PassageSpansResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#PassageSpansResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PassageSpansResult] = PassageSpansResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PassageSpansResult] = PassageSpansResult_UEBACodec.instance
  }
  
  object PassageSpansResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[PassageSpansResult, BaboonJsonCodec[PassageSpansResult]] {
    def encode(ctx: BaboonCodecContext, value: PassageSpansResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
        "passageId" -> Json.fromString(value.passageId.toString()),
        "spans" -> Json.fromValues(value.spans.map(e => PassageSourceSpan_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromString(value.total.toString),
        "offset" -> Json.fromInt(value.offset)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PassageSpansResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
            passageId <- getField(jsonObject, "passageId").flatMap(v => decodeUUID(v.hcursor))
            spans <- getField(jsonObject, "spans").flatMap(v => decodeList(PassageSourceSpan_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield PassageSpansResult(view,passageId,spans,total,offset)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PassageSpansResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PassageSpansResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassageSpansResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassageSpansResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PassageSpansResult]] = Lazy(PassageSpansResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PassageSpansResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PassageSpansResult] = LazyInstance.value
  }
  
  
  object PassageSpansResult_UEBACodec extends BaboonBinCodec.BaseGenerated[PassageSpansResult, BaboonBinCodec[PassageSpansResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PassageSpansResult): Unit = {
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
              // passageId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.passageId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // spans: #lst[chronicle.api/:#PassageSourceSpan]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.spans.size)
              value.spans.foreach {
                i =>
                  PassageSourceSpan_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeUid(writer, value.passageId)
        writer.writeInt(value.spans.size)
        value.spans.foreach {
          i =>
            PassageSourceSpan_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.total)
        writer.writeInt(value.offset)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PassageSpansResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PassageSpansResult(
            view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
            passageId = BaboonBinTools.readUid(wire),
            spans = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => PassageSourceSpan_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readLong(),
            offset = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // view: chronicle.api/:#ContentView
      // spans: #lst[chronicle.api/:#PassageSourceSpan]
      2
    }
  
    def baboonDomainVersion: String = PassageSpansResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassageSpansResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassageSpansResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PassageSpansResult]] = Lazy(PassageSpansResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PassageSpansResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PassageSpansResult] = LazyInstance.value
  }
}