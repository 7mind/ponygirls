import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class ChangeEmailRequest(
    email: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ChangeEmailRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ChangeEmailRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ChangeEmailRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ChangeEmailRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ChangeEmailRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ChangeEmailRequest.baboonMinReaderVersions
  }
  
  object ChangeEmailRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#ChangeEmailRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ChangeEmailRequest] = ChangeEmailRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ChangeEmailRequest] = ChangeEmailRequest_UEBACodec.instance
  }
  
  object ChangeEmailRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ChangeEmailRequest, BaboonJsonCodec[ChangeEmailRequest]] {
    def encode(ctx: BaboonCodecContext, value: ChangeEmailRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "email" -> Json.fromString(value.email)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ChangeEmailRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            email <- getField(jsonObject, "email").flatMap(v => decodeString(v.hcursor))
          } yield ChangeEmailRequest(email)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ChangeEmailRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ChangeEmailRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ChangeEmailRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ChangeEmailRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ChangeEmailRequest]] = Lazy(ChangeEmailRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ChangeEmailRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ChangeEmailRequest] = LazyInstance.value
  }
  
  
  object ChangeEmailRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ChangeEmailRequest, BaboonBinCodec[ChangeEmailRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ChangeEmailRequest): Unit = {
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
              // email: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.email)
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
        BaboonBinTools.writeString(writer, value.email)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ChangeEmailRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ChangeEmailRequest(
            email = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // email: #str
      1
    }
  
    def baboonDomainVersion: String = ChangeEmailRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ChangeEmailRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ChangeEmailRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ChangeEmailRequest]] = Lazy(ChangeEmailRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ChangeEmailRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ChangeEmailRequest] = LazyInstance.value
  }
}