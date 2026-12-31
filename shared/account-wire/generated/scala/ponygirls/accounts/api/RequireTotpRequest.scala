import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class RequireTotpRequest(
    required: Boolean,
    totp: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RequireTotpRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = RequireTotpRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RequireTotpRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RequireTotpRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RequireTotpRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RequireTotpRequest.baboonMinReaderVersions
  }
  
  object RequireTotpRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#RequireTotpRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RequireTotpRequest] = RequireTotpRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RequireTotpRequest] = RequireTotpRequest_UEBACodec.instance
  }
  
  object RequireTotpRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[RequireTotpRequest, BaboonJsonCodec[RequireTotpRequest]] {
    def encode(ctx: BaboonCodecContext, value: RequireTotpRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "required" -> Json.fromBoolean(value.required),
        "totp" -> Json.fromString(value.totp)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RequireTotpRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            required <- getField(jsonObject, "required").flatMap(v => decodeBoolean(v.hcursor))
            totp <- getField(jsonObject, "totp").flatMap(v => decodeString(v.hcursor))
          } yield RequireTotpRequest(required,totp)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RequireTotpRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RequireTotpRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RequireTotpRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RequireTotpRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RequireTotpRequest]] = Lazy(RequireTotpRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RequireTotpRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RequireTotpRequest] = LazyInstance.value
  }
  
  
  object RequireTotpRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[RequireTotpRequest, BaboonBinCodec[RequireTotpRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RequireTotpRequest): Unit = {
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
              // required: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.required)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // totp: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.totp)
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
        writer.writeBoolean(value.required)
        BaboonBinTools.writeString(writer, value.totp)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RequireTotpRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RequireTotpRequest(
            required = _root_.ponygirls.wire.Ueba.flag(wire),
            totp = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // totp: #str
      1
    }
  
    def baboonDomainVersion: String = RequireTotpRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RequireTotpRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RequireTotpRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RequireTotpRequest]] = Lazy(RequireTotpRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RequireTotpRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RequireTotpRequest] = LazyInstance.value
  }
}