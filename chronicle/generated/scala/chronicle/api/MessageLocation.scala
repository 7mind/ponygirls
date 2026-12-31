import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class MessageLocation(
    view: ContentView,
    position: Int,
    total: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MessageLocation.baboonDomainVersion
    override def baboonDomainIdentifier: String = MessageLocation.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MessageLocation.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MessageLocation.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MessageLocation.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MessageLocation.baboonMinReaderVersions
  }
  
  object MessageLocation {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MessageLocation"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MessageLocation] = MessageLocation_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MessageLocation] = MessageLocation_UEBACodec.instance
  }
  
  object MessageLocation_JsonCodec extends BaboonJsonCodec.BaseGenerated[MessageLocation, BaboonJsonCodec[MessageLocation]] {
    def encode(ctx: BaboonCodecContext, value: MessageLocation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
        "position" -> Json.fromInt(value.position),
        "total" -> Json.fromInt(value.total)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MessageLocation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
            position <- getField(jsonObject, "position").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield MessageLocation(view,position,total)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MessageLocation: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MessageLocation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MessageLocation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MessageLocation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MessageLocation]] = Lazy(MessageLocation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MessageLocation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MessageLocation] = LazyInstance.value
  }
  
  
  object MessageLocation_UEBACodec extends BaboonBinCodec.BaseGenerated[MessageLocation, BaboonBinCodec[MessageLocation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MessageLocation): Unit = {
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
              // position: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.position)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // total: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.total)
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
        writer.writeInt(value.position)
        writer.writeInt(value.total)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MessageLocation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MessageLocation(
            view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
            position = wire.readInt(),
            total = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // view: chronicle.api/:#ContentView
      1
    }
  
    def baboonDomainVersion: String = MessageLocation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MessageLocation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MessageLocation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MessageLocation]] = Lazy(MessageLocation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MessageLocation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MessageLocation] = LazyInstance.value
  }
}