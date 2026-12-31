import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class MessagesResult(
    messages: List[Message],
    total: Int,
    offset: Int,
    view: ContentView
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MessagesResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = MessagesResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MessagesResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MessagesResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MessagesResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MessagesResult.baboonMinReaderVersions
  }
  
  object MessagesResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MessagesResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MessagesResult] = MessagesResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MessagesResult] = MessagesResult_UEBACodec.instance
  }
  
  object MessagesResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[MessagesResult, BaboonJsonCodec[MessagesResult]] {
    def encode(ctx: BaboonCodecContext, value: MessagesResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "messages" -> Json.fromValues(value.messages.map(e => Message_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromInt(value.total),
        "offset" -> Json.fromInt(value.offset),
        "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MessagesResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            messages <- getField(jsonObject, "messages").flatMap(v => decodeList(Message_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
          } yield MessagesResult(messages,total,offset,view)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MessagesResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MessagesResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MessagesResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MessagesResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MessagesResult]] = Lazy(MessagesResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MessagesResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MessagesResult] = LazyInstance.value
  }
  
  
  object MessagesResult_UEBACodec extends BaboonBinCodec.BaseGenerated[MessagesResult, BaboonBinCodec[MessagesResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MessagesResult): Unit = {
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
              // messages: #lst[chronicle.api/:#Message]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.messages.size)
              value.messages.foreach {
                i =>
                  Message_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // total: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // offset: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.offset)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.messages.size)
        value.messages.foreach {
          i =>
            Message_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.total)
        writer.writeInt(value.offset)
        ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MessagesResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MessagesResult(
            messages = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Message_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readInt(),
            offset = wire.readInt(),
            view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // messages: #lst[chronicle.api/:#Message]
      // view: chronicle.api/:#ContentView
      2
    }
  
    def baboonDomainVersion: String = MessagesResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MessagesResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MessagesResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MessagesResult]] = Lazy(MessagesResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MessagesResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MessagesResult] = LazyInstance.value
  }
}