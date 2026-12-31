import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class IngestRequest(
    requestId: UUID,
    source: SourceIdentity,
    expectedRevision: Int,
    digest: String,
    completion: Completion,
    redacted: Boolean,
    metadata: Metadata,
    messages: List[Message],
    files: List[RawFile]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IngestRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = IngestRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IngestRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IngestRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IngestRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IngestRequest.baboonMinReaderVersions
  }
  
  object IngestRequest {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IngestRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IngestRequest] = IngestRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IngestRequest] = IngestRequest_UEBACodec.instance
  }
  
  object IngestRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[IngestRequest, BaboonJsonCodec[IngestRequest]] {
    def encode(ctx: BaboonCodecContext, value: IngestRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "source" -> SourceIdentity_JsonCodec.instance.encode(ctx, value.source),
        "expectedRevision" -> Json.fromInt(value.expectedRevision),
        "digest" -> Json.fromString(value.digest),
        "completion" -> Completion_JsonCodec.instance.encode(ctx, value.completion),
        "redacted" -> Json.fromBoolean(value.redacted),
        "metadata" -> Metadata_JsonCodec.instance.encode(ctx, value.metadata),
        "messages" -> Json.fromValues(value.messages.map(e => Message_JsonCodec.instance.encode(ctx, e))),
        "files" -> Json.fromValues(value.files.map(e => RawFile_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IngestRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => SourceIdentity_JsonCodec.circeDecoder(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
            completion <- getField(jsonObject, "completion").flatMap(v => Completion_JsonCodec.circeDecoder(v.hcursor))
            redacted <- getField(jsonObject, "redacted").flatMap(v => decodeBoolean(v.hcursor))
            metadata <- getField(jsonObject, "metadata").flatMap(v => Metadata_JsonCodec.circeDecoder(v.hcursor))
            messages <- getField(jsonObject, "messages").flatMap(v => decodeList(Message_JsonCodec.circeDecoder)(v.hcursor))
            files <- getField(jsonObject, "files").flatMap(v => decodeList(RawFile_JsonCodec.circeDecoder)(v.hcursor))
          } yield IngestRequest(requestId,source,expectedRevision,digest,completion,redacted,metadata,messages,files)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IngestRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IngestRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IngestRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IngestRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IngestRequest]] = Lazy(IngestRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IngestRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IngestRequest] = LazyInstance.value
  }
  
  
  object IngestRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[IngestRequest, BaboonBinCodec[IngestRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IngestRequest): Unit = {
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
            {
              // messages: #lst[chronicle.api/:#Message]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.messages.size)
              value.messages.foreach {
                i =>
                  Message_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // files: #lst[chronicle.api/:#RawFile]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.files.size)
              value.files.foreach {
                i =>
                  RawFile_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        SourceIdentity_UEBACodec.instance.encode(ctx, writer, value.source)
        writer.writeInt(value.expectedRevision)
        BaboonBinTools.writeString(writer, value.digest)
        Completion_UEBACodec.instance.encode(ctx, writer, value.completion)
        writer.writeBoolean(value.redacted)
        Metadata_UEBACodec.instance.encode(ctx, writer, value.metadata)
        writer.writeInt(value.messages.size)
        value.messages.foreach {
          i =>
            Message_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.files.size)
        value.files.foreach {
          i =>
            RawFile_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IngestRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IngestRequest(
            requestId = BaboonBinTools.readUid(wire),
            source = SourceIdentity_UEBACodec.instance.decode(ctx, wire).toTry.get,
            expectedRevision = wire.readInt(),
            digest = _root_.ponygirls.wire.Ueba.string(wire),
            completion = Completion_UEBACodec.instance.decode(ctx, wire).toTry.get,
            redacted = _root_.ponygirls.wire.Ueba.flag(wire),
            metadata = Metadata_UEBACodec.instance.decode(ctx, wire).toTry.get,
            messages = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Message_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            files = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RawFile_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // source: chronicle.api/:#SourceIdentity
      // digest: #str
      // metadata: chronicle.api/:#Metadata
      // messages: #lst[chronicle.api/:#Message]
      // files: #lst[chronicle.api/:#RawFile]
      5
    }
  
    def baboonDomainVersion: String = IngestRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IngestRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IngestRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IngestRequest]] = Lazy(IngestRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IngestRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IngestRequest] = LazyInstance.value
  }
}