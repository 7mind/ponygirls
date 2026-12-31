import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Profile(
    user: User,
    source: String,
    admin: Boolean,
    email: Option[String],
    totp: TotpStatus,
    manage: Permissions,
    identities: Option[List[OwnIdentity]]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Profile.baboonDomainVersion
    override def baboonDomainIdentifier: String = Profile.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Profile.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Profile.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Profile.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Profile.baboonMinReaderVersions
  }
  
  object Profile {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Profile"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Profile] = Profile_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Profile] = Profile_UEBACodec.instance
  }
  
  object Profile_JsonCodec extends BaboonJsonCodec.BaseGenerated[Profile, BaboonJsonCodec[Profile]] {
    def encode(ctx: BaboonCodecContext, value: Profile): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "user" -> User_JsonCodec.instance.encode(ctx, value.user),
        "source" -> Json.fromString(value.source),
        "admin" -> Json.fromBoolean(value.admin),
        "email" -> value.email.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "totp" -> TotpStatus_JsonCodec.instance.encode(ctx, value.totp),
        "manage" -> Permissions_JsonCodec.instance.encode(ctx, value.manage),
        "identities" -> value.identities.map(v => Json.fromValues(v.map(e => OwnIdentity_JsonCodec.instance.encode(ctx, e)))).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Profile] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            user <- getField(jsonObject, "user").flatMap(v => User_JsonCodec.circeDecoder(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => decodeString(v.hcursor))
            admin <- getField(jsonObject, "admin").flatMap(v => decodeBoolean(v.hcursor))
            email <- getField(jsonObject, "email").flatMap(v => decodeOption(decodeString)(v.hcursor))
            totp <- getField(jsonObject, "totp").flatMap(v => TotpStatus_JsonCodec.circeDecoder(v.hcursor))
            manage <- getField(jsonObject, "manage").flatMap(v => Permissions_JsonCodec.circeDecoder(v.hcursor))
            identities <- getField(jsonObject, "identities").flatMap(v => decodeOption(decodeList(OwnIdentity_JsonCodec.circeDecoder))(v.hcursor))
          } yield Profile(user,source,admin,email,totp,manage,identities)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Profile: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Profile.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Profile.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Profile.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Profile]] = Lazy(Profile_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Profile]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Profile] = LazyInstance.value
  }
  
  
  object Profile_UEBACodec extends BaboonBinCodec.BaseGenerated[Profile, BaboonBinCodec[Profile]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Profile): Unit = {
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
              // user: ponygirls.accounts.api/:#User
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              User_UEBACodec.instance.encode(ctx, fakeWriter, value.user)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // source: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // admin: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.admin)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
              // totp: ponygirls.accounts.api/:#TotpStatus
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              TotpStatus_UEBACodec.instance.encode(ctx, fakeWriter, value.totp)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // manage: ponygirls.accounts.api/:#Permissions
              val before = writeMemoryStream.size()
              Permissions_UEBACodec.instance.encode(ctx, fakeWriter, value.manage)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 7, "Invalid UEBA field length: " + length)
            }
            {
              // identities: #opt[#lst[ponygirls.accounts.api/:#OwnIdentity]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.identities.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.identities.get.size)
                value.identities.get.foreach {
                  i =>
                    OwnIdentity_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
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
        User_UEBACodec.instance.encode(ctx, writer, value.user)
        BaboonBinTools.writeString(writer, value.source)
        writer.writeBoolean(value.admin)
        if (value.email.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.email.get)
        }
        TotpStatus_UEBACodec.instance.encode(ctx, writer, value.totp)
        Permissions_UEBACodec.instance.encode(ctx, writer, value.manage)
        if (value.identities.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.identities.get.size)
          value.identities.get.foreach {
            i =>
              OwnIdentity_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Profile] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Profile(
            user = User_UEBACodec.instance.decode(ctx, wire).toTry.get,
            source = _root_.ponygirls.wire.Ueba.string(wire),
            admin = _root_.ponygirls.wire.Ueba.flag(wire),
            email = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            totp = TotpStatus_UEBACodec.instance.decode(ctx, wire).toTry.get,
            manage = Permissions_UEBACodec.instance.decode(ctx, wire).toTry.get,
            identities = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => OwnIdentity_UEBACodec.instance.decode(ctx, wire).toTry.get).toList))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // user: ponygirls.accounts.api/:#User
      // source: #str
      // email: #opt[#str]
      // totp: ponygirls.accounts.api/:#TotpStatus
      // identities: #opt[#lst[ponygirls.accounts.api/:#OwnIdentity]]
      5
    }
  
    def baboonDomainVersion: String = Profile.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Profile.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Profile.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Profile]] = Lazy(Profile_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Profile]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Profile] = LazyInstance.value
  }
}