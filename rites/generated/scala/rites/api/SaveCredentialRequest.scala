import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.api {
  final case class SaveCredentialRequest(
    id: Option[UUID],
    name: String,
    forge: ForgeKind,
    host: String,
    secret: String,
    expectedRevision: Int,
    mode: CredentialMode,
    oauthClientId: Option[String],
    refreshToken: Option[String],
    expiresAt: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SaveCredentialRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SaveCredentialRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SaveCredentialRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SaveCredentialRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SaveCredentialRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SaveCredentialRequest.baboonMinReaderVersions
  }
  
  object SaveCredentialRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#SaveCredentialRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SaveCredentialRequest] = SaveCredentialRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SaveCredentialRequest] = SaveCredentialRequest_UEBACodec.instance
  }
  
  object SaveCredentialRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SaveCredentialRequest, BaboonJsonCodec[SaveCredentialRequest]] {
    def encode(ctx: BaboonCodecContext, value: SaveCredentialRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> value.id.map(v => Json.fromString(v.toString())).getOrElse(Json.Null),
        "name" -> Json.fromString(value.name),
        "forge" -> ForgeKind_JsonCodec.instance.encode(ctx, value.forge),
        "host" -> Json.fromString(value.host),
        "secret" -> Json.fromString(value.secret),
        "expectedRevision" -> Json.fromInt(value.expectedRevision),
        "mode" -> CredentialMode_JsonCodec.instance.encode(ctx, value.mode),
        "oauthClientId" -> value.oauthClientId.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "refreshToken" -> value.refreshToken.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "expiresAt" -> value.expiresAt.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SaveCredentialRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeOption(decodeUUID)(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            forge <- getField(jsonObject, "forge").flatMap(v => ForgeKind_JsonCodec.circeDecoder(v.hcursor))
            host <- getField(jsonObject, "host").flatMap(v => decodeString(v.hcursor))
            secret <- getField(jsonObject, "secret").flatMap(v => decodeString(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => CredentialMode_JsonCodec.circeDecoder(v.hcursor))
            oauthClientId <- getField(jsonObject, "oauthClientId").flatMap(v => decodeOption(decodeString)(v.hcursor))
            refreshToken <- getField(jsonObject, "refreshToken").flatMap(v => decodeOption(decodeString)(v.hcursor))
            expiresAt <- getField(jsonObject, "expiresAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield SaveCredentialRequest(id,name,forge,host,secret,expectedRevision,mode,oauthClientId,refreshToken,expiresAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SaveCredentialRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SaveCredentialRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SaveCredentialRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SaveCredentialRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SaveCredentialRequest]] = Lazy(SaveCredentialRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SaveCredentialRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SaveCredentialRequest] = LazyInstance.value
  }
  
  
  object SaveCredentialRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SaveCredentialRequest, BaboonBinCodec[SaveCredentialRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SaveCredentialRequest): Unit = {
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
              // id: #opt[#uid]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.id.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeUid(fakeWriter, value.id.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(17, 1).contains(length), "Invalid UEBA field length: " + length)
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
              // secret: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.secret)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expectedRevision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.expectedRevision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
              // refreshToken: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.refreshToken.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.refreshToken.get)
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
        if (value.id.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeUid(writer, value.id.get)
        }
        BaboonBinTools.writeString(writer, value.name)
        ForgeKind_UEBACodec.instance.encode(ctx, writer, value.forge)
        BaboonBinTools.writeString(writer, value.host)
        BaboonBinTools.writeString(writer, value.secret)
        writer.writeInt(value.expectedRevision)
        CredentialMode_UEBACodec.instance.encode(ctx, writer, value.mode)
        if (value.oauthClientId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.oauthClientId.get)
        }
        if (value.refreshToken.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.refreshToken.get)
        }
        if (value.expiresAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.expiresAt.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SaveCredentialRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SaveCredentialRequest(
            id = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(BaboonBinTools.readUid(wire))),
            name = _root_.ponygirls.wire.Ueba.string(wire),
            forge = ForgeKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            host = _root_.ponygirls.wire.Ueba.string(wire),
            secret = _root_.ponygirls.wire.Ueba.string(wire),
            expectedRevision = wire.readInt(),
            mode = CredentialMode_UEBACodec.instance.decode(ctx, wire).toTry.get,
            oauthClientId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            refreshToken = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            expiresAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #opt[#uid]
      // name: #str
      // host: #str
      // secret: #str
      // oauthClientId: #opt[#str]
      // refreshToken: #opt[#str]
      // expiresAt: #opt[#str]
      7
    }
  
    def baboonDomainVersion: String = SaveCredentialRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SaveCredentialRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SaveCredentialRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SaveCredentialRequest]] = Lazy(SaveCredentialRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SaveCredentialRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SaveCredentialRequest] = LazyInstance.value
  }
}