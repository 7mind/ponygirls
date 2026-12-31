import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class IssuedToken(
    token: Token,
    secret: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IssuedToken.baboonDomainVersion
    override def baboonDomainIdentifier: String = IssuedToken.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IssuedToken.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IssuedToken.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IssuedToken.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IssuedToken.baboonMinReaderVersions
  }
  
  object IssuedToken {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#IssuedToken"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IssuedToken] = IssuedToken_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IssuedToken] = IssuedToken_UEBACodec.instance
  }
  
  object IssuedToken_JsonCodec extends BaboonJsonCodec.BaseGenerated[IssuedToken, BaboonJsonCodec[IssuedToken]] {
    def encode(ctx: BaboonCodecContext, value: IssuedToken): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "token" -> Token_JsonCodec.instance.encode(ctx, value.token),
        "secret" -> Json.fromString(value.secret)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IssuedToken] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            token <- getField(jsonObject, "token").flatMap(v => Token_JsonCodec.circeDecoder(v.hcursor))
            secret <- getField(jsonObject, "secret").flatMap(v => decodeString(v.hcursor))
          } yield IssuedToken(token,secret)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IssuedToken: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IssuedToken.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IssuedToken.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IssuedToken.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IssuedToken]] = Lazy(IssuedToken_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IssuedToken]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IssuedToken] = LazyInstance.value
  }
  
  
  object IssuedToken_UEBACodec extends BaboonBinCodec.BaseGenerated[IssuedToken, BaboonBinCodec[IssuedToken]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IssuedToken): Unit = {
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
              // token: ponygirls.accounts.api/:#Token
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Token_UEBACodec.instance.encode(ctx, fakeWriter, value.token)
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
        Token_UEBACodec.instance.encode(ctx, writer, value.token)
        BaboonBinTools.writeString(writer, value.secret)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IssuedToken] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IssuedToken(
            token = Token_UEBACodec.instance.decode(ctx, wire).toTry.get,
            secret = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // token: ponygirls.accounts.api/:#Token
      // secret: #str
      2
    }
  
    def baboonDomainVersion: String = IssuedToken.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IssuedToken.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IssuedToken.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IssuedToken]] = Lazy(IssuedToken_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IssuedToken]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IssuedToken] = LazyInstance.value
  }
}