import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Busiest(
    calls: Long,
    from: String,
    seconds: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Busiest.baboonDomainVersion
    override def baboonDomainIdentifier: String = Busiest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Busiest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Busiest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Busiest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Busiest.baboonMinReaderVersions
  }
  
  object Busiest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Busiest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Busiest] = Busiest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Busiest] = Busiest_UEBACodec.instance
  }
  
  object Busiest_JsonCodec extends BaboonJsonCodec.BaseGenerated[Busiest, BaboonJsonCodec[Busiest]] {
    def encode(ctx: BaboonCodecContext, value: Busiest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "calls" -> Json.fromString(value.calls.toString),
        "from" -> Json.fromString(value.from),
        "seconds" -> Json.fromInt(value.seconds)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Busiest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            calls <- getField(jsonObject, "calls").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            from <- getField(jsonObject, "from").flatMap(v => decodeString(v.hcursor))
            seconds <- getField(jsonObject, "seconds").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield Busiest(calls,from,seconds)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Busiest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Busiest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Busiest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Busiest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Busiest]] = Lazy(Busiest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Busiest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Busiest] = LazyInstance.value
  }
  
  
  object Busiest_UEBACodec extends BaboonBinCodec.BaseGenerated[Busiest, BaboonBinCodec[Busiest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Busiest): Unit = {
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
              // calls: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.calls)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // from: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.from)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // seconds: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.seconds)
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
        writer.writeLong(value.calls)
        BaboonBinTools.writeString(writer, value.from)
        writer.writeInt(value.seconds)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Busiest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Busiest(
            calls = wire.readLong(),
            from = _root_.ponygirls.wire.Ueba.string(wire),
            seconds = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // from: #str
      1
    }
  
    def baboonDomainVersion: String = Busiest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Busiest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Busiest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Busiest]] = Lazy(Busiest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Busiest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Busiest] = LazyInstance.value
  }
}