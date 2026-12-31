import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Account(
    user: User,
    tokens: List[Token],
    scopes: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Account.baboonDomainVersion
    override def baboonDomainIdentifier: String = Account.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Account.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Account.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Account.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Account.baboonMinReaderVersions
  }
  
  object Account {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Account"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Account] = Account_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Account] = Account_UEBACodec.instance
  }
  
  object Account_JsonCodec extends BaboonJsonCodec.BaseGenerated[Account, BaboonJsonCodec[Account]] {
    def encode(ctx: BaboonCodecContext, value: Account): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "user" -> User_JsonCodec.instance.encode(ctx, value.user),
        "tokens" -> Json.fromValues(value.tokens.map(e => Token_JsonCodec.instance.encode(ctx, e))),
        "scopes" -> Json.fromValues(value.scopes.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Account] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            user <- getField(jsonObject, "user").flatMap(v => User_JsonCodec.circeDecoder(v.hcursor))
            tokens <- getField(jsonObject, "tokens").flatMap(v => decodeList(Token_JsonCodec.circeDecoder)(v.hcursor))
            scopes <- getField(jsonObject, "scopes").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield Account(user,tokens,scopes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Account: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Account.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Account.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Account.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Account]] = Lazy(Account_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Account]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Account] = LazyInstance.value
  }
  
  
  object Account_UEBACodec extends BaboonBinCodec.BaseGenerated[Account, BaboonBinCodec[Account]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Account): Unit = {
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
              // user: ponygirls.accounts.api/:#User
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              User_UEBACodec.instance.encode(ctx, fakeWriter, value.user)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // tokens: #lst[ponygirls.accounts.api/:#Token]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tokens.size)
              value.tokens.foreach {
                i =>
                  Token_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        User_UEBACodec.instance.encode(ctx, writer, value.user)
        writer.writeInt(value.tokens.size)
        value.tokens.foreach {
          i =>
            Token_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.scopes.size)
        value.scopes.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Account] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Account(
            user = User_UEBACodec.instance.decode(ctx, wire).toTry.get,
            tokens = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Token_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            scopes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // user: ponygirls.accounts.api/:#User
      // tokens: #lst[ponygirls.accounts.api/:#Token]
      // scopes: #lst[#str]
      3
    }
  
    def baboonDomainVersion: String = Account.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Account.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Account.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Account]] = Lazy(Account_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Account]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Account] = LazyInstance.value
  }
}