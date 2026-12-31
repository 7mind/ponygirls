import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class Identity(
    userId: String,
    userType: String,
    displayName: String,
    tokenId: String,
    browser: Boolean,
    actor: String,
    admin: Boolean,
    versions: VersionInfo,
    limits: Limits
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Identity.baboonDomainVersion
    override def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Identity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Identity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Identity.baboonMinReaderVersions
  }
  
  object Identity {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#Identity"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Identity] = Identity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Identity] = Identity_UEBACodec.instance
  }
  
  object Identity_JsonCodec extends BaboonJsonCodec.BaseGenerated[Identity, BaboonJsonCodec[Identity]] {
    def encode(ctx: BaboonCodecContext, value: Identity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "userId" -> Json.fromString(value.userId),
        "userType" -> Json.fromString(value.userType),
        "displayName" -> Json.fromString(value.displayName),
        "tokenId" -> Json.fromString(value.tokenId),
        "browser" -> Json.fromBoolean(value.browser),
        "actor" -> Json.fromString(value.actor),
        "admin" -> Json.fromBoolean(value.admin),
        "versions" -> VersionInfo_JsonCodec.instance.encode(ctx, value.versions),
        "limits" -> Limits_JsonCodec.instance.encode(ctx, value.limits)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Identity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            userId <- getField(jsonObject, "userId").flatMap(v => decodeString(v.hcursor))
            userType <- getField(jsonObject, "userType").flatMap(v => decodeString(v.hcursor))
            displayName <- getField(jsonObject, "displayName").flatMap(v => decodeString(v.hcursor))
            tokenId <- getField(jsonObject, "tokenId").flatMap(v => decodeString(v.hcursor))
            browser <- getField(jsonObject, "browser").flatMap(v => decodeBoolean(v.hcursor))
            actor <- getField(jsonObject, "actor").flatMap(v => decodeString(v.hcursor))
            admin <- getField(jsonObject, "admin").flatMap(v => decodeBoolean(v.hcursor))
            versions <- getField(jsonObject, "versions").flatMap(v => VersionInfo_JsonCodec.circeDecoder(v.hcursor))
            limits <- getField(jsonObject, "limits").flatMap(v => Limits_JsonCodec.circeDecoder(v.hcursor))
          } yield Identity(userId,userType,displayName,tokenId,browser,actor,admin,versions,limits)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Identity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Identity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Identity]] = Lazy(Identity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Identity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Identity] = LazyInstance.value
  }
  
  
  object Identity_UEBACodec extends BaboonBinCodec.BaseGenerated[Identity, BaboonBinCodec[Identity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Identity): Unit = {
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
              // userType: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.userType)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // displayName: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.displayName)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // tokenId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.tokenId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // browser: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.browser)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // actor: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.actor)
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
              // versions: blabber.api/:#VersionInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              VersionInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.versions)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // limits: blabber.api/:#Limits
              val before = writeMemoryStream.size()
              Limits_UEBACodec.instance.encode(ctx, fakeWriter, value.limits)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 41, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.userType)
        BaboonBinTools.writeString(writer, value.displayName)
        BaboonBinTools.writeString(writer, value.tokenId)
        writer.writeBoolean(value.browser)
        BaboonBinTools.writeString(writer, value.actor)
        writer.writeBoolean(value.admin)
        VersionInfo_UEBACodec.instance.encode(ctx, writer, value.versions)
        Limits_UEBACodec.instance.encode(ctx, writer, value.limits)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Identity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Identity(
            userId = _root_.ponygirls.wire.Ueba.string(wire),
            userType = _root_.ponygirls.wire.Ueba.string(wire),
            displayName = _root_.ponygirls.wire.Ueba.string(wire),
            tokenId = _root_.ponygirls.wire.Ueba.string(wire),
            browser = _root_.ponygirls.wire.Ueba.flag(wire),
            actor = _root_.ponygirls.wire.Ueba.string(wire),
            admin = _root_.ponygirls.wire.Ueba.flag(wire),
            versions = VersionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            limits = Limits_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // userId: #str
      // userType: #str
      // displayName: #str
      // tokenId: #str
      // actor: #str
      // versions: blabber.api/:#VersionInfo
      6
    }
  
    def baboonDomainVersion: String = Identity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Identity]] = Lazy(Identity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Identity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Identity] = LazyInstance.value
  }
}