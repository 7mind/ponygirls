import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class IndexingProfile(
    userId: String,
    admin: Boolean,
    allowOptIn: Boolean,
    allowOptOut: Boolean,
    defaultEnabled: Boolean,
    enabled: Boolean,
    choice: String,
    `override`: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingProfile.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingProfile.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingProfile.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingProfile.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingProfile.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingProfile.baboonMinReaderVersions
  }
  
  object IndexingProfile {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#IndexingProfile"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingProfile] = IndexingProfile_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingProfile] = IndexingProfile_UEBACodec.instance
  }
  
  object IndexingProfile_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingProfile, BaboonJsonCodec[IndexingProfile]] {
    def encode(ctx: BaboonCodecContext, value: IndexingProfile): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "userId" -> Json.fromString(value.userId),
        "admin" -> Json.fromBoolean(value.admin),
        "allowOptIn" -> Json.fromBoolean(value.allowOptIn),
        "allowOptOut" -> Json.fromBoolean(value.allowOptOut),
        "defaultEnabled" -> Json.fromBoolean(value.defaultEnabled),
        "enabled" -> Json.fromBoolean(value.enabled),
        "choice" -> Json.fromString(value.choice),
        "override" -> Json.fromString(value.`override`)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingProfile] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            userId <- getField(jsonObject, "userId").flatMap(v => decodeString(v.hcursor))
            admin <- getField(jsonObject, "admin").flatMap(v => decodeBoolean(v.hcursor))
            allowOptIn <- getField(jsonObject, "allowOptIn").flatMap(v => decodeBoolean(v.hcursor))
            allowOptOut <- getField(jsonObject, "allowOptOut").flatMap(v => decodeBoolean(v.hcursor))
            defaultEnabled <- getField(jsonObject, "defaultEnabled").flatMap(v => decodeBoolean(v.hcursor))
            enabled <- getField(jsonObject, "enabled").flatMap(v => decodeBoolean(v.hcursor))
            choice <- getField(jsonObject, "choice").flatMap(v => decodeString(v.hcursor))
            `override` <- getField(jsonObject, "override").flatMap(v => decodeString(v.hcursor))
          } yield IndexingProfile(userId,admin,allowOptIn,allowOptOut,defaultEnabled,enabled,choice,`override`)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingProfile: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingProfile.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingProfile.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingProfile.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingProfile]] = Lazy(IndexingProfile_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingProfile]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingProfile] = LazyInstance.value
  }
  
  
  object IndexingProfile_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingProfile, BaboonBinCodec[IndexingProfile]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingProfile): Unit = {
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
              // admin: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.admin)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // allowOptIn: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.allowOptIn)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // allowOptOut: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.allowOptOut)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // defaultEnabled: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.defaultEnabled)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // enabled: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.enabled)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // choice: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.choice)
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
        writer.writeBoolean(value.admin)
        writer.writeBoolean(value.allowOptIn)
        writer.writeBoolean(value.allowOptOut)
        writer.writeBoolean(value.defaultEnabled)
        writer.writeBoolean(value.enabled)
        BaboonBinTools.writeString(writer, value.choice)
        BaboonBinTools.writeString(writer, value.`override`)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingProfile] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingProfile(
            userId = _root_.ponygirls.wire.Ueba.string(wire),
            admin = _root_.ponygirls.wire.Ueba.flag(wire),
            allowOptIn = _root_.ponygirls.wire.Ueba.flag(wire),
            allowOptOut = _root_.ponygirls.wire.Ueba.flag(wire),
            defaultEnabled = _root_.ponygirls.wire.Ueba.flag(wire),
            enabled = _root_.ponygirls.wire.Ueba.flag(wire),
            choice = _root_.ponygirls.wire.Ueba.string(wire),
            `override` = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // userId: #str
      // choice: #str
      // override: #str
      3
    }
  
    def baboonDomainVersion: String = IndexingProfile.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingProfile.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingProfile.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingProfile]] = Lazy(IndexingProfile_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingProfile]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingProfile] = LazyInstance.value
  }
}