import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class OwnIdentity(
    provider: String,
    label: String,
    login: Option[String],
    name: Option[String],
    checkedAt: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = OwnIdentity.baboonDomainVersion
    override def baboonDomainIdentifier: String = OwnIdentity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = OwnIdentity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = OwnIdentity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = OwnIdentity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = OwnIdentity.baboonMinReaderVersions
  }
  
  object OwnIdentity {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#OwnIdentity"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[OwnIdentity] = OwnIdentity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[OwnIdentity] = OwnIdentity_UEBACodec.instance
  }
  
  object OwnIdentity_JsonCodec extends BaboonJsonCodec.BaseGenerated[OwnIdentity, BaboonJsonCodec[OwnIdentity]] {
    def encode(ctx: BaboonCodecContext, value: OwnIdentity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "provider" -> Json.fromString(value.provider),
        "label" -> Json.fromString(value.label),
        "login" -> value.login.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "name" -> value.name.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "checkedAt" -> value.checkedAt.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, OwnIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            provider <- getField(jsonObject, "provider").flatMap(v => decodeString(v.hcursor))
            label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
            login <- getField(jsonObject, "login").flatMap(v => decodeOption(decodeString)(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeOption(decodeString)(v.hcursor))
            checkedAt <- getField(jsonObject, "checkedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield OwnIdentity(provider,label,login,name,checkedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to OwnIdentity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = OwnIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OwnIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OwnIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[OwnIdentity]] = Lazy(OwnIdentity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[OwnIdentity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[OwnIdentity] = LazyInstance.value
  }
  
  
  object OwnIdentity_UEBACodec extends BaboonBinCodec.BaseGenerated[OwnIdentity, BaboonBinCodec[OwnIdentity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: OwnIdentity): Unit = {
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
              // provider: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.provider)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // label: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.label)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // login: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.login.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.login.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // name: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.name.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.name.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // checkedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.checkedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.checkedAt.get)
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
        BaboonBinTools.writeString(writer, value.provider)
        BaboonBinTools.writeString(writer, value.label)
        if (value.login.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.login.get)
        }
        if (value.name.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.name.get)
        }
        if (value.checkedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.checkedAt.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, OwnIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          OwnIdentity(
            provider = _root_.ponygirls.wire.Ueba.string(wire),
            label = _root_.ponygirls.wire.Ueba.string(wire),
            login = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            name = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            checkedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // provider: #str
      // label: #str
      // login: #opt[#str]
      // name: #opt[#str]
      // checkedAt: #opt[#str]
      5
    }
  
    def baboonDomainVersion: String = OwnIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OwnIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OwnIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[OwnIdentity]] = Lazy(OwnIdentity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[OwnIdentity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[OwnIdentity] = LazyInstance.value
  }
}