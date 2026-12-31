import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class IngestRequest(
    scope: String,
    requestId: UUID,
    eventId: UUID,
    occurrenceContext: Option[ContextRecordInput],
    contributionContext: Option[ContextRecordInput],
    origin: EventOrigin,
    metadata: CaptureMetadata,
    text: String,
    observation: Observation
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IngestRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = IngestRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IngestRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IngestRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IngestRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IngestRequest.baboonMinReaderVersions
  }
  
  object IngestRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#IngestRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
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
        "scope" -> Json.fromString(value.scope),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "eventId" -> Json.fromString(value.eventId.toString()),
        "occurrenceContext" -> value.occurrenceContext.map(v => ContextRecordInput_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "contributionContext" -> value.contributionContext.map(v => ContextRecordInput_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "origin" -> EventOrigin_JsonCodec.instance.encode(ctx, value.origin),
        "metadata" -> CaptureMetadata_JsonCodec.instance.encode(ctx, value.metadata),
        "text" -> Json.fromString(value.text),
        "observation" -> Observation_JsonCodec.instance.encode(ctx, value.observation)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IngestRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            eventId <- getField(jsonObject, "eventId").flatMap(v => decodeUUID(v.hcursor))
            occurrenceContext <- getField(jsonObject, "occurrenceContext").flatMap(v => decodeOption(ContextRecordInput_JsonCodec.circeDecoder)(v.hcursor))
            contributionContext <- getField(jsonObject, "contributionContext").flatMap(v => decodeOption(ContextRecordInput_JsonCodec.circeDecoder)(v.hcursor))
            origin <- getField(jsonObject, "origin").flatMap(v => EventOrigin_JsonCodec.circeDecoder(v.hcursor))
            metadata <- getField(jsonObject, "metadata").flatMap(v => CaptureMetadata_JsonCodec.circeDecoder(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            observation <- getField(jsonObject, "observation").flatMap(v => Observation_JsonCodec.circeDecoder(v.hcursor))
          } yield IngestRequest(scope,requestId,eventId,occurrenceContext,contributionContext,origin,metadata,text,observation)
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
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // eventId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.eventId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // occurrenceContext: #opt[ontology.api/:#ContextRecordInput]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.occurrenceContext.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, fakeWriter, value.occurrenceContext.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // contributionContext: #opt[ontology.api/:#ContextRecordInput]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.contributionContext.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, fakeWriter, value.contributionContext.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // origin: ontology.api/:#EventOrigin
              val before = writeMemoryStream.size()
              EventOrigin_UEBACodec.instance.encode(ctx, fakeWriter, value.origin)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // metadata: ontology.api/:#CaptureMetadata
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CaptureMetadata_UEBACodec.instance.encode(ctx, fakeWriter, value.metadata)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // text: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.text)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // observation: ontology.api/:#Observation
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Observation_UEBACodec.instance.encode(ctx, fakeWriter, value.observation)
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
        BaboonBinTools.writeString(writer, value.scope)
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeUid(writer, value.eventId)
        if (value.occurrenceContext.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ContextRecordInput_UEBACodec.instance.encode(ctx, writer, value.occurrenceContext.get)
        }
        if (value.contributionContext.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ContextRecordInput_UEBACodec.instance.encode(ctx, writer, value.contributionContext.get)
        }
        EventOrigin_UEBACodec.instance.encode(ctx, writer, value.origin)
        CaptureMetadata_UEBACodec.instance.encode(ctx, writer, value.metadata)
        BaboonBinTools.writeString(writer, value.text)
        Observation_UEBACodec.instance.encode(ctx, writer, value.observation)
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
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire),
            eventId = BaboonBinTools.readUid(wire),
            occurrenceContext = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContextRecordInput_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            contributionContext = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContextRecordInput_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            origin = EventOrigin_UEBACodec.instance.decode(ctx, wire).toTry.get,
            metadata = CaptureMetadata_UEBACodec.instance.decode(ctx, wire).toTry.get,
            text = _root_.ponygirls.wire.Ueba.string(wire),
            observation = Observation_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // occurrenceContext: #opt[ontology.api/:#ContextRecordInput]
      // contributionContext: #opt[ontology.api/:#ContextRecordInput]
      // metadata: ontology.api/:#CaptureMetadata
      // text: #str
      // observation: ontology.api/:#Observation
      6
    }
  
    def baboonDomainVersion: String = IngestRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IngestRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IngestRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IngestRequest]] = Lazy(IngestRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IngestRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IngestRequest] = LazyInstance.value
  }
}