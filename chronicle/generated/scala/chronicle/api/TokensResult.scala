import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class TokensResult(
    tokens: List[ListedToken]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = TokensResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = TokensResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = TokensResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = TokensResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = TokensResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = TokensResult.baboonMinReaderVersions
  }
  
  object TokensResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#TokensResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[TokensResult] = TokensResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[TokensResult] = TokensResult_UEBACodec.instance
  }
  
  object TokensResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[TokensResult, BaboonJsonCodec[TokensResult]] {
    def encode(ctx: BaboonCodecContext, value: TokensResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "tokens" -> Json.fromValues(value.tokens.map(e => ListedToken_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, TokensResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            tokens <- getField(jsonObject, "tokens").flatMap(v => decodeList(ListedToken_JsonCodec.circeDecoder)(v.hcursor))
          } yield TokensResult(tokens)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to TokensResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = TokensResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TokensResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TokensResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[TokensResult]] = Lazy(TokensResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[TokensResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[TokensResult] = LazyInstance.value
  }
  
  
  object TokensResult_UEBACodec extends BaboonBinCodec.BaseGenerated[TokensResult, BaboonBinCodec[TokensResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: TokensResult): Unit = {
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
              // tokens: #lst[chronicle.api/:#ListedToken]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tokens.size)
              value.tokens.foreach {
                i =>
                  ListedToken_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.tokens.size)
        value.tokens.foreach {
          i =>
            ListedToken_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, TokensResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          TokensResult(
            tokens = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ListedToken_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // tokens: #lst[chronicle.api/:#ListedToken]
      1
    }
  
    def baboonDomainVersion: String = TokensResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TokensResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TokensResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[TokensResult]] = Lazy(TokensResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[TokensResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[TokensResult] = LazyInstance.value
  }
}