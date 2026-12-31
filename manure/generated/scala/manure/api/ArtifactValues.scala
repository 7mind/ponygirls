import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class ArtifactValues(
    artifactId: String,
    editable: Boolean,
    revision: Long,
    updatedAt: Option[String],
    entries: List[ValueEntry]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArtifactValues.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArtifactValues.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArtifactValues.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArtifactValues.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArtifactValues.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArtifactValues.baboonMinReaderVersions
  }
  
  object ArtifactValues {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ArtifactValues"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArtifactValues] = ArtifactValues_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ArtifactValues] = ArtifactValues_UEBACodec.instance
  }
  
  object ArtifactValues_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArtifactValues, BaboonJsonCodec[ArtifactValues]] {
    def encode(ctx: BaboonCodecContext, value: ArtifactValues): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "artifactId" -> Json.fromString(value.artifactId),
        "editable" -> Json.fromBoolean(value.editable),
        "revision" -> Json.fromString(value.revision.toString),
        "updatedAt" -> value.updatedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "entries" -> Json.fromValues(value.entries.map(e => ValueEntry_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArtifactValues] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            artifactId <- getField(jsonObject, "artifactId").flatMap(v => decodeString(v.hcursor))
            editable <- getField(jsonObject, "editable").flatMap(v => decodeBoolean(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            updatedAt <- getField(jsonObject, "updatedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            entries <- getField(jsonObject, "entries").flatMap(v => decodeList(ValueEntry_JsonCodec.circeDecoder)(v.hcursor))
          } yield ArtifactValues(artifactId,editable,revision,updatedAt,entries)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArtifactValues: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArtifactValues.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArtifactValues.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArtifactValues.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArtifactValues]] = Lazy(ArtifactValues_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArtifactValues]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArtifactValues] = LazyInstance.value
  }
  
  
  object ArtifactValues_UEBACodec extends BaboonBinCodec.BaseGenerated[ArtifactValues, BaboonBinCodec[ArtifactValues]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArtifactValues): Unit = {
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
              // artifactId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.artifactId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // editable: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.editable)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // updatedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.updatedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.updatedAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // entries: #lst[manure.api/:#ValueEntry]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.entries.size)
              value.entries.foreach {
                i =>
                  ValueEntry_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeString(writer, value.artifactId)
        writer.writeBoolean(value.editable)
        writer.writeLong(value.revision)
        if (value.updatedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.updatedAt.get)
        }
        writer.writeInt(value.entries.size)
        value.entries.foreach {
          i =>
            ValueEntry_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArtifactValues] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ArtifactValues(
            artifactId = _root_.ponygirls.wire.Ueba.string(wire),
            editable = _root_.ponygirls.wire.Ueba.flag(wire),
            revision = wire.readLong(),
            updatedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            entries = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ValueEntry_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // artifactId: #str
      // updatedAt: #opt[#str]
      // entries: #lst[manure.api/:#ValueEntry]
      3
    }
  
    def baboonDomainVersion: String = ArtifactValues.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArtifactValues.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArtifactValues.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArtifactValues]] = Lazy(ArtifactValues_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArtifactValues]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArtifactValues] = LazyInstance.value
  }
}