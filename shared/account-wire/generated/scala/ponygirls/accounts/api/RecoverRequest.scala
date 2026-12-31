import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class RecoverRequest(
    username: String,
    totp: String,
    password: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RecoverRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = RecoverRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RecoverRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RecoverRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RecoverRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RecoverRequest.baboonMinReaderVersions
  }
  
  object RecoverRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#RecoverRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RecoverRequest] = RecoverRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RecoverRequest] = RecoverRequest_UEBACodec.instance
  }
  
  object RecoverRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[RecoverRequest, BaboonJsonCodec[RecoverRequest]] {
    def encode(ctx: BaboonCodecContext, value: RecoverRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "username" -> Json.fromString(value.username),
        "totp" -> Json.fromString(value.totp),
        "password" -> Json.fromString(value.password)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RecoverRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            username <- getField(jsonObject, "username").flatMap(v => decodeString(v.hcursor))
            totp <- getField(jsonObject, "totp").flatMap(v => decodeString(v.hcursor))
            password <- getField(jsonObject, "password").flatMap(v => decodeString(v.hcursor))
          } yield RecoverRequest(username,totp,password)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RecoverRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RecoverRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RecoverRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RecoverRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RecoverRequest]] = Lazy(RecoverRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RecoverRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RecoverRequest] = LazyInstance.value
  }
  
  
  object RecoverRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[RecoverRequest, BaboonBinCodec[RecoverRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RecoverRequest): Unit = {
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
        BaboonBinTools.writeString(writer, value.totp)
        BaboonBinTools.writeString(writer, value.password)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RecoverRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RecoverRequest(
            username = _root_.ponygirls.wire.Ueba.string(wire),
            totp = _root_.ponygirls.wire.Ueba.string(wire),
            password = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // username: #str
      // totp: #str
      // password: #str
      3
    }
  
    def baboonDomainVersion: String = RecoverRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RecoverRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RecoverRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RecoverRequest]] = Lazy(RecoverRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RecoverRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RecoverRequest] = LazyInstance.value
  }
}