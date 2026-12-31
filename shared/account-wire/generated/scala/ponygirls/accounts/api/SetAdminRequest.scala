import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SetAdminRequest(
    admin: Boolean,
    currentPassword: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SetAdminRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SetAdminRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SetAdminRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SetAdminRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SetAdminRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SetAdminRequest.baboonMinReaderVersions
  }
  
  object SetAdminRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SetAdminRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SetAdminRequest] = SetAdminRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SetAdminRequest] = SetAdminRequest_UEBACodec.instance
  }
  
  object SetAdminRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SetAdminRequest, BaboonJsonCodec[SetAdminRequest]] {
    def encode(ctx: BaboonCodecContext, value: SetAdminRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "admin" -> Json.fromBoolean(value.admin),
        "currentPassword" -> Json.fromString(value.currentPassword)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SetAdminRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            admin <- getField(jsonObject, "admin").flatMap(v => decodeBoolean(v.hcursor))
            currentPassword <- getField(jsonObject, "currentPassword").flatMap(v => decodeString(v.hcursor))
          } yield SetAdminRequest(admin,currentPassword)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SetAdminRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SetAdminRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetAdminRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetAdminRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SetAdminRequest]] = Lazy(SetAdminRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SetAdminRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SetAdminRequest] = LazyInstance.value
  }
  
  
  object SetAdminRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SetAdminRequest, BaboonBinCodec[SetAdminRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SetAdminRequest): Unit = {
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
              // admin: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.admin)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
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
        writer.writeBoolean(value.admin)
        BaboonBinTools.writeString(writer, value.currentPassword)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SetAdminRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SetAdminRequest(
            admin = _root_.ponygirls.wire.Ueba.flag(wire),
            currentPassword = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // currentPassword: #str
      1
    }
  
    def baboonDomainVersion: String = SetAdminRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetAdminRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetAdminRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SetAdminRequest]] = Lazy(SetAdminRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SetAdminRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SetAdminRequest] = LazyInstance.value
  }
}