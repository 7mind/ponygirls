import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Token(
    id: String,
    name: String,
    source: String,
    createdAt: Option[String],
    revoked: Boolean,
    scopes: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Token.baboonDomainVersion
    override def baboonDomainIdentifier: String = Token.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Token.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Token.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Token.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Token.baboonMinReaderVersions
  }
  
  object Token {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Token"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Token] = Token_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Token] = Token_UEBACodec.instance
  }
  
  object Token_JsonCodec extends BaboonJsonCodec.BaseGenerated[Token, BaboonJsonCodec[Token]] {
    def encode(ctx: BaboonCodecContext, value: Token): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "name" -> Json.fromString(value.name),
        "source" -> Json.fromString(value.source),
        "createdAt" -> value.createdAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "revoked" -> Json.fromBoolean(value.revoked),
        "scopes" -> Json.fromValues(value.scopes.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Token] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            revoked <- getField(jsonObject, "revoked").flatMap(v => decodeBoolean(v.hcursor))
            scopes <- getField(jsonObject, "scopes").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield Token(id,name,source,createdAt,revoked,scopes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Token: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Token.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Token.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Token.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Token]] = Lazy(Token_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Token]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Token] = LazyInstance.value
  }
  
  
  object Token_UEBACodec extends BaboonBinCodec.BaseGenerated[Token, BaboonBinCodec[Token]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Token): Unit = {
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
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
              // createdAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.createdAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.createdAt.get)
              }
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
            {
              // scopes: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.scopes.size)
              value.scopes.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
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
        BaboonBinTools.writeString(writer, value.id)
        BaboonBinTools.writeString(writer, value.name)
        BaboonBinTools.writeString(writer, value.source)
        if (value.createdAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.createdAt.get)
        }
        writer.writeBoolean(value.revoked)
        writer.writeInt(value.scopes.size)
        value.scopes.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Token] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Token(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            name = _root_.ponygirls.wire.Ueba.string(wire),
            source = _root_.ponygirls.wire.Ueba.string(wire),
            createdAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            revoked = _root_.ponygirls.wire.Ueba.flag(wire),
            scopes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // name: #str
      // source: #str
      // createdAt: #opt[#str]
      // scopes: #lst[#str]
      5
    }
  
    def baboonDomainVersion: String = Token.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Token.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Token.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Token]] = Lazy(Token_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Token]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Token] = LazyInstance.value
  }
}