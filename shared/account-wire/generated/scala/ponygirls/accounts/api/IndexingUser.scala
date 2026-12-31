import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class IndexingUser(
    userId: String,
    displayName: String,
    defaultEnabled: Boolean,
    enabled: Boolean,
    choice: String,
    `override`: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingUser.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingUser.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingUser.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingUser.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingUser.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingUser.baboonMinReaderVersions
  }
  
  object IndexingUser {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#IndexingUser"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingUser] = IndexingUser_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingUser] = IndexingUser_UEBACodec.instance
  }
  
  object IndexingUser_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingUser, BaboonJsonCodec[IndexingUser]] {
    def encode(ctx: BaboonCodecContext, value: IndexingUser): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "userId" -> Json.fromString(value.userId),
        "displayName" -> Json.fromString(value.displayName),
        "defaultEnabled" -> Json.fromBoolean(value.defaultEnabled),
        "enabled" -> Json.fromBoolean(value.enabled),
        "choice" -> Json.fromString(value.choice),
        "override" -> Json.fromString(value.`override`)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingUser] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            userId <- getField(jsonObject, "userId").flatMap(v => decodeString(v.hcursor))
            displayName <- getField(jsonObject, "displayName").flatMap(v => decodeString(v.hcursor))
            defaultEnabled <- getField(jsonObject, "defaultEnabled").flatMap(v => decodeBoolean(v.hcursor))
            enabled <- getField(jsonObject, "enabled").flatMap(v => decodeBoolean(v.hcursor))
            choice <- getField(jsonObject, "choice").flatMap(v => decodeString(v.hcursor))
            `override` <- getField(jsonObject, "override").flatMap(v => decodeString(v.hcursor))
          } yield IndexingUser(userId,displayName,defaultEnabled,enabled,choice,`override`)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingUser: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingUser.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingUser.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingUser.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingUser]] = Lazy(IndexingUser_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingUser]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingUser] = LazyInstance.value
  }
  
  
  object IndexingUser_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingUser, BaboonBinCodec[IndexingUser]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingUser): Unit = {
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
        BaboonBinTools.writeString(writer, value.displayName)
        writer.writeBoolean(value.defaultEnabled)
        writer.writeBoolean(value.enabled)
        BaboonBinTools.writeString(writer, value.choice)
        BaboonBinTools.writeString(writer, value.`override`)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingUser] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingUser(
            userId = _root_.ponygirls.wire.Ueba.string(wire),
            displayName = _root_.ponygirls.wire.Ueba.string(wire),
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
      // displayName: #str
      // choice: #str
      // override: #str
      4
    }
  
    def baboonDomainVersion: String = IndexingUser.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingUser.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingUser.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingUser]] = Lazy(IndexingUser_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingUser]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingUser] = LazyInstance.value
  }
}