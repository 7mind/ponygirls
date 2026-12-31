import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SetOverrideRequest(
    userId: String,
    `override`: String,
    currentPassword: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SetOverrideRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SetOverrideRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SetOverrideRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SetOverrideRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SetOverrideRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SetOverrideRequest.baboonMinReaderVersions
  }
  
  object SetOverrideRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SetOverrideRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SetOverrideRequest] = SetOverrideRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SetOverrideRequest] = SetOverrideRequest_UEBACodec.instance
  }
  
  object SetOverrideRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SetOverrideRequest, BaboonJsonCodec[SetOverrideRequest]] {
    def encode(ctx: BaboonCodecContext, value: SetOverrideRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "userId" -> Json.fromString(value.userId),
        "override" -> Json.fromString(value.`override`),
        "currentPassword" -> Json.fromString(value.currentPassword)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SetOverrideRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            userId <- getField(jsonObject, "userId").flatMap(v => decodeString(v.hcursor))
            `override` <- getField(jsonObject, "override").flatMap(v => decodeString(v.hcursor))
            currentPassword <- getField(jsonObject, "currentPassword").flatMap(v => decodeString(v.hcursor))
          } yield SetOverrideRequest(userId,`override`,currentPassword)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SetOverrideRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SetOverrideRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetOverrideRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetOverrideRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SetOverrideRequest]] = Lazy(SetOverrideRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SetOverrideRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SetOverrideRequest] = LazyInstance.value
  }
  
  
  object SetOverrideRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SetOverrideRequest, BaboonBinCodec[SetOverrideRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SetOverrideRequest): Unit = {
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
              // userId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.userId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // override: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.`override`)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.userId)
        BaboonBinTools.writeString(writer, value.`override`)
        BaboonBinTools.writeString(writer, value.currentPassword)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SetOverrideRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SetOverrideRequest(
            userId = _root_.ponygirls.wire.Ueba.string(wire),
            `override` = _root_.ponygirls.wire.Ueba.string(wire),
            currentPassword = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // userId: #str
      // override: #str
      // currentPassword: #str
      3
    }
  
    def baboonDomainVersion: String = SetOverrideRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetOverrideRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetOverrideRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SetOverrideRequest]] = Lazy(SetOverrideRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SetOverrideRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SetOverrideRequest] = LazyInstance.value
  }
}