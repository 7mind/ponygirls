import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SignInStartRequest(
    returnTo: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SignInStartRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SignInStartRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SignInStartRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SignInStartRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SignInStartRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SignInStartRequest.baboonMinReaderVersions
  }
  
  object SignInStartRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SignInStartRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SignInStartRequest] = SignInStartRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SignInStartRequest] = SignInStartRequest_UEBACodec.instance
  }
  
  object SignInStartRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SignInStartRequest, BaboonJsonCodec[SignInStartRequest]] {
    def encode(ctx: BaboonCodecContext, value: SignInStartRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "returnTo" -> Json.fromString(value.returnTo)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SignInStartRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            returnTo <- getField(jsonObject, "returnTo").flatMap(v => decodeString(v.hcursor))
          } yield SignInStartRequest(returnTo)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SignInStartRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SignInStartRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignInStartRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignInStartRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SignInStartRequest]] = Lazy(SignInStartRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SignInStartRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SignInStartRequest] = LazyInstance.value
  }
  
  
  object SignInStartRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SignInStartRequest, BaboonBinCodec[SignInStartRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SignInStartRequest): Unit = {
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
              // returnTo: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.returnTo)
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
        BaboonBinTools.writeString(writer, value.returnTo)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SignInStartRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SignInStartRequest(
            returnTo = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // returnTo: #str
      1
    }
  
    def baboonDomainVersion: String = SignInStartRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignInStartRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignInStartRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SignInStartRequest]] = Lazy(SignInStartRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SignInStartRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SignInStartRequest] = LazyInstance.value
  }
}