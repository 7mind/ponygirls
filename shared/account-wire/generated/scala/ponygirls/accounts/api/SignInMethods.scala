import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SignInMethods(
    origin: Option[String],
    sessionDays: Option[Int],
    otherwise: Option[String],
    passwordForm: Option[String],
    providers: List[SignInProvider],
    rules: List[AdmissionRule],
    switches: Switches
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SignInMethods.baboonDomainVersion
    override def baboonDomainIdentifier: String = SignInMethods.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SignInMethods.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SignInMethods.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SignInMethods.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SignInMethods.baboonMinReaderVersions
  }
  
  object SignInMethods {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SignInMethods"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SignInMethods] = SignInMethods_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SignInMethods] = SignInMethods_UEBACodec.instance
  }
  
  object SignInMethods_JsonCodec extends BaboonJsonCodec.BaseGenerated[SignInMethods, BaboonJsonCodec[SignInMethods]] {
    def encode(ctx: BaboonCodecContext, value: SignInMethods): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "origin" -> value.origin.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "sessionDays" -> value.sessionDays.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "otherwise" -> value.otherwise.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "passwordForm" -> value.passwordForm.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "providers" -> Json.fromValues(value.providers.map(e => SignInProvider_JsonCodec.instance.encode(ctx, e))),
        "rules" -> Json.fromValues(value.rules.map(e => AdmissionRule_JsonCodec.instance.encode(ctx, e))),
        "switches" -> Switches_JsonCodec.instance.encode(ctx, value.switches)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SignInMethods] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            origin <- getField(jsonObject, "origin").flatMap(v => decodeOption(decodeString)(v.hcursor))
            sessionDays <- getField(jsonObject, "sessionDays").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            otherwise <- getField(jsonObject, "otherwise").flatMap(v => decodeOption(decodeString)(v.hcursor))
            passwordForm <- getField(jsonObject, "passwordForm").flatMap(v => decodeOption(decodeString)(v.hcursor))
            providers <- getField(jsonObject, "providers").flatMap(v => decodeList(SignInProvider_JsonCodec.circeDecoder)(v.hcursor))
            rules <- getField(jsonObject, "rules").flatMap(v => decodeList(AdmissionRule_JsonCodec.circeDecoder)(v.hcursor))
            switches <- getField(jsonObject, "switches").flatMap(v => Switches_JsonCodec.circeDecoder(v.hcursor))
          } yield SignInMethods(origin,sessionDays,otherwise,passwordForm,providers,rules,switches)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SignInMethods: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SignInMethods.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignInMethods.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignInMethods.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SignInMethods]] = Lazy(SignInMethods_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SignInMethods]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SignInMethods] = LazyInstance.value
  }
  
  
  object SignInMethods_UEBACodec extends BaboonBinCodec.BaseGenerated[SignInMethods, BaboonBinCodec[SignInMethods]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SignInMethods): Unit = {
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
              // origin: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.origin.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.origin.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sessionDays: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.sessionDays.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.sessionDays.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // otherwise: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.otherwise.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.otherwise.get)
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
            {
              // providers: #lst[ponygirls.accounts.api/:#SignInProvider]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.providers.size)
              value.providers.foreach {
                i =>
                  SignInProvider_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rules: #lst[ponygirls.accounts.api/:#AdmissionRule]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.rules.size)
              value.rules.foreach {
                i =>
                  AdmissionRule_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // switches: ponygirls.accounts.api/:#Switches
              val before = writeMemoryStream.size()
              Switches_UEBACodec.instance.encode(ctx, fakeWriter, value.switches)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 5, "Invalid UEBA field length: " + length)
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
        if (value.origin.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.origin.get)
        }
        if (value.sessionDays.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.sessionDays.get)
        }
        if (value.otherwise.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.otherwise.get)
        }
        if (value.passwordForm.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.passwordForm.get)
        }
        writer.writeInt(value.providers.size)
        value.providers.foreach {
          i =>
            SignInProvider_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.rules.size)
        value.rules.foreach {
          i =>
            AdmissionRule_UEBACodec.instance.encode(ctx, writer, i)
        }
        Switches_UEBACodec.instance.encode(ctx, writer, value.switches)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SignInMethods] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SignInMethods(
            origin = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            sessionDays = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            otherwise = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            passwordForm = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            providers = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SignInProvider_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            rules = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => AdmissionRule_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            switches = Switches_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // origin: #opt[#str]
      // sessionDays: #opt[#i32]
      // otherwise: #opt[#str]
      // passwordForm: #opt[#str]
      // providers: #lst[ponygirls.accounts.api/:#SignInProvider]
      // rules: #lst[ponygirls.accounts.api/:#AdmissionRule]
      6
    }
  
    def baboonDomainVersion: String = SignInMethods.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignInMethods.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignInMethods.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SignInMethods]] = Lazy(SignInMethods_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SignInMethods]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SignInMethods] = LazyInstance.value
  }
}