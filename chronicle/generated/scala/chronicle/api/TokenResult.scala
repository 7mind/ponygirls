import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class TokenResult(
    token: TokenInfo,
    secret: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = TokenResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = TokenResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = TokenResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = TokenResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = TokenResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = TokenResult.baboonMinReaderVersions
  }
  
  object TokenResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#TokenResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[TokenResult] = TokenResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[TokenResult] = TokenResult_UEBACodec.instance
  }
  
  object TokenResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[TokenResult, BaboonJsonCodec[TokenResult]] {
    def encode(ctx: BaboonCodecContext, value: TokenResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "token" -> TokenInfo_JsonCodec.instance.encode(ctx, value.token),
        "secret" -> value.secret.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, TokenResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            token <- getField(jsonObject, "token").flatMap(v => TokenInfo_JsonCodec.circeDecoder(v.hcursor))
            secret <- getField(jsonObject, "secret").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield TokenResult(token,secret)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to TokenResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = TokenResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TokenResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TokenResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[TokenResult]] = Lazy(TokenResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[TokenResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[TokenResult] = LazyInstance.value
  }
  
  
  object TokenResult_UEBACodec extends BaboonBinCodec.BaseGenerated[TokenResult, BaboonBinCodec[TokenResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: TokenResult): Unit = {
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
              // token: chronicle.api/:#TokenInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              TokenInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.token)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // secret: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.secret.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.secret.get)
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
        TokenInfo_UEBACodec.instance.encode(ctx, writer, value.token)
        if (value.secret.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.secret.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, TokenResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          TokenResult(
            token = TokenInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            secret = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // token: chronicle.api/:#TokenInfo
      // secret: #opt[#str]
      2
    }
  
    def baboonDomainVersion: String = TokenResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TokenResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TokenResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[TokenResult]] = Lazy(TokenResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[TokenResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[TokenResult] = LazyInstance.value
  }
}