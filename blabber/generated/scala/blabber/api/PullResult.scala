import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class PullResult(
    messages: List[Message],
    omitted: Int,
    next: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PullResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = PullResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PullResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PullResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PullResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PullResult.baboonMinReaderVersions
  }
  
  object PullResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#PullResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PullResult] = PullResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PullResult] = PullResult_UEBACodec.instance
  }
  
  object PullResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[PullResult, BaboonJsonCodec[PullResult]] {
    def encode(ctx: BaboonCodecContext, value: PullResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "messages" -> Json.fromValues(value.messages.map(e => Message_JsonCodec.instance.encode(ctx, e))),
        "omitted" -> Json.fromInt(value.omitted),
        "next" -> Json.fromInt(value.next)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PullResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            messages <- getField(jsonObject, "messages").flatMap(v => decodeList(Message_JsonCodec.circeDecoder)(v.hcursor))
            omitted <- getField(jsonObject, "omitted").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            next <- getField(jsonObject, "next").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield PullResult(messages,omitted,next)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PullResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PullResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PullResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PullResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PullResult]] = Lazy(PullResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PullResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PullResult] = LazyInstance.value
  }
  
  
  object PullResult_UEBACodec extends BaboonBinCodec.BaseGenerated[PullResult, BaboonBinCodec[PullResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PullResult): Unit = {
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
              // omitted: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.omitted)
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
        writer.writeInt(value.omitted)
        writer.writeInt(value.next)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PullResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PullResult(
            messages = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Message_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            omitted = wire.readInt(),
            next = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // messages: #lst[blabber.api/:#Message]
      1
    }
  
    def baboonDomainVersion: String = PullResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PullResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PullResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PullResult]] = Lazy(PullResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PullResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PullResult] = LazyInstance.value
  }
}