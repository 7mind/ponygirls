import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Earlier(
    manifest: Manifest,
    source: String,
    from: String,
    until: String,
    embedded: Option[Long],
    at: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Earlier.baboonDomainVersion
    override def baboonDomainIdentifier: String = Earlier.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Earlier.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Earlier.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Earlier.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Earlier.baboonMinReaderVersions
  }
  
  object Earlier {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Earlier"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Earlier] = Earlier_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Earlier] = Earlier_UEBACodec.instance
  }
  
  object Earlier_JsonCodec extends BaboonJsonCodec.BaseGenerated[Earlier, BaboonJsonCodec[Earlier]] {
    def encode(ctx: BaboonCodecContext, value: Earlier): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "manifest" -> Manifest_JsonCodec.instance.encode(ctx, value.manifest),
        "source" -> Json.fromString(value.source),
        "from" -> Json.fromString(value.from),
        "until" -> Json.fromString(value.until),
        "embedded" -> value.embedded.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "at" -> value.at.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Earlier] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            manifest <- getField(jsonObject, "manifest").flatMap(v => Manifest_JsonCodec.circeDecoder(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => decodeString(v.hcursor))
            from <- getField(jsonObject, "from").flatMap(v => decodeString(v.hcursor))
            until <- getField(jsonObject, "until").flatMap(v => decodeString(v.hcursor))
            embedded <- getField(jsonObject, "embedded").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            at <- getField(jsonObject, "at").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield Earlier(manifest,source,from,until,embedded,at)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Earlier: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Earlier.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Earlier.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Earlier.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Earlier]] = Lazy(Earlier_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Earlier]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Earlier] = LazyInstance.value
  }
  
  
  object Earlier_UEBACodec extends BaboonBinCodec.BaseGenerated[Earlier, BaboonBinCodec[Earlier]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Earlier): Unit = {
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
              // manifest: ponygirls.models.api/:#Manifest
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Manifest_UEBACodec.instance.encode(ctx, fakeWriter, value.manifest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // source: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // from: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.from)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // until: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.until)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // embedded: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.embedded.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.embedded.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // at: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.at.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.at.get)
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
        Manifest_UEBACodec.instance.encode(ctx, writer, value.manifest)
        BaboonBinTools.writeString(writer, value.source)
        BaboonBinTools.writeString(writer, value.from)
        BaboonBinTools.writeString(writer, value.until)
        if (value.embedded.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.embedded.get)
        }
        if (value.at.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.at.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Earlier] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Earlier(
            manifest = Manifest_UEBACodec.instance.decode(ctx, wire).toTry.get,
            source = _root_.ponygirls.wire.Ueba.string(wire),
            from = _root_.ponygirls.wire.Ueba.string(wire),
            until = _root_.ponygirls.wire.Ueba.string(wire),
            embedded = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            at = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // manifest: ponygirls.models.api/:#Manifest
      // source: #str
      // from: #str
      // until: #str
      // embedded: #opt[#i64]
      // at: #opt[#str]
      6
    }
  
    def baboonDomainVersion: String = Earlier.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Earlier.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Earlier.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Earlier]] = Lazy(Earlier_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Earlier]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Earlier] = LazyInstance.value
  }
}