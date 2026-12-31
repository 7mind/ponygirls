import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SignInProvider(
    name: String,
    kind: String,
    enabled: Boolean,
    label: String,
    redirect: String,
    settings: List[PublicSetting],
    keysFetchedAt: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SignInProvider.baboonDomainVersion
    override def baboonDomainIdentifier: String = SignInProvider.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SignInProvider.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SignInProvider.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SignInProvider.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SignInProvider.baboonMinReaderVersions
  }
  
  object SignInProvider {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SignInProvider"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SignInProvider] = SignInProvider_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SignInProvider] = SignInProvider_UEBACodec.instance
  }
  
  object SignInProvider_JsonCodec extends BaboonJsonCodec.BaseGenerated[SignInProvider, BaboonJsonCodec[SignInProvider]] {
    def encode(ctx: BaboonCodecContext, value: SignInProvider): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "name" -> Json.fromString(value.name),
        "kind" -> Json.fromString(value.kind),
        "enabled" -> Json.fromBoolean(value.enabled),
        "label" -> Json.fromString(value.label),
        "redirect" -> Json.fromString(value.redirect),
        "settings" -> Json.fromValues(value.settings.map(e => PublicSetting_JsonCodec.instance.encode(ctx, e))),
        "keysFetchedAt" -> value.keysFetchedAt.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SignInProvider] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => decodeString(v.hcursor))
            enabled <- getField(jsonObject, "enabled").flatMap(v => decodeBoolean(v.hcursor))
            label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
            redirect <- getField(jsonObject, "redirect").flatMap(v => decodeString(v.hcursor))
            settings <- getField(jsonObject, "settings").flatMap(v => decodeList(PublicSetting_JsonCodec.circeDecoder)(v.hcursor))
            keysFetchedAt <- getField(jsonObject, "keysFetchedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield SignInProvider(name,kind,enabled,label,redirect,settings,keysFetchedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SignInProvider: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SignInProvider.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignInProvider.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignInProvider.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SignInProvider]] = Lazy(SignInProvider_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SignInProvider]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SignInProvider] = LazyInstance.value
  }
  
  
  object SignInProvider_UEBACodec extends BaboonBinCodec.BaseGenerated[SignInProvider, BaboonBinCodec[SignInProvider]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SignInProvider): Unit = {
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
              // kind: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // enabled: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.enabled)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
              // redirect: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.redirect)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // settings: #lst[ponygirls.accounts.api/:#PublicSetting]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.settings.size)
              value.settings.foreach {
                i =>
                  PublicSetting_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // keysFetchedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.keysFetchedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.keysFetchedAt.get)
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
        BaboonBinTools.writeString(writer, value.name)
        BaboonBinTools.writeString(writer, value.kind)
        writer.writeBoolean(value.enabled)
        BaboonBinTools.writeString(writer, value.label)
        BaboonBinTools.writeString(writer, value.redirect)
        writer.writeInt(value.settings.size)
        value.settings.foreach {
          i =>
            PublicSetting_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.keysFetchedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.keysFetchedAt.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SignInProvider] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SignInProvider(
            name = _root_.ponygirls.wire.Ueba.string(wire),
            kind = _root_.ponygirls.wire.Ueba.string(wire),
            enabled = _root_.ponygirls.wire.Ueba.flag(wire),
            label = _root_.ponygirls.wire.Ueba.string(wire),
            redirect = _root_.ponygirls.wire.Ueba.string(wire),
            settings = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => PublicSetting_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            keysFetchedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // kind: #str
      // label: #str
      // redirect: #str
      // settings: #lst[ponygirls.accounts.api/:#PublicSetting]
      // keysFetchedAt: #opt[#str]
      6
    }
  
    def baboonDomainVersion: String = SignInProvider.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignInProvider.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignInProvider.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SignInProvider]] = Lazy(SignInProvider_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SignInProvider]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SignInProvider] = LazyInstance.value
  }
}