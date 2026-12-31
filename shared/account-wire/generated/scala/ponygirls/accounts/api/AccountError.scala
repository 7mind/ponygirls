import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class AccountError(
    code: String,
    message: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AccountError.baboonDomainVersion
    override def baboonDomainIdentifier: String = AccountError.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AccountError.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AccountError.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AccountError.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AccountError.baboonMinReaderVersions
  }
  
  object AccountError {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#AccountError"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AccountError] = AccountError_JsonCodec.instance
    def codecUeba: BaboonBinCodec[AccountError] = AccountError_UEBACodec.instance
  }
  
  object AccountError_JsonCodec extends BaboonJsonCodec.BaseGenerated[AccountError, BaboonJsonCodec[AccountError]] {
    def encode(ctx: BaboonCodecContext, value: AccountError): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "code" -> Json.fromString(value.code),
        "message" -> Json.fromString(value.message)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AccountError] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            code <- getField(jsonObject, "code").flatMap(v => decodeString(v.hcursor))
            message <- getField(jsonObject, "message").flatMap(v => decodeString(v.hcursor))
          } yield AccountError(code,message)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AccountError: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AccountError.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AccountError.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AccountError.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AccountError]] = Lazy(AccountError_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AccountError]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AccountError] = LazyInstance.value
  }
  
  
  object AccountError_UEBACodec extends BaboonBinCodec.BaseGenerated[AccountError, BaboonBinCodec[AccountError]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AccountError): Unit = {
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
              // code: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.code)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // message: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.message)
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
        BaboonBinTools.writeString(writer, value.code)
        BaboonBinTools.writeString(writer, value.message)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AccountError] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          AccountError(
            code = _root_.ponygirls.wire.Ueba.string(wire),
            message = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // code: #str
      // message: #str
      2
    }
  
    def baboonDomainVersion: String = AccountError.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AccountError.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AccountError.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AccountError]] = Lazy(AccountError_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AccountError]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AccountError] = LazyInstance.value
  }
}