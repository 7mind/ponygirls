import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ListedToken(
    info: TokenInfo,
    source: TokenSource
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ListedToken.baboonDomainVersion
    override def baboonDomainIdentifier: String = ListedToken.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ListedToken.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ListedToken.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ListedToken.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ListedToken.baboonMinReaderVersions
  }
  
  object ListedToken {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ListedToken"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ListedToken] = ListedToken_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ListedToken] = ListedToken_UEBACodec.instance
  }
  
  object ListedToken_JsonCodec extends BaboonJsonCodec.BaseGenerated[ListedToken, BaboonJsonCodec[ListedToken]] {
    def encode(ctx: BaboonCodecContext, value: ListedToken): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "info" -> TokenInfo_JsonCodec.instance.encode(ctx, value.info),
        "source" -> TokenSource_JsonCodec.instance.encode(ctx, value.source)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ListedToken] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            info <- getField(jsonObject, "info").flatMap(v => TokenInfo_JsonCodec.circeDecoder(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => TokenSource_JsonCodec.circeDecoder(v.hcursor))
          } yield ListedToken(info,source)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ListedToken: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ListedToken.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ListedToken.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ListedToken.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ListedToken]] = Lazy(ListedToken_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ListedToken]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ListedToken] = LazyInstance.value
  }
  
  
  object ListedToken_UEBACodec extends BaboonBinCodec.BaseGenerated[ListedToken, BaboonBinCodec[ListedToken]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ListedToken): Unit = {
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
              // info: chronicle.api/:#TokenInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              TokenInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.info)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // source: chronicle.api/:#TokenSource
              val before = writeMemoryStream.size()
              TokenSource_UEBACodec.instance.encode(ctx, fakeWriter, value.source)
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
        TokenInfo_UEBACodec.instance.encode(ctx, writer, value.info)
        TokenSource_UEBACodec.instance.encode(ctx, writer, value.source)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ListedToken] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ListedToken(
            info = TokenInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            source = TokenSource_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // info: chronicle.api/:#TokenInfo
      1
    }
  
    def baboonDomainVersion: String = ListedToken.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ListedToken.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ListedToken.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ListedToken]] = Lazy(ListedToken_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ListedToken]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ListedToken] = LazyInstance.value
  }
}