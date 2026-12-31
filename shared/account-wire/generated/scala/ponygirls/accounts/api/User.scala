import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class User(
    id: String,
    login: String,
    displayName: String,
    actor: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = User.baboonDomainVersion
    override def baboonDomainIdentifier: String = User.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = User.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = User.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = User.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = User.baboonMinReaderVersions
  }
  
  object User {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#User"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[User] = User_JsonCodec.instance
    def codecUeba: BaboonBinCodec[User] = User_UEBACodec.instance
  }
  
  object User_JsonCodec extends BaboonJsonCodec.BaseGenerated[User, BaboonJsonCodec[User]] {
    def encode(ctx: BaboonCodecContext, value: User): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "login" -> Json.fromString(value.login),
        "displayName" -> Json.fromString(value.displayName),
        "actor" -> Json.fromString(value.actor)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, User] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            login <- getField(jsonObject, "login").flatMap(v => decodeString(v.hcursor))
            displayName <- getField(jsonObject, "displayName").flatMap(v => decodeString(v.hcursor))
            actor <- getField(jsonObject, "actor").flatMap(v => decodeString(v.hcursor))
          } yield User(id,login,displayName,actor)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to User: object expected"))
      }
    }
  
    def baboonDomainVersion: String = User.baboonDomainVersion
    
    def baboonDomainIdentifier: String = User.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = User.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[User]] = Lazy(User_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[User]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[User] = LazyInstance.value
  }
  
  
  object User_UEBACodec extends BaboonBinCodec.BaseGenerated[User, BaboonBinCodec[User]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: User): Unit = {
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
              // login: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.login)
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
              // actor: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.actor)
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
        BaboonBinTools.writeString(writer, value.login)
        BaboonBinTools.writeString(writer, value.displayName)
        BaboonBinTools.writeString(writer, value.actor)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, User] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          User(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            login = _root_.ponygirls.wire.Ueba.string(wire),
            displayName = _root_.ponygirls.wire.Ueba.string(wire),
            actor = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // login: #str
      // displayName: #str
      // actor: #str
      4
    }
  
    def baboonDomainVersion: String = User.baboonDomainVersion
    
    def baboonDomainIdentifier: String = User.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = User.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[User]] = Lazy(User_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[User]] = cachedLazyInstance
    override def instance: BaboonBinCodec[User] = LazyInstance.value
  }
}