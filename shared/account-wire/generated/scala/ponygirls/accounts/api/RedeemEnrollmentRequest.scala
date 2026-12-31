import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class RedeemEnrollmentRequest(
    code: String,
    email: Option[String],
    password: String,
    totpSecret: String,
    totpCode: String,
    requireTotp: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RedeemEnrollmentRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = RedeemEnrollmentRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RedeemEnrollmentRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RedeemEnrollmentRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RedeemEnrollmentRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RedeemEnrollmentRequest.baboonMinReaderVersions
  }
  
  object RedeemEnrollmentRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#RedeemEnrollmentRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RedeemEnrollmentRequest] = RedeemEnrollmentRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RedeemEnrollmentRequest] = RedeemEnrollmentRequest_UEBACodec.instance
  }
  
  object RedeemEnrollmentRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[RedeemEnrollmentRequest, BaboonJsonCodec[RedeemEnrollmentRequest]] {
    def encode(ctx: BaboonCodecContext, value: RedeemEnrollmentRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "code" -> Json.fromString(value.code),
        "email" -> value.email.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "password" -> Json.fromString(value.password),
        "totpSecret" -> Json.fromString(value.totpSecret),
        "totpCode" -> Json.fromString(value.totpCode),
        "requireTotp" -> Json.fromBoolean(value.requireTotp)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RedeemEnrollmentRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            code <- getField(jsonObject, "code").flatMap(v => decodeString(v.hcursor))
            email <- getField(jsonObject, "email").flatMap(v => decodeOption(decodeString)(v.hcursor))
            password <- getField(jsonObject, "password").flatMap(v => decodeString(v.hcursor))
            totpSecret <- getField(jsonObject, "totpSecret").flatMap(v => decodeString(v.hcursor))
            totpCode <- getField(jsonObject, "totpCode").flatMap(v => decodeString(v.hcursor))
            requireTotp <- getField(jsonObject, "requireTotp").flatMap(v => decodeBoolean(v.hcursor))
          } yield RedeemEnrollmentRequest(code,email,password,totpSecret,totpCode,requireTotp)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RedeemEnrollmentRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RedeemEnrollmentRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RedeemEnrollmentRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RedeemEnrollmentRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RedeemEnrollmentRequest]] = Lazy(RedeemEnrollmentRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RedeemEnrollmentRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RedeemEnrollmentRequest] = LazyInstance.value
  }
  
  
  object RedeemEnrollmentRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[RedeemEnrollmentRequest, BaboonBinCodec[RedeemEnrollmentRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RedeemEnrollmentRequest): Unit = {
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
              // email: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.email.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.email.get)
              }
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
        BaboonBinTools.writeString(writer, value.code)
        if (value.email.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.email.get)
        }
        BaboonBinTools.writeString(writer, value.password)
        BaboonBinTools.writeString(writer, value.totpSecret)
        BaboonBinTools.writeString(writer, value.totpCode)
        writer.writeBoolean(value.requireTotp)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RedeemEnrollmentRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RedeemEnrollmentRequest(
            code = _root_.ponygirls.wire.Ueba.string(wire),
            email = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            password = _root_.ponygirls.wire.Ueba.string(wire),
            totpSecret = _root_.ponygirls.wire.Ueba.string(wire),
            totpCode = _root_.ponygirls.wire.Ueba.string(wire),
            requireTotp = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // code: #str
      // email: #opt[#str]
      // password: #str
      // totpSecret: #str
      // totpCode: #str
      5
    }
  
    def baboonDomainVersion: String = RedeemEnrollmentRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RedeemEnrollmentRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RedeemEnrollmentRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RedeemEnrollmentRequest]] = Lazy(RedeemEnrollmentRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RedeemEnrollmentRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RedeemEnrollmentRequest] = LazyInstance.value
  }
}