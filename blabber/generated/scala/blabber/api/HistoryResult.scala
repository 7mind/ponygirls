import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class HistoryResult(
    messages: List[Message],
    head: Int,
    next: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = HistoryResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = HistoryResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = HistoryResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = HistoryResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = HistoryResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = HistoryResult.baboonMinReaderVersions
  }
  
  object HistoryResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#HistoryResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[HistoryResult] = HistoryResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[HistoryResult] = HistoryResult_UEBACodec.instance
  }
  
  object HistoryResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[HistoryResult, BaboonJsonCodec[HistoryResult]] {
    def encode(ctx: BaboonCodecContext, value: HistoryResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "messages" -> Json.fromValues(value.messages.map(e => Message_JsonCodec.instance.encode(ctx, e))),
        "head" -> Json.fromInt(value.head),
        "next" -> Json.fromInt(value.next)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, HistoryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            messages <- getField(jsonObject, "messages").flatMap(v => decodeList(Message_JsonCodec.circeDecoder)(v.hcursor))
            head <- getField(jsonObject, "head").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            next <- getField(jsonObject, "next").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield HistoryResult(messages,head,next)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to HistoryResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = HistoryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[HistoryResult]] = Lazy(HistoryResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[HistoryResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[HistoryResult] = LazyInstance.value
  }
  
  
  object HistoryResult_UEBACodec extends BaboonBinCodec.BaseGenerated[HistoryResult, BaboonBinCodec[HistoryResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: HistoryResult): Unit = {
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
              // messages: #lst[blabber.api/:#Message]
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
              // head: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.head)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // next: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.next)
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
        writer.writeInt(value.messages.size)
        value.messages.foreach {
          i =>
            Message_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.head)
        writer.writeInt(value.next)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, HistoryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          HistoryResult(
            messages = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Message_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            head = wire.readInt(),
            next = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // messages: #lst[blabber.api/:#Message]
      1
    }
  
    def baboonDomainVersion: String = HistoryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[HistoryResult]] = Lazy(HistoryResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[HistoryResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[HistoryResult] = LazyInstance.value
  }
}