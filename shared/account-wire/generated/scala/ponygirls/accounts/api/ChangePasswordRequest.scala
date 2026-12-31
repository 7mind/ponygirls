import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class ChangePasswordRequest(
    currentPassword: String,
    newPassword: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ChangePasswordRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ChangePasswordRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ChangePasswordRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ChangePasswordRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ChangePasswordRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ChangePasswordRequest.baboonMinReaderVersions
  }
  
  object ChangePasswordRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#ChangePasswordRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ChangePasswordRequest] = ChangePasswordRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ChangePasswordRequest] = ChangePasswordRequest_UEBACodec.instance
  }
  
  object ChangePasswordRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ChangePasswordRequest, BaboonJsonCodec[ChangePasswordRequest]] {
    def encode(ctx: BaboonCodecContext, value: ChangePasswordRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "currentPassword" -> Json.fromString(value.currentPassword),
        "newPassword" -> Json.fromString(value.newPassword)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ChangePasswordRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            currentPassword <- getField(jsonObject, "currentPassword").flatMap(v => decodeString(v.hcursor))
            newPassword <- getField(jsonObject, "newPassword").flatMap(v => decodeString(v.hcursor))
          } yield ChangePasswordRequest(currentPassword,newPassword)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ChangePasswordRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ChangePasswordRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ChangePasswordRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ChangePasswordRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ChangePasswordRequest]] = Lazy(ChangePasswordRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ChangePasswordRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ChangePasswordRequest] = LazyInstance.value
  }
  
  
  object ChangePasswordRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ChangePasswordRequest, BaboonBinCodec[ChangePasswordRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ChangePasswordRequest): Unit = {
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
              // newPassword: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.newPassword)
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
        BaboonBinTools.writeString(writer, value.newPassword)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ChangePasswordRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ChangePasswordRequest(
            currentPassword = _root_.ponygirls.wire.Ueba.string(wire),
            newPassword = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // currentPassword: #str
      // newPassword: #str
      2
    }
  
    def baboonDomainVersion: String = ChangePasswordRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ChangePasswordRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ChangePasswordRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ChangePasswordRequest]] = Lazy(ChangePasswordRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ChangePasswordRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ChangePasswordRequest] = LazyInstance.value
  }
}