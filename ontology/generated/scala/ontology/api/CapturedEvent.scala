import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CapturedEvent(
    id: UUID,
    scope: String,
    sourceNamespace: String,
    frontier: Long,
    context: ContextRecord,
    origin: EventOrigin,
    metadata: CaptureMetadata,
    text: String,
    observation: Observation,
    reviewResponse: Option[ReviewResponseLink],
    provenance: Provenance
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CapturedEvent.baboonDomainVersion
    override def baboonDomainIdentifier: String = CapturedEvent.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CapturedEvent.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CapturedEvent.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CapturedEvent.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CapturedEvent.baboonMinReaderVersions
  }
  
  object CapturedEvent {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CapturedEvent"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CapturedEvent] = CapturedEvent_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CapturedEvent] = CapturedEvent_UEBACodec.instance
  }
  
  object CapturedEvent_JsonCodec extends BaboonJsonCodec.BaseGenerated[CapturedEvent, BaboonJsonCodec[CapturedEvent]] {
    def encode(ctx: BaboonCodecContext, value: CapturedEvent): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "scope" -> Json.fromString(value.scope),
        "sourceNamespace" -> Json.fromString(value.sourceNamespace),
        "frontier" -> Json.fromString(value.frontier.toString),
        "context" -> ContextRecord_JsonCodec.instance.encode(ctx, value.context),
        "origin" -> EventOrigin_JsonCodec.instance.encode(ctx, value.origin),
        "metadata" -> CaptureMetadata_JsonCodec.instance.encode(ctx, value.metadata),
        "text" -> Json.fromString(value.text),
        "observation" -> Observation_JsonCodec.instance.encode(ctx, value.observation),
        "reviewResponse" -> value.reviewResponse.map(v => ReviewResponseLink_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "provenance" -> Provenance_JsonCodec.instance.encode(ctx, value.provenance)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapturedEvent] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            sourceNamespace <- getField(jsonObject, "sourceNamespace").flatMap(v => decodeString(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            context <- getField(jsonObject, "context").flatMap(v => ContextRecord_JsonCodec.circeDecoder(v.hcursor))
            origin <- getField(jsonObject, "origin").flatMap(v => EventOrigin_JsonCodec.circeDecoder(v.hcursor))
            metadata <- getField(jsonObject, "metadata").flatMap(v => CaptureMetadata_JsonCodec.circeDecoder(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            observation <- getField(jsonObject, "observation").flatMap(v => Observation_JsonCodec.circeDecoder(v.hcursor))
            reviewResponse <- getField(jsonObject, "reviewResponse").flatMap(v => decodeOption(ReviewResponseLink_JsonCodec.circeDecoder)(v.hcursor))
            provenance <- getField(jsonObject, "provenance").flatMap(v => Provenance_JsonCodec.circeDecoder(v.hcursor))
          } yield CapturedEvent(id,scope,sourceNamespace,frontier,context,origin,metadata,text,observation,reviewResponse,provenance)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CapturedEvent: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CapturedEvent.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapturedEvent.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapturedEvent.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapturedEvent]] = Lazy(CapturedEvent_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapturedEvent]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapturedEvent] = LazyInstance.value
  }
  
  
  object CapturedEvent_UEBACodec extends BaboonBinCodec.BaseGenerated[CapturedEvent, BaboonBinCodec[CapturedEvent]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapturedEvent): Unit = {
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
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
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
              // sourceNamespace: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sourceNamespace)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // frontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.frontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // context: ontology.api/:#ContextRecord
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ContextRecord_UEBACodec.instance.encode(ctx, fakeWriter, value.context)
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
            {
              // reviewResponse: #opt[ontology.api/:#ReviewResponseLink]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.reviewResponse.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ReviewResponseLink_UEBACodec.instance.encode(ctx, fakeWriter, value.reviewResponse.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // provenance: ontology.api/:#Provenance
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Provenance_UEBACodec.instance.encode(ctx, fakeWriter, value.provenance)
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
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeString(writer, value.scope)
        BaboonBinTools.writeString(writer, value.sourceNamespace)
        writer.writeLong(value.frontier)
        ContextRecord_UEBACodec.instance.encode(ctx, writer, value.context)
        EventOrigin_UEBACodec.instance.encode(ctx, writer, value.origin)
        CaptureMetadata_UEBACodec.instance.encode(ctx, writer, value.metadata)
        BaboonBinTools.writeString(writer, value.text)
        Observation_UEBACodec.instance.encode(ctx, writer, value.observation)
        if (value.reviewResponse.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ReviewResponseLink_UEBACodec.instance.encode(ctx, writer, value.reviewResponse.get)
        }
        Provenance_UEBACodec.instance.encode(ctx, writer, value.provenance)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapturedEvent] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CapturedEvent(
            id = BaboonBinTools.readUid(wire),
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            sourceNamespace = _root_.ponygirls.wire.Ueba.string(wire),
            frontier = wire.readLong(),
            context = ContextRecord_UEBACodec.instance.decode(ctx, wire).toTry.get,
            origin = EventOrigin_UEBACodec.instance.decode(ctx, wire).toTry.get,
            metadata = CaptureMetadata_UEBACodec.instance.decode(ctx, wire).toTry.get,
            text = _root_.ponygirls.wire.Ueba.string(wire),
            observation = Observation_UEBACodec.instance.decode(ctx, wire).toTry.get,
            reviewResponse = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ReviewResponseLink_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            provenance = Provenance_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // sourceNamespace: #str
      // context: ontology.api/:#ContextRecord
      // metadata: ontology.api/:#CaptureMetadata
      // text: #str
      // observation: ontology.api/:#Observation
      // reviewResponse: #opt[ontology.api/:#ReviewResponseLink]
      // provenance: ontology.api/:#Provenance
      8
    }
  
    def baboonDomainVersion: String = CapturedEvent.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapturedEvent.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapturedEvent.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapturedEvent]] = Lazy(CapturedEvent_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapturedEvent]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapturedEvent] = LazyInstance.value
  }
}