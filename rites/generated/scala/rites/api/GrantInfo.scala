import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class GrantInfo(
    userId: String,
    login: String,
    role: GrantRole
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = GrantInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = GrantInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = GrantInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = GrantInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = GrantInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = GrantInfo.baboonMinReaderVersions
  }
  
  object GrantInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#GrantInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[GrantInfo] = GrantInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[GrantInfo] = GrantInfo_UEBACodec.instance
  }
  
  object GrantInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[GrantInfo, BaboonJsonCodec[GrantInfo]] {
    def encode(ctx: BaboonCodecContext, value: GrantInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "userId" -> Json.fromString(value.userId),
        "login" -> Json.fromString(value.login),
        "role" -> GrantRole_JsonCodec.instance.encode(ctx, value.role)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GrantInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            userId <- getField(jsonObject, "userId").flatMap(v => decodeString(v.hcursor))
            login <- getField(jsonObject, "login").flatMap(v => decodeString(v.hcursor))
            role <- getField(jsonObject, "role").flatMap(v => GrantRole_JsonCodec.circeDecoder(v.hcursor))
          } yield GrantInfo(userId,login,role)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to GrantInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = GrantInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GrantInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GrantInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GrantInfo]] = Lazy(GrantInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[GrantInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[GrantInfo] = LazyInstance.value
  }
  
  
  object GrantInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[GrantInfo, BaboonBinCodec[GrantInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GrantInfo): Unit = {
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
              // userId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.userId)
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
              // role: rites.api/:#GrantRole
              val before = writeMemoryStream.size()
              GrantRole_UEBACodec.instance.encode(ctx, fakeWriter, value.role)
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
        BaboonBinTools.writeString(writer, value.userId)
        BaboonBinTools.writeString(writer, value.login)
        GrantRole_UEBACodec.instance.encode(ctx, writer, value.role)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GrantInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          GrantInfo(
            userId = _root_.ponygirls.wire.Ueba.string(wire),
            login = _root_.ponygirls.wire.Ueba.string(wire),
            role = GrantRole_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // userId: #str
      // login: #str
      2
    }
  
    def baboonDomainVersion: String = GrantInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GrantInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GrantInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GrantInfo]] = Lazy(GrantInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[GrantInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[GrantInfo] = LazyInstance.value
  }
}