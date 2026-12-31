import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SignupRequest(
    username: String,
    email: String,
    password: String,
    totpSecret: String,
    totpCode: String,
    requireTotp: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SignupRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SignupRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SignupRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SignupRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SignupRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SignupRequest.baboonMinReaderVersions
  }
  
  object SignupRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SignupRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SignupRequest] = SignupRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SignupRequest] = SignupRequest_UEBACodec.instance
  }
  
  object SignupRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SignupRequest, BaboonJsonCodec[SignupRequest]] {
    def encode(ctx: BaboonCodecContext, value: SignupRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "username" -> Json.fromString(value.username),
        "email" -> Json.fromString(value.email),
        "password" -> Json.fromString(value.password),
        "totpSecret" -> Json.fromString(value.totpSecret),
        "totpCode" -> Json.fromString(value.totpCode),
        "requireTotp" -> Json.fromBoolean(value.requireTotp)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SignupRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            username <- getField(jsonObject, "username").flatMap(v => decodeString(v.hcursor))
            email <- getField(jsonObject, "email").flatMap(v => decodeString(v.hcursor))
            password <- getField(jsonObject, "password").flatMap(v => decodeString(v.hcursor))
            totpSecret <- getField(jsonObject, "totpSecret").flatMap(v => decodeString(v.hcursor))
            totpCode <- getField(jsonObject, "totpCode").flatMap(v => decodeString(v.hcursor))
            requireTotp <- getField(jsonObject, "requireTotp").flatMap(v => decodeBoolean(v.hcursor))
          } yield SignupRequest(username,email,password,totpSecret,totpCode,requireTotp)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SignupRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SignupRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignupRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignupRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SignupRequest]] = Lazy(SignupRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SignupRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SignupRequest] = LazyInstance.value
  }
  
  
  object SignupRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SignupRequest, BaboonBinCodec[SignupRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SignupRequest): Unit = {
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
              // username: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.username)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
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
            {
              // password: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.password)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // totpSecret: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.totpSecret)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // totpCode: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.totpCode)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // requireTotp: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.requireTotp)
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
        BaboonBinTools.writeString(writer, value.username)
        BaboonBinTools.writeString(writer, value.email)
        BaboonBinTools.writeString(writer, value.password)
        BaboonBinTools.writeString(writer, value.totpSecret)
        BaboonBinTools.writeString(writer, value.totpCode)
        writer.writeBoolean(value.requireTotp)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SignupRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SignupRequest(
            username = _root_.ponygirls.wire.Ueba.string(wire),
            email = _root_.ponygirls.wire.Ueba.string(wire),
            password = _root_.ponygirls.wire.Ueba.string(wire),
            totpSecret = _root_.ponygirls.wire.Ueba.string(wire),
            totpCode = _root_.ponygirls.wire.Ueba.string(wire),
            requireTotp = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // username: #str
      // email: #str
      // password: #str
      // totpSecret: #str
      // totpCode: #str
      5
    }
  
    def baboonDomainVersion: String = SignupRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignupRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignupRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SignupRequest]] = Lazy(SignupRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SignupRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SignupRequest] = LazyInstance.value
  }
}