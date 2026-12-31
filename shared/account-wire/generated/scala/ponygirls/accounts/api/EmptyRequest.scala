import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class EmptyRequest(
    
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = EmptyRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = EmptyRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = EmptyRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = EmptyRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = EmptyRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = EmptyRequest.baboonMinReaderVersions
  }
  
  object EmptyRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#EmptyRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[EmptyRequest] = EmptyRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[EmptyRequest] = EmptyRequest_UEBACodec.instance
  }
  
  object EmptyRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[EmptyRequest, BaboonJsonCodec[EmptyRequest]] {
    def encode(ctx: BaboonCodecContext, value: EmptyRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, EmptyRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(_) => Right(EmptyRequest())
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to EmptyRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = EmptyRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = EmptyRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = EmptyRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[EmptyRequest]] = Lazy(EmptyRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[EmptyRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[EmptyRequest] = LazyInstance.value
  }
  
  
  object EmptyRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[EmptyRequest, BaboonBinCodec[EmptyRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: EmptyRequest): Unit = {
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
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, EmptyRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          EmptyRequest(
            
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = EmptyRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = EmptyRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = EmptyRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[EmptyRequest]] = Lazy(EmptyRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[EmptyRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[EmptyRequest] = LazyInstance.value
  }
}