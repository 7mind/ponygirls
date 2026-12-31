import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class ReplaceTotpRequest(
    currentPassword: String,
    totpSecret: String,
    totpCode: String,
    currentTotp: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ReplaceTotpRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ReplaceTotpRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ReplaceTotpRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ReplaceTotpRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ReplaceTotpRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ReplaceTotpRequest.baboonMinReaderVersions
  }
  
  object ReplaceTotpRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#ReplaceTotpRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ReplaceTotpRequest] = ReplaceTotpRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ReplaceTotpRequest] = ReplaceTotpRequest_UEBACodec.instance
  }
  
  object ReplaceTotpRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ReplaceTotpRequest, BaboonJsonCodec[ReplaceTotpRequest]] {
    def encode(ctx: BaboonCodecContext, value: ReplaceTotpRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "currentPassword" -> Json.fromString(value.currentPassword),
        "totpSecret" -> Json.fromString(value.totpSecret),
        "totpCode" -> Json.fromString(value.totpCode),
        "currentTotp" -> value.currentTotp.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ReplaceTotpRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            currentPassword <- getField(jsonObject, "currentPassword").flatMap(v => decodeString(v.hcursor))
            totpSecret <- getField(jsonObject, "totpSecret").flatMap(v => decodeString(v.hcursor))
            totpCode <- getField(jsonObject, "totpCode").flatMap(v => decodeString(v.hcursor))
            currentTotp <- getField(jsonObject, "currentTotp").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield ReplaceTotpRequest(currentPassword,totpSecret,totpCode,currentTotp)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReplaceTotpRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ReplaceTotpRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReplaceTotpRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReplaceTotpRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ReplaceTotpRequest]] = Lazy(ReplaceTotpRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ReplaceTotpRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ReplaceTotpRequest] = LazyInstance.value
  }
  
  
  object ReplaceTotpRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ReplaceTotpRequest, BaboonBinCodec[ReplaceTotpRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ReplaceTotpRequest): Unit = {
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
              // currentPassword: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.currentPassword)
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
              // currentTotp: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.currentTotp.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.currentTotp.get)
              }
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
        BaboonBinTools.writeString(writer, value.currentPassword)
        BaboonBinTools.writeString(writer, value.totpSecret)
        BaboonBinTools.writeString(writer, value.totpCode)
        if (value.currentTotp.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.currentTotp.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ReplaceTotpRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ReplaceTotpRequest(
            currentPassword = _root_.ponygirls.wire.Ueba.string(wire),
            totpSecret = _root_.ponygirls.wire.Ueba.string(wire),
            totpCode = _root_.ponygirls.wire.Ueba.string(wire),
            currentTotp = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // currentPassword: #str
      // totpSecret: #str
      // totpCode: #str
      // currentTotp: #opt[#str]
      4
    }
  
    def baboonDomainVersion: String = ReplaceTotpRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReplaceTotpRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReplaceTotpRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ReplaceTotpRequest]] = Lazy(ReplaceTotpRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ReplaceTotpRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ReplaceTotpRequest] = LazyInstance.value
  }
}