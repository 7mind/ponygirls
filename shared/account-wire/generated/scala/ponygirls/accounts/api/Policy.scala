import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Policy(
    signup: Boolean,
    approval: Boolean,
    enrollment: Boolean,
    reset: Boolean,
    issuer: String,
    username: UsernamePolicy,
    password: PasswordPolicy,
    totp: TotpPolicy,
    providers: Option[List[Provider]],
    passwordForm: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Policy.baboonDomainVersion
    override def baboonDomainIdentifier: String = Policy.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Policy.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Policy.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Policy.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Policy.baboonMinReaderVersions
  }
  
  object Policy {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Policy"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Policy] = Policy_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Policy] = Policy_UEBACodec.instance
  }
  
  object Policy_JsonCodec extends BaboonJsonCodec.BaseGenerated[Policy, BaboonJsonCodec[Policy]] {
    def encode(ctx: BaboonCodecContext, value: Policy): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "signup" -> Json.fromBoolean(value.signup),
        "approval" -> Json.fromBoolean(value.approval),
        "enrollment" -> Json.fromBoolean(value.enrollment),
        "reset" -> Json.fromBoolean(value.reset),
        "issuer" -> Json.fromString(value.issuer),
        "username" -> UsernamePolicy_JsonCodec.instance.encode(ctx, value.username),
        "password" -> PasswordPolicy_JsonCodec.instance.encode(ctx, value.password),
        "totp" -> TotpPolicy_JsonCodec.instance.encode(ctx, value.totp),
        "providers" -> value.providers.map(v => Json.fromValues(v.map(e => Provider_JsonCodec.instance.encode(ctx, e)))).getOrElse(Json.Null),
        "passwordForm" -> value.passwordForm.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Policy] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            signup <- getField(jsonObject, "signup").flatMap(v => decodeBoolean(v.hcursor))
            approval <- getField(jsonObject, "approval").flatMap(v => decodeBoolean(v.hcursor))
            enrollment <- getField(jsonObject, "enrollment").flatMap(v => decodeBoolean(v.hcursor))
            reset <- getField(jsonObject, "reset").flatMap(v => decodeBoolean(v.hcursor))
            issuer <- getField(jsonObject, "issuer").flatMap(v => decodeString(v.hcursor))
            username <- getField(jsonObject, "username").flatMap(v => UsernamePolicy_JsonCodec.circeDecoder(v.hcursor))
            password <- getField(jsonObject, "password").flatMap(v => PasswordPolicy_JsonCodec.circeDecoder(v.hcursor))
            totp <- getField(jsonObject, "totp").flatMap(v => TotpPolicy_JsonCodec.circeDecoder(v.hcursor))
            providers <- getField(jsonObject, "providers").flatMap(v => decodeOption(decodeList(Provider_JsonCodec.circeDecoder))(v.hcursor))
            passwordForm <- getField(jsonObject, "passwordForm").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield Policy(signup,approval,enrollment,reset,issuer,username,password,totp,providers,passwordForm)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Policy: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Policy.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Policy.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Policy.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Policy]] = Lazy(Policy_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Policy]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Policy] = LazyInstance.value
  }
  
  
  object Policy_UEBACodec extends BaboonBinCodec.BaseGenerated[Policy, BaboonBinCodec[Policy]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Policy): Unit = {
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
              // signup: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.signup)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // approval: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.approval)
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
            {
              // issuer: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.issuer)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // username: ponygirls.accounts.api/:#UsernamePolicy
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              UsernamePolicy_UEBACodec.instance.encode(ctx, fakeWriter, value.username)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // password: ponygirls.accounts.api/:#PasswordPolicy
              val before = writeMemoryStream.size()
              PasswordPolicy_UEBACodec.instance.encode(ctx, fakeWriter, value.password)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 9, "Invalid UEBA field length: " + length)
            }
            {
              // totp: ponygirls.accounts.api/:#TotpPolicy
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              TotpPolicy_UEBACodec.instance.encode(ctx, fakeWriter, value.totp)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // providers: #opt[#lst[ponygirls.accounts.api/:#Provider]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.providers.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.providers.get.size)
                value.providers.get.foreach {
                  i =>
                    Provider_UEBACodec.instance.encode(ctx, fakeWriter, i)
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // passwordForm: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.passwordForm.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.passwordForm.get)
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
        writer.writeBoolean(value.signup)
        writer.writeBoolean(value.approval)
        writer.writeBoolean(value.enrollment)
        writer.writeBoolean(value.reset)
        BaboonBinTools.writeString(writer, value.issuer)
        UsernamePolicy_UEBACodec.instance.encode(ctx, writer, value.username)
        PasswordPolicy_UEBACodec.instance.encode(ctx, writer, value.password)
        TotpPolicy_UEBACodec.instance.encode(ctx, writer, value.totp)
        if (value.providers.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.providers.get.size)
          value.providers.get.foreach {
            i =>
              Provider_UEBACodec.instance.encode(ctx, writer, i)
          }
        }
        if (value.passwordForm.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.passwordForm.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Policy] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Policy(
            signup = _root_.ponygirls.wire.Ueba.flag(wire),
            approval = _root_.ponygirls.wire.Ueba.flag(wire),
            enrollment = _root_.ponygirls.wire.Ueba.flag(wire),
            reset = _root_.ponygirls.wire.Ueba.flag(wire),
            issuer = _root_.ponygirls.wire.Ueba.string(wire),
            username = UsernamePolicy_UEBACodec.instance.decode(ctx, wire).toTry.get,
            password = PasswordPolicy_UEBACodec.instance.decode(ctx, wire).toTry.get,
            totp = TotpPolicy_UEBACodec.instance.decode(ctx, wire).toTry.get,
            providers = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Provider_UEBACodec.instance.decode(ctx, wire).toTry.get).toList)),
            passwordForm = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // issuer: #str
      // username: ponygirls.accounts.api/:#UsernamePolicy
      // totp: ponygirls.accounts.api/:#TotpPolicy
      // providers: #opt[#lst[ponygirls.accounts.api/:#Provider]]
      // passwordForm: #opt[#str]
      5
    }
  
    def baboonDomainVersion: String = Policy.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Policy.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Policy.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Policy]] = Lazy(Policy_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Policy]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Policy] = LazyInstance.value
  }
}