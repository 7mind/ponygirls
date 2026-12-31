import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Manifest(
    id: String,
    model: String,
    revision: String,
    dimensions: Int,
    normalization: String,
    queryPrefix: String,
    documentPrefix: String,
    details: Option[Details]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Manifest.baboonDomainVersion
    override def baboonDomainIdentifier: String = Manifest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Manifest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Manifest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Manifest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Manifest.baboonMinReaderVersions
  }
  
  object Manifest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Manifest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Manifest] = Manifest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Manifest] = Manifest_UEBACodec.instance
  }
  
  object Manifest_JsonCodec extends BaboonJsonCodec.BaseGenerated[Manifest, BaboonJsonCodec[Manifest]] {
    def encode(ctx: BaboonCodecContext, value: Manifest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "model" -> Json.fromString(value.model),
        "revision" -> Json.fromString(value.revision),
        "dimensions" -> Json.fromInt(value.dimensions),
        "normalization" -> Json.fromString(value.normalization),
        "queryPrefix" -> Json.fromString(value.queryPrefix),
        "documentPrefix" -> Json.fromString(value.documentPrefix),
        "details" -> value.details.map(v => Details_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Manifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => decodeString(v.hcursor))
            dimensions <- getField(jsonObject, "dimensions").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            normalization <- getField(jsonObject, "normalization").flatMap(v => decodeString(v.hcursor))
            queryPrefix <- getField(jsonObject, "queryPrefix").flatMap(v => decodeString(v.hcursor))
            documentPrefix <- getField(jsonObject, "documentPrefix").flatMap(v => decodeString(v.hcursor))
            details <- getField(jsonObject, "details").flatMap(v => decodeOption(Details_JsonCodec.circeDecoder)(v.hcursor))
          } yield Manifest(id,model,revision,dimensions,normalization,queryPrefix,documentPrefix,details)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Manifest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Manifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Manifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Manifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Manifest]] = Lazy(Manifest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Manifest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Manifest] = LazyInstance.value
  }
  
  
  object Manifest_UEBACodec extends BaboonBinCodec.BaseGenerated[Manifest, BaboonBinCodec[Manifest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Manifest): Unit = {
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
              // model: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.model)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // dimensions: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.dimensions)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // normalization: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.normalization)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // queryPrefix: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.queryPrefix)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // documentPrefix: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.documentPrefix)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // details: #opt[ponygirls.models.api/:#Details]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.details.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Details_UEBACodec.instance.encode(ctx, fakeWriter, value.details.get)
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
        BaboonBinTools.writeString(writer, value.model)
        BaboonBinTools.writeString(writer, value.revision)
        writer.writeInt(value.dimensions)
        BaboonBinTools.writeString(writer, value.normalization)
        BaboonBinTools.writeString(writer, value.queryPrefix)
        BaboonBinTools.writeString(writer, value.documentPrefix)
        if (value.details.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Details_UEBACodec.instance.encode(ctx, writer, value.details.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Manifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Manifest(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            model = _root_.ponygirls.wire.Ueba.string(wire),
            revision = _root_.ponygirls.wire.Ueba.string(wire),
            dimensions = wire.readInt(),
            normalization = _root_.ponygirls.wire.Ueba.string(wire),
            queryPrefix = _root_.ponygirls.wire.Ueba.string(wire),
            documentPrefix = _root_.ponygirls.wire.Ueba.string(wire),
            details = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Details_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // model: #str
      // revision: #str
      // normalization: #str
      // queryPrefix: #str
      // documentPrefix: #str
      // details: #opt[ponygirls.models.api/:#Details]
      7
    }
  
    def baboonDomainVersion: String = Manifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Manifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Manifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Manifest]] = Lazy(Manifest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Manifest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Manifest] = LazyInstance.value
  }
}