import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class UploadOpen(
    requestId: UUID,
    source: SourceIdentity,
    expectedRevision: Int,
    rawPath: String,
    base: Option[UploadBase],
    digest: String,
    rawBytes: Long,
    messageCount: Int,
    messageChain: String,
    completion: Completion,
    redacted: Boolean,
    metadata: Metadata
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = UploadOpen.baboonDomainVersion
    override def baboonDomainIdentifier: String = UploadOpen.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = UploadOpen.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = UploadOpen.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = UploadOpen.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = UploadOpen.baboonMinReaderVersions
  }
  
  object UploadOpen {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#UploadOpen"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[UploadOpen] = UploadOpen_JsonCodec.instance
    def codecUeba: BaboonBinCodec[UploadOpen] = UploadOpen_UEBACodec.instance
  }
  
  object UploadOpen_JsonCodec extends BaboonJsonCodec.BaseGenerated[UploadOpen, BaboonJsonCodec[UploadOpen]] {
    def encode(ctx: BaboonCodecContext, value: UploadOpen): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "source" -> SourceIdentity_JsonCodec.instance.encode(ctx, value.source),
        "expectedRevision" -> Json.fromInt(value.expectedRevision),
        "rawPath" -> Json.fromString(value.rawPath),
        "base" -> value.base.map(v => UploadBase_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "digest" -> Json.fromString(value.digest),
        "rawBytes" -> Json.fromString(value.rawBytes.toString),
        "messageCount" -> Json.fromInt(value.messageCount),
        "messageChain" -> Json.fromString(value.messageChain),
        "completion" -> Completion_JsonCodec.instance.encode(ctx, value.completion),
        "redacted" -> Json.fromBoolean(value.redacted),
        "metadata" -> Metadata_JsonCodec.instance.encode(ctx, value.metadata)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, UploadOpen] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => SourceIdentity_JsonCodec.circeDecoder(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            rawPath <- getField(jsonObject, "rawPath").flatMap(v => decodeString(v.hcursor))
            base <- getField(jsonObject, "base").flatMap(v => decodeOption(UploadBase_JsonCodec.circeDecoder)(v.hcursor))
            digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
            rawBytes <- getField(jsonObject, "rawBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            messageCount <- getField(jsonObject, "messageCount").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            messageChain <- getField(jsonObject, "messageChain").flatMap(v => decodeString(v.hcursor))
            completion <- getField(jsonObject, "completion").flatMap(v => Completion_JsonCodec.circeDecoder(v.hcursor))
            redacted <- getField(jsonObject, "redacted").flatMap(v => decodeBoolean(v.hcursor))
            metadata <- getField(jsonObject, "metadata").flatMap(v => Metadata_JsonCodec.circeDecoder(v.hcursor))
          } yield UploadOpen(requestId,source,expectedRevision,rawPath,base,digest,rawBytes,messageCount,messageChain,completion,redacted,metadata)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to UploadOpen: object expected"))
      }
    }
  
    def baboonDomainVersion: String = UploadOpen.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadOpen.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadOpen.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[UploadOpen]] = Lazy(UploadOpen_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[UploadOpen]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[UploadOpen] = LazyInstance.value
  }
  
  
  object UploadOpen_UEBACodec extends BaboonBinCodec.BaseGenerated[UploadOpen, BaboonBinCodec[UploadOpen]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: UploadOpen): Unit = {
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // source: chronicle.api/:#SourceIdentity
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              SourceIdentity_UEBACodec.instance.encode(ctx, fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expectedRevision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.expectedRevision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // rawPath: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.rawPath)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // base: #opt[chronicle.api/:#UploadBase]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.base.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                UploadBase_UEBACodec.instance.encode(ctx, fakeWriter, value.base.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // digest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.digest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rawBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.rawBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // messageCount: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.messageCount)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // messageChain: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.messageChain)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // completion: chronicle.api/:#Completion
              val before = writeMemoryStream.size()
              Completion_UEBACodec.instance.encode(ctx, fakeWriter, value.completion)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // redacted: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.redacted)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // metadata: chronicle.api/:#Metadata
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Metadata_UEBACodec.instance.encode(ctx, fakeWriter, value.metadata)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        SourceIdentity_UEBACodec.instance.encode(ctx, writer, value.source)
        writer.writeInt(value.expectedRevision)
        BaboonBinTools.writeString(writer, value.rawPath)
        if (value.base.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          UploadBase_UEBACodec.instance.encode(ctx, writer, value.base.get)
        }
        BaboonBinTools.writeString(writer, value.digest)
        writer.writeLong(value.rawBytes)
        writer.writeInt(value.messageCount)
        BaboonBinTools.writeString(writer, value.messageChain)
        Completion_UEBACodec.instance.encode(ctx, writer, value.completion)
        writer.writeBoolean(value.redacted)
        Metadata_UEBACodec.instance.encode(ctx, writer, value.metadata)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, UploadOpen] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          UploadOpen(
            requestId = BaboonBinTools.readUid(wire),
            source = SourceIdentity_UEBACodec.instance.decode(ctx, wire).toTry.get,
            expectedRevision = wire.readInt(),
            rawPath = _root_.ponygirls.wire.Ueba.string(wire),
            base = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(UploadBase_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            digest = _root_.ponygirls.wire.Ueba.string(wire),
            rawBytes = wire.readLong(),
            messageCount = wire.readInt(),
            messageChain = _root_.ponygirls.wire.Ueba.string(wire),
            completion = Completion_UEBACodec.instance.decode(ctx, wire).toTry.get,
            redacted = _root_.ponygirls.wire.Ueba.flag(wire),
            metadata = Metadata_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // source: chronicle.api/:#SourceIdentity
      // rawPath: #str
      // base: #opt[chronicle.api/:#UploadBase]
      // digest: #str
      // messageChain: #str
      // metadata: chronicle.api/:#Metadata
      6
    }
  
    def baboonDomainVersion: String = UploadOpen.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadOpen.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadOpen.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[UploadOpen]] = Lazy(UploadOpen_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[UploadOpen]] = cachedLazyInstance
    override def instance: BaboonBinCodec[UploadOpen] = LazyInstance.value
  }
}