import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.api {
  final case class CredentialInfo(
    id: UUID,
    name: String,
    forge: ForgeKind,
    host: String,
    revision: Int,
    createdAt: String,
    updatedAt: String,
    mode: CredentialMode,
    oauthClientId: Option[String],
    expiresAt: Option[String],
    refreshHealth: Option[RefreshHealth]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CredentialInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = CredentialInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CredentialInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CredentialInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CredentialInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CredentialInfo.baboonMinReaderVersions
  }
  
  object CredentialInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#CredentialInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CredentialInfo] = CredentialInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CredentialInfo] = CredentialInfo_UEBACodec.instance
  }
  
  object CredentialInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[CredentialInfo, BaboonJsonCodec[CredentialInfo]] {
    def encode(ctx: BaboonCodecContext, value: CredentialInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "name" -> Json.fromString(value.name),
        "forge" -> ForgeKind_JsonCodec.instance.encode(ctx, value.forge),
        "host" -> Json.fromString(value.host),
        "revision" -> Json.fromInt(value.revision),
        "createdAt" -> Json.fromString(value.createdAt),
        "updatedAt" -> Json.fromString(value.updatedAt),
        "mode" -> CredentialMode_JsonCodec.instance.encode(ctx, value.mode),
        "oauthClientId" -> value.oauthClientId.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "expiresAt" -> value.expiresAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "refreshHealth" -> value.refreshHealth.map(v => RefreshHealth_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CredentialInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            forge <- getField(jsonObject, "forge").flatMap(v => ForgeKind_JsonCodec.circeDecoder(v.hcursor))
            host <- getField(jsonObject, "host").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            updatedAt <- getField(jsonObject, "updatedAt").flatMap(v => decodeString(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => CredentialMode_JsonCodec.circeDecoder(v.hcursor))
            oauthClientId <- getField(jsonObject, "oauthClientId").flatMap(v => decodeOption(decodeString)(v.hcursor))
            expiresAt <- getField(jsonObject, "expiresAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            refreshHealth <- getField(jsonObject, "refreshHealth").flatMap(v => decodeOption(RefreshHealth_JsonCodec.circeDecoder)(v.hcursor))
          } yield CredentialInfo(id,name,forge,host,revision,createdAt,updatedAt,mode,oauthClientId,expiresAt,refreshHealth)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CredentialInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CredentialInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CredentialInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CredentialInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CredentialInfo]] = Lazy(CredentialInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CredentialInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CredentialInfo] = LazyInstance.value
  }
  
  
  object CredentialInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[CredentialInfo, BaboonBinCodec[CredentialInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CredentialInfo): Unit = {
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
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // forge: rites.api/:#ForgeKind
              val before = writeMemoryStream.size()
              ForgeKind_UEBACodec.instance.encode(ctx, fakeWriter, value.forge)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // host: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.host)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // createdAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // updatedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.updatedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // mode: rites.api/:#CredentialMode
              val before = writeMemoryStream.size()
              CredentialMode_UEBACodec.instance.encode(ctx, fakeWriter, value.mode)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // oauthClientId: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.oauthClientId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.oauthClientId.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expiresAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.expiresAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.expiresAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // refreshHealth: #opt[rites.api/:#RefreshHealth]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.refreshHealth.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                RefreshHealth_UEBACodec.instance.encode(ctx, fakeWriter, value.refreshHealth.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeString(writer, value.name)
        ForgeKind_UEBACodec.instance.encode(ctx, writer, value.forge)
        BaboonBinTools.writeString(writer, value.host)
        writer.writeInt(value.revision)
        BaboonBinTools.writeString(writer, value.createdAt)
        BaboonBinTools.writeString(writer, value.updatedAt)
        CredentialMode_UEBACodec.instance.encode(ctx, writer, value.mode)
        if (value.oauthClientId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.oauthClientId.get)
        }
        if (value.expiresAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.expiresAt.get)
        }
        if (value.refreshHealth.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          RefreshHealth_UEBACodec.instance.encode(ctx, writer, value.refreshHealth.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CredentialInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CredentialInfo(
            id = BaboonBinTools.readUid(wire),
            name = _root_.ponygirls.wire.Ueba.string(wire),
            forge = ForgeKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            host = _root_.ponygirls.wire.Ueba.string(wire),
            revision = wire.readInt(),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            updatedAt = _root_.ponygirls.wire.Ueba.string(wire),
            mode = CredentialMode_UEBACodec.instance.decode(ctx, wire).toTry.get,
            oauthClientId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            expiresAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            refreshHealth = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(RefreshHealth_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // host: #str
      // createdAt: #str
      // updatedAt: #str
      // oauthClientId: #opt[#str]
      // expiresAt: #opt[#str]
      // refreshHealth: #opt[rites.api/:#RefreshHealth]
      7
    }
  
    def baboonDomainVersion: String = CredentialInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CredentialInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CredentialInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CredentialInfo]] = Lazy(CredentialInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CredentialInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CredentialInfo] = LazyInstance.value
  }
}