import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class TokenInfo(
    id: UUID,
    name: String,
    scopes: List[Scope],
    createdAt: String,
    revoked: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = TokenInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = TokenInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = TokenInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = TokenInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = TokenInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = TokenInfo.baboonMinReaderVersions
  }
  
  object TokenInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#TokenInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[TokenInfo] = TokenInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[TokenInfo] = TokenInfo_UEBACodec.instance
  }
  
  object TokenInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[TokenInfo, BaboonJsonCodec[TokenInfo]] {
    def encode(ctx: BaboonCodecContext, value: TokenInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "name" -> Json.fromString(value.name),
        "scopes" -> Json.fromValues(value.scopes.map(e => Scope_JsonCodec.instance.encode(ctx, e))),
        "createdAt" -> Json.fromString(value.createdAt),
        "revoked" -> Json.fromBoolean(value.revoked)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, TokenInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            scopes <- getField(jsonObject, "scopes").flatMap(v => decodeList(Scope_JsonCodec.circeDecoder)(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            revoked <- getField(jsonObject, "revoked").flatMap(v => decodeBoolean(v.hcursor))
          } yield TokenInfo(id,name,scopes,createdAt,revoked)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to TokenInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = TokenInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TokenInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TokenInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[TokenInfo]] = Lazy(TokenInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[TokenInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[TokenInfo] = LazyInstance.value
  }
  
  
  object TokenInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[TokenInfo, BaboonBinCodec[TokenInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: TokenInfo): Unit = {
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
              // scopes: #lst[chronicle.api/:#Scope]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.scopes.size)
              value.scopes.foreach {
                i =>
                  Scope_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
              // revoked: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.revoked)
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
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeString(writer, value.name)
        writer.writeInt(value.scopes.size)
        value.scopes.foreach {
          i =>
            Scope_UEBACodec.instance.encode(ctx, writer, i)
        }
        BaboonBinTools.writeString(writer, value.createdAt)
        writer.writeBoolean(value.revoked)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, TokenInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          TokenInfo(
            id = BaboonBinTools.readUid(wire),
            name = _root_.ponygirls.wire.Ueba.string(wire),
            scopes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Scope_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            revoked = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // scopes: #lst[chronicle.api/:#Scope]
      // createdAt: #str
      3
    }
  
    def baboonDomainVersion: String = TokenInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TokenInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TokenInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[TokenInfo]] = Lazy(TokenInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[TokenInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[TokenInfo] = LazyInstance.value
  }
}