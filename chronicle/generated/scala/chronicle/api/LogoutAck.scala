import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class LogoutAck(
    
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = LogoutAck.baboonDomainVersion
    override def baboonDomainIdentifier: String = LogoutAck.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = LogoutAck.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = LogoutAck.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = LogoutAck.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = LogoutAck.baboonMinReaderVersions
  }
  
  object LogoutAck {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#LogoutAck"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[LogoutAck] = LogoutAck_JsonCodec.instance
    def codecUeba: BaboonBinCodec[LogoutAck] = LogoutAck_UEBACodec.instance
  }
  
  object LogoutAck_JsonCodec extends BaboonJsonCodec.BaseGenerated[LogoutAck, BaboonJsonCodec[LogoutAck]] {
    def encode(ctx: BaboonCodecContext, value: LogoutAck): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, LogoutAck] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(_) => Right(LogoutAck())
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to LogoutAck: object expected"))
      }
    }
  
    def baboonDomainVersion: String = LogoutAck.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LogoutAck.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LogoutAck.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[LogoutAck]] = Lazy(LogoutAck_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[LogoutAck]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[LogoutAck] = LazyInstance.value
  }
  
  
  object LogoutAck_UEBACodec extends BaboonBinCodec.BaseGenerated[LogoutAck, BaboonBinCodec[LogoutAck]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: LogoutAck): Unit = {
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
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, LogoutAck] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          LogoutAck(
            
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = LogoutAck.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LogoutAck.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LogoutAck.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[LogoutAck]] = Lazy(LogoutAck_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[LogoutAck]] = cachedLazyInstance
    override def instance: BaboonBinCodec[LogoutAck] = LazyInstance.value
  }
}