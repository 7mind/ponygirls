import scala.util.Try
import io.circe.Decoder.decodeBoolean
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Acknowledged(
    ok: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Acknowledged.baboonDomainVersion
    override def baboonDomainIdentifier: String = Acknowledged.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Acknowledged.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Acknowledged.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Acknowledged.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Acknowledged.baboonMinReaderVersions
  }
  
  object Acknowledged {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Acknowledged"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Acknowledged] = Acknowledged_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Acknowledged] = Acknowledged_UEBACodec.instance
  }
  
  object Acknowledged_JsonCodec extends BaboonJsonCodec.BaseGenerated[Acknowledged, BaboonJsonCodec[Acknowledged]] {
    def encode(ctx: BaboonCodecContext, value: Acknowledged): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ok" -> Json.fromBoolean(value.ok)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Acknowledged] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ok <- getField(jsonObject, "ok").flatMap(v => decodeBoolean(v.hcursor))
          } yield Acknowledged(ok)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Acknowledged: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Acknowledged.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Acknowledged.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Acknowledged.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Acknowledged]] = Lazy(Acknowledged_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Acknowledged]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Acknowledged] = LazyInstance.value
  }
  
  
  object Acknowledged_UEBACodec extends BaboonBinCodec.BaseGenerated[Acknowledged, BaboonBinCodec[Acknowledged]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Acknowledged): Unit = {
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
              // ok: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.ok)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        writer.writeBoolean(value.ok)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Acknowledged] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Acknowledged(
            ok = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Acknowledged.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Acknowledged.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Acknowledged.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Acknowledged]] = Lazy(Acknowledged_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Acknowledged]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Acknowledged] = LazyInstance.value
  }
}