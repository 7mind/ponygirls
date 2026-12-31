import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class MessageContextResult(
    sessionId: UUID,
    view: ContentView,
    anchor: PassageSourceSpan,
    excerpts: List[ContextExcerpt],
    previous: Option[Span],
    next: Option[Span]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MessageContextResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = MessageContextResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MessageContextResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MessageContextResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MessageContextResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MessageContextResult.baboonMinReaderVersions
  }
  
  object MessageContextResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MessageContextResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MessageContextResult] = MessageContextResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MessageContextResult] = MessageContextResult_UEBACodec.instance
  }
  
  object MessageContextResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[MessageContextResult, BaboonJsonCodec[MessageContextResult]] {
    def encode(ctx: BaboonCodecContext, value: MessageContextResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sessionId" -> Json.fromString(value.sessionId.toString()),
        "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
        "anchor" -> PassageSourceSpan_JsonCodec.instance.encode(ctx, value.anchor),
        "excerpts" -> Json.fromValues(value.excerpts.map(e => ContextExcerpt_JsonCodec.instance.encode(ctx, e))),
        "previous" -> value.previous.map(v => Span_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "next" -> value.next.map(v => Span_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MessageContextResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
            anchor <- getField(jsonObject, "anchor").flatMap(v => PassageSourceSpan_JsonCodec.circeDecoder(v.hcursor))
            excerpts <- getField(jsonObject, "excerpts").flatMap(v => decodeList(ContextExcerpt_JsonCodec.circeDecoder)(v.hcursor))
            previous <- getField(jsonObject, "previous").flatMap(v => decodeOption(Span_JsonCodec.circeDecoder)(v.hcursor))
            next <- getField(jsonObject, "next").flatMap(v => decodeOption(Span_JsonCodec.circeDecoder)(v.hcursor))
          } yield MessageContextResult(sessionId,view,anchor,excerpts,previous,next)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MessageContextResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MessageContextResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MessageContextResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MessageContextResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MessageContextResult]] = Lazy(MessageContextResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MessageContextResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MessageContextResult] = LazyInstance.value
  }
  
  
  object MessageContextResult_UEBACodec extends BaboonBinCodec.BaseGenerated[MessageContextResult, BaboonBinCodec[MessageContextResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MessageContextResult): Unit = {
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
              // sessionId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.sessionId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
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
              // anchor: chronicle.api/:#PassageSourceSpan
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              PassageSourceSpan_UEBACodec.instance.encode(ctx, fakeWriter, value.anchor)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // excerpts: #lst[chronicle.api/:#ContextExcerpt]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.excerpts.size)
              value.excerpts.foreach {
                i =>
                  ContextExcerpt_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // previous: #opt[chronicle.api/:#Span]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.previous.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Span_UEBACodec.instance.encode(ctx, fakeWriter, value.previous.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // next: #opt[chronicle.api/:#Span]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.next.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Span_UEBACodec.instance.encode(ctx, fakeWriter, value.next.get)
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
        BaboonBinTools.writeUid(writer, value.sessionId)
        ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
        PassageSourceSpan_UEBACodec.instance.encode(ctx, writer, value.anchor)
        writer.writeInt(value.excerpts.size)
        value.excerpts.foreach {
          i =>
            ContextExcerpt_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.previous.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Span_UEBACodec.instance.encode(ctx, writer, value.previous.get)
        }
        if (value.next.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Span_UEBACodec.instance.encode(ctx, writer, value.next.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MessageContextResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MessageContextResult(
            sessionId = BaboonBinTools.readUid(wire),
            view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
            anchor = PassageSourceSpan_UEBACodec.instance.decode(ctx, wire).toTry.get,
            excerpts = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ContextExcerpt_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            previous = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Span_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            next = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Span_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // view: chronicle.api/:#ContentView
      // anchor: chronicle.api/:#PassageSourceSpan
      // excerpts: #lst[chronicle.api/:#ContextExcerpt]
      // previous: #opt[chronicle.api/:#Span]
      // next: #opt[chronicle.api/:#Span]
      5
    }
  
    def baboonDomainVersion: String = MessageContextResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MessageContextResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MessageContextResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MessageContextResult]] = Lazy(MessageContextResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MessageContextResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MessageContextResult] = LazyInstance.value
  }
}