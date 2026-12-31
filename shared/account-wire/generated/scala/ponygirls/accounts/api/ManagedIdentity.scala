import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class ManagedIdentity(
    provider: String,
    scope: Option[String],
    subject: String,
    login: Option[String],
    name: Option[String],
    email: Option[String],
    checkedAt: Option[String],
    outcome: Option[String],
    rule: Option[String],
    declaration: Option[Declaration]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ManagedIdentity.baboonDomainVersion
    override def baboonDomainIdentifier: String = ManagedIdentity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ManagedIdentity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ManagedIdentity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ManagedIdentity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ManagedIdentity.baboonMinReaderVersions
  }
  
  object ManagedIdentity {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#ManagedIdentity"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ManagedIdentity] = ManagedIdentity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ManagedIdentity] = ManagedIdentity_UEBACodec.instance
  }
  
  object ManagedIdentity_JsonCodec extends BaboonJsonCodec.BaseGenerated[ManagedIdentity, BaboonJsonCodec[ManagedIdentity]] {
    def encode(ctx: BaboonCodecContext, value: ManagedIdentity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "provider" -> Json.fromString(value.provider),
        "scope" -> value.scope.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "subject" -> Json.fromString(value.subject),
        "login" -> value.login.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "name" -> value.name.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "email" -> value.email.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "checkedAt" -> value.checkedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "outcome" -> value.outcome.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "rule" -> value.rule.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "declaration" -> value.declaration.map(v => Declaration_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ManagedIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            provider <- getField(jsonObject, "provider").flatMap(v => decodeString(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeOption(decodeString)(v.hcursor))
            subject <- getField(jsonObject, "subject").flatMap(v => decodeString(v.hcursor))
            login <- getField(jsonObject, "login").flatMap(v => decodeOption(decodeString)(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeOption(decodeString)(v.hcursor))
            email <- getField(jsonObject, "email").flatMap(v => decodeOption(decodeString)(v.hcursor))
            checkedAt <- getField(jsonObject, "checkedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            outcome <- getField(jsonObject, "outcome").flatMap(v => decodeOption(decodeString)(v.hcursor))
            rule <- getField(jsonObject, "rule").flatMap(v => decodeOption(decodeString)(v.hcursor))
            declaration <- getField(jsonObject, "declaration").flatMap(v => decodeOption(Declaration_JsonCodec.circeDecoder)(v.hcursor))
          } yield ManagedIdentity(provider,scope,subject,login,name,email,checkedAt,outcome,rule,declaration)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ManagedIdentity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ManagedIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ManagedIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ManagedIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ManagedIdentity]] = Lazy(ManagedIdentity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ManagedIdentity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ManagedIdentity] = LazyInstance.value
  }
  
  
  object ManagedIdentity_UEBACodec extends BaboonBinCodec.BaseGenerated[ManagedIdentity, BaboonBinCodec[ManagedIdentity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ManagedIdentity): Unit = {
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
              // provider: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.provider)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // scope: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.scope.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.scope.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // subject: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.subject)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // login: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.login.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.login.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // name: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.name.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.name.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
              // checkedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.checkedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.checkedAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // outcome: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.outcome.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.outcome.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rule: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.rule.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.rule.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // declaration: #opt[ponygirls.accounts.api/:#Declaration]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.declaration.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Declaration_UEBACodec.instance.encode(ctx, fakeWriter, value.declaration.get)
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
        BaboonBinTools.writeString(writer, value.provider)
        if (value.scope.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.scope.get)
        }
        BaboonBinTools.writeString(writer, value.subject)
        if (value.login.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.login.get)
        }
        if (value.name.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.name.get)
        }
        if (value.email.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.email.get)
        }
        if (value.checkedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.checkedAt.get)
        }
        if (value.outcome.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.outcome.get)
        }
        if (value.rule.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.rule.get)
        }
        if (value.declaration.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Declaration_UEBACodec.instance.encode(ctx, writer, value.declaration.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ManagedIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ManagedIdentity(
            provider = _root_.ponygirls.wire.Ueba.string(wire),
            scope = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            subject = _root_.ponygirls.wire.Ueba.string(wire),
            login = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            name = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            email = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            checkedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            outcome = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            rule = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            declaration = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Declaration_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // provider: #str
      // scope: #opt[#str]
      // subject: #str
      // login: #opt[#str]
      // name: #opt[#str]
      // email: #opt[#str]
      // checkedAt: #opt[#str]
      // outcome: #opt[#str]
      // rule: #opt[#str]
      // declaration: #opt[ponygirls.accounts.api/:#Declaration]
      10
    }
  
    def baboonDomainVersion: String = ManagedIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ManagedIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ManagedIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ManagedIdentity]] = Lazy(ManagedIdentity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ManagedIdentity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ManagedIdentity] = LazyInstance.value
  }
}