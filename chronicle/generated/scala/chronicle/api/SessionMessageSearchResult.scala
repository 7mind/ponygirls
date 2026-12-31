import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class SessionMessageSearchResult(
    view: ContentView,
    hits: List[MessageSearchHit],
    nextCursor: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SessionMessageSearchResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = SessionMessageSearchResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SessionMessageSearchResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SessionMessageSearchResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SessionMessageSearchResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SessionMessageSearchResult.baboonMinReaderVersions
  }
  
  object SessionMessageSearchResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#SessionMessageSearchResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SessionMessageSearchResult] = SessionMessageSearchResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SessionMessageSearchResult] = SessionMessageSearchResult_UEBACodec.instance
  }
  
  object SessionMessageSearchResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[SessionMessageSearchResult, BaboonJsonCodec[SessionMessageSearchResult]] {
    def encode(ctx: BaboonCodecContext, value: SessionMessageSearchResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
        "hits" -> Json.fromValues(value.hits.map(e => MessageSearchHit_JsonCodec.instance.encode(ctx, e))),
        "nextCursor" -> value.nextCursor.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SessionMessageSearchResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
            hits <- getField(jsonObject, "hits").flatMap(v => decodeList(MessageSearchHit_JsonCodec.circeDecoder)(v.hcursor))
            nextCursor <- getField(jsonObject, "nextCursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield SessionMessageSearchResult(view,hits,nextCursor)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SessionMessageSearchResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SessionMessageSearchResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SessionMessageSearchResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SessionMessageSearchResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SessionMessageSearchResult]] = Lazy(SessionMessageSearchResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SessionMessageSearchResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SessionMessageSearchResult] = LazyInstance.value
  }
  
  
  object SessionMessageSearchResult_UEBACodec extends BaboonBinCodec.BaseGenerated[SessionMessageSearchResult, BaboonBinCodec[SessionMessageSearchResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SessionMessageSearchResult): Unit = {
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
              // hits: #lst[chronicle.api/:#MessageSearchHit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.hits.size)
              value.hits.foreach {
                i =>
                  MessageSearchHit_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // nextCursor: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nextCursor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.nextCursor.get)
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
        ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
        writer.writeInt(value.hits.size)
        value.hits.foreach {
          i =>
            MessageSearchHit_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.nextCursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.nextCursor.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SessionMessageSearchResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SessionMessageSearchResult(
            view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
            hits = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => MessageSearchHit_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            nextCursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // view: chronicle.api/:#ContentView
      // hits: #lst[chronicle.api/:#MessageSearchHit]
      // nextCursor: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = SessionMessageSearchResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SessionMessageSearchResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SessionMessageSearchResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SessionMessageSearchResult]] = Lazy(SessionMessageSearchResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SessionMessageSearchResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SessionMessageSearchResult] = LazyInstance.value
  }
}