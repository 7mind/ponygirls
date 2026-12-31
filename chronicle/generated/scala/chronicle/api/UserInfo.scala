import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class UserInfo(
    id: String,
    login: String,
    scopes: List[Scope]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = UserInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = UserInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = UserInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = UserInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = UserInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = UserInfo.baboonMinReaderVersions
  }
  
  object UserInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#UserInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[UserInfo] = UserInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[UserInfo] = UserInfo_UEBACodec.instance
  }
  
  object UserInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[UserInfo, BaboonJsonCodec[UserInfo]] {
    def encode(ctx: BaboonCodecContext, value: UserInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "login" -> Json.fromString(value.login),
        "scopes" -> Json.fromValues(value.scopes.map(e => Scope_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, UserInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            login <- getField(jsonObject, "login").flatMap(v => decodeString(v.hcursor))
            scopes <- getField(jsonObject, "scopes").flatMap(v => decodeList(Scope_JsonCodec.circeDecoder)(v.hcursor))
          } yield UserInfo(id,login,scopes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to UserInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = UserInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UserInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UserInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[UserInfo]] = Lazy(UserInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[UserInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[UserInfo] = LazyInstance.value
  }
  
  
  object UserInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[UserInfo, BaboonBinCodec[UserInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: UserInfo): Unit = {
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
        writer.writeInt(value.scopes.size)
        value.scopes.foreach {
          i =>
            Scope_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, UserInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          UserInfo(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            login = _root_.ponygirls.wire.Ueba.string(wire),
            scopes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Scope_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // login: #str
      // scopes: #lst[chronicle.api/:#Scope]
      3
    }
  
    def baboonDomainVersion: String = UserInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UserInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UserInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[UserInfo]] = Lazy(UserInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[UserInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[UserInfo] = LazyInstance.value
  }
}