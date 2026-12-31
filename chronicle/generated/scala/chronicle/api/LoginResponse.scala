import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class LoginResponse(
    user: UserInfo,
    versions: VersionInfo
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = LoginResponse.baboonDomainVersion
    override def baboonDomainIdentifier: String = LoginResponse.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = LoginResponse.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = LoginResponse.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = LoginResponse.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = LoginResponse.baboonMinReaderVersions
  }
  
  object LoginResponse {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#LoginResponse"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[LoginResponse] = LoginResponse_JsonCodec.instance
    def codecUeba: BaboonBinCodec[LoginResponse] = LoginResponse_UEBACodec.instance
  }
  
  object LoginResponse_JsonCodec extends BaboonJsonCodec.BaseGenerated[LoginResponse, BaboonJsonCodec[LoginResponse]] {
    def encode(ctx: BaboonCodecContext, value: LoginResponse): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "user" -> UserInfo_JsonCodec.instance.encode(ctx, value.user),
        "versions" -> VersionInfo_JsonCodec.instance.encode(ctx, value.versions)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, LoginResponse] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            user <- getField(jsonObject, "user").flatMap(v => UserInfo_JsonCodec.circeDecoder(v.hcursor))
            versions <- getField(jsonObject, "versions").flatMap(v => VersionInfo_JsonCodec.circeDecoder(v.hcursor))
          } yield LoginResponse(user,versions)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to LoginResponse: object expected"))
      }
    }
  
    def baboonDomainVersion: String = LoginResponse.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LoginResponse.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LoginResponse.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[LoginResponse]] = Lazy(LoginResponse_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[LoginResponse]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[LoginResponse] = LazyInstance.value
  }
  
  
  object LoginResponse_UEBACodec extends BaboonBinCodec.BaseGenerated[LoginResponse, BaboonBinCodec[LoginResponse]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: LoginResponse): Unit = {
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
              // user: chronicle.api/:#UserInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              UserInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.user)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // versions: chronicle.api/:#VersionInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              VersionInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.versions)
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
        UserInfo_UEBACodec.instance.encode(ctx, writer, value.user)
        VersionInfo_UEBACodec.instance.encode(ctx, writer, value.versions)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, LoginResponse] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          LoginResponse(
            user = UserInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            versions = VersionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // user: chronicle.api/:#UserInfo
      // versions: chronicle.api/:#VersionInfo
      2
    }
  
    def baboonDomainVersion: String = LoginResponse.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LoginResponse.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LoginResponse.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[LoginResponse]] = Lazy(LoginResponse_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[LoginResponse]] = cachedLazyInstance
    override def instance: BaboonBinCodec[LoginResponse] = LazyInstance.value
  }
}