import scala.util.Try
import io.circe.Decoder.{decodeDouble, decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class Chunk(
    id: UUID,
    sessionId: UUID,
    text: String,
    summary: String,
    tags: List[String],
    spans: List[Span],
    score: Double
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Chunk.baboonDomainVersion
    override def baboonDomainIdentifier: String = Chunk.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Chunk.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Chunk.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Chunk.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Chunk.baboonMinReaderVersions
  }
  
  object Chunk {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#Chunk"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Chunk] = Chunk_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Chunk] = Chunk_UEBACodec.instance
  }
  
  object Chunk_JsonCodec extends BaboonJsonCodec.BaseGenerated[Chunk, BaboonJsonCodec[Chunk]] {
    def encode(ctx: BaboonCodecContext, value: Chunk): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "sessionId" -> Json.fromString(value.sessionId.toString()),
        "text" -> Json.fromString(value.text),
        "summary" -> Json.fromString(value.summary),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e))),
        "spans" -> Json.fromValues(value.spans.map(e => Span_JsonCodec.instance.encode(ctx, e))),
        "score" -> Json.fromDouble(value.score).get
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Chunk] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            summary <- getField(jsonObject, "summary").flatMap(v => decodeString(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
            spans <- getField(jsonObject, "spans").flatMap(v => decodeList(Span_JsonCodec.circeDecoder)(v.hcursor))
            score <- getField(jsonObject, "score").flatMap(v => decodeDouble(v.hcursor))
          } yield Chunk(id,sessionId,text,summary,tags,spans,score)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Chunk: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Chunk.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Chunk.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Chunk.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Chunk]] = Lazy(Chunk_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Chunk]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Chunk] = LazyInstance.value
  }
  
  
  object Chunk_UEBACodec extends BaboonBinCodec.BaseGenerated[Chunk, BaboonBinCodec[Chunk]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Chunk): Unit = {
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
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // sessionId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.sessionId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // text: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.text)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // summary: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.summary)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // tags: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tags.size)
              value.tags.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // spans: #lst[chronicle.api/:#Span]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.spans.size)
              value.spans.foreach {
                i =>
                  Span_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // score: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.score)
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
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeUid(writer, value.sessionId)
        BaboonBinTools.writeString(writer, value.text)
        BaboonBinTools.writeString(writer, value.summary)
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        writer.writeInt(value.spans.size)
        value.spans.foreach {
          i =>
            Span_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeDouble(value.score)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Chunk] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Chunk(
            id = BaboonBinTools.readUid(wire),
            sessionId = BaboonBinTools.readUid(wire),
            text = _root_.ponygirls.wire.Ueba.string(wire),
            summary = _root_.ponygirls.wire.Ueba.string(wire),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            spans = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Span_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            score = wire.readDouble()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // text: #str
      // summary: #str
      // tags: #lst[#str]
      // spans: #lst[chronicle.api/:#Span]
      4
    }
  
    def baboonDomainVersion: String = Chunk.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Chunk.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Chunk.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Chunk]] = Lazy(Chunk_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Chunk]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Chunk] = LazyInstance.value
  }
}