import scala.util.Try
import io.circe.Decoder.decodeBoolean
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Permissions(
    email: Boolean,
    password: Boolean,
    totp: Boolean,
    users: Boolean,
    enrollment: Boolean,
    reset: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Permissions.baboonDomainVersion
    override def baboonDomainIdentifier: String = Permissions.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Permissions.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Permissions.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Permissions.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Permissions.baboonMinReaderVersions
  }
  
  object Permissions {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Permissions"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Permissions] = Permissions_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Permissions] = Permissions_UEBACodec.instance
  }
  
  object Permissions_JsonCodec extends BaboonJsonCodec.BaseGenerated[Permissions, BaboonJsonCodec[Permissions]] {
    def encode(ctx: BaboonCodecContext, value: Permissions): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "email" -> Json.fromBoolean(value.email),
        "password" -> Json.fromBoolean(value.password),
        "totp" -> Json.fromBoolean(value.totp),
        "users" -> Json.fromBoolean(value.users),
        "enrollment" -> Json.fromBoolean(value.enrollment),
        "reset" -> Json.fromBoolean(value.reset)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Permissions] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            email <- getField(jsonObject, "email").flatMap(v => decodeBoolean(v.hcursor))
            password <- getField(jsonObject, "password").flatMap(v => decodeBoolean(v.hcursor))
            totp <- getField(jsonObject, "totp").flatMap(v => decodeBoolean(v.hcursor))
            users <- getField(jsonObject, "users").flatMap(v => decodeBoolean(v.hcursor))
            enrollment <- getField(jsonObject, "enrollment").flatMap(v => decodeBoolean(v.hcursor))
            reset <- getField(jsonObject, "reset").flatMap(v => decodeBoolean(v.hcursor))
          } yield Permissions(email,password,totp,users,enrollment,reset)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Permissions: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Permissions.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Permissions.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Permissions.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Permissions]] = Lazy(Permissions_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Permissions]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Permissions] = LazyInstance.value
  }
  
  
  object Permissions_UEBACodec extends BaboonBinCodec.BaseGenerated[Permissions, BaboonBinCodec[Permissions]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Permissions): Unit = {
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
              // email: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.email)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // password: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.password)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // totp: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.totp)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // users: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.users)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // enrollment: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.enrollment)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // reset: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.reset)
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
        writer.writeBoolean(value.email)
        writer.writeBoolean(value.password)
        writer.writeBoolean(value.totp)
        writer.writeBoolean(value.users)
        writer.writeBoolean(value.enrollment)
        writer.writeBoolean(value.reset)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Permissions] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Permissions(
            email = _root_.ponygirls.wire.Ueba.flag(wire),
            password = _root_.ponygirls.wire.Ueba.flag(wire),
            totp = _root_.ponygirls.wire.Ueba.flag(wire),
            users = _root_.ponygirls.wire.Ueba.flag(wire),
            enrollment = _root_.ponygirls.wire.Ueba.flag(wire),
            reset = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Permissions.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Permissions.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Permissions.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Permissions]] = Lazy(Permissions_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Permissions]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Permissions] = LazyInstance.value
  }
}