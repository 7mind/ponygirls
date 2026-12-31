import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class SourceIdentity(
    collectorNamespace: String,
    discoveryRootId: String,
    format: SourceFormat,
    producerSessionId: String,
    subagentId: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SourceIdentity.baboonDomainVersion
    override def baboonDomainIdentifier: String = SourceIdentity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SourceIdentity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SourceIdentity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SourceIdentity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SourceIdentity.baboonMinReaderVersions
  }
  
  object SourceIdentity {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#SourceIdentity"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SourceIdentity] = SourceIdentity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SourceIdentity] = SourceIdentity_UEBACodec.instance
  }
  
  object SourceIdentity_JsonCodec extends BaboonJsonCodec.BaseGenerated[SourceIdentity, BaboonJsonCodec[SourceIdentity]] {
    def encode(ctx: BaboonCodecContext, value: SourceIdentity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "collectorNamespace" -> Json.fromString(value.collectorNamespace),
        "discoveryRootId" -> Json.fromString(value.discoveryRootId),
        "format" -> SourceFormat_JsonCodec.instance.encode(ctx, value.format),
        "producerSessionId" -> Json.fromString(value.producerSessionId),
        "subagentId" -> value.subagentId.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SourceIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            collectorNamespace <- getField(jsonObject, "collectorNamespace").flatMap(v => decodeString(v.hcursor))
            discoveryRootId <- getField(jsonObject, "discoveryRootId").flatMap(v => decodeString(v.hcursor))
            format <- getField(jsonObject, "format").flatMap(v => SourceFormat_JsonCodec.circeDecoder(v.hcursor))
            producerSessionId <- getField(jsonObject, "producerSessionId").flatMap(v => decodeString(v.hcursor))
            subagentId <- getField(jsonObject, "subagentId").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield SourceIdentity(collectorNamespace,discoveryRootId,format,producerSessionId,subagentId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SourceIdentity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SourceIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SourceIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SourceIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SourceIdentity]] = Lazy(SourceIdentity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SourceIdentity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SourceIdentity] = LazyInstance.value
  }
  
  
  object SourceIdentity_UEBACodec extends BaboonBinCodec.BaseGenerated[SourceIdentity, BaboonBinCodec[SourceIdentity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SourceIdentity): Unit = {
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
              // collectorNamespace: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.collectorNamespace)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // discoveryRootId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.discoveryRootId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // format: chronicle.api/:#SourceFormat
              val before = writeMemoryStream.size()
              SourceFormat_UEBACodec.instance.encode(ctx, fakeWriter, value.format)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // producerSessionId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.producerSessionId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // subagentId: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.subagentId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.subagentId.get)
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
        BaboonBinTools.writeString(writer, value.collectorNamespace)
        BaboonBinTools.writeString(writer, value.discoveryRootId)
        SourceFormat_UEBACodec.instance.encode(ctx, writer, value.format)
        BaboonBinTools.writeString(writer, value.producerSessionId)
        if (value.subagentId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.subagentId.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SourceIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SourceIdentity(
            collectorNamespace = _root_.ponygirls.wire.Ueba.string(wire),
            discoveryRootId = _root_.ponygirls.wire.Ueba.string(wire),
            format = SourceFormat_UEBACodec.instance.decode(ctx, wire).toTry.get,
            producerSessionId = _root_.ponygirls.wire.Ueba.string(wire),
            subagentId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // collectorNamespace: #str
      // discoveryRootId: #str
      // producerSessionId: #str
      // subagentId: #opt[#str]
      4
    }
  
    def baboonDomainVersion: String = SourceIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SourceIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SourceIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SourceIdentity]] = Lazy(SourceIdentity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SourceIdentity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SourceIdentity] = LazyInstance.value
  }
}