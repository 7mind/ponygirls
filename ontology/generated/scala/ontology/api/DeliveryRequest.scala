import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class DeliveryRequest(
    scope: String,
    requestId: UUID,
    capsuleId: UUID,
    capsulePayloadDigest: String,
    workContext: String,
    reportedContext: Option[ContextRecordInput],
    boundary: DeliveryBoundary,
    reportedAt: Option[String],
    reportedBoundaryPayload: Option[ReportedBoundaryDigest]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = DeliveryRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = DeliveryRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = DeliveryRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = DeliveryRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = DeliveryRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = DeliveryRequest.baboonMinReaderVersions
  }
  
  object DeliveryRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#DeliveryRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[DeliveryRequest] = DeliveryRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[DeliveryRequest] = DeliveryRequest_UEBACodec.instance
  }
  
  object DeliveryRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[DeliveryRequest, BaboonJsonCodec[DeliveryRequest]] {
    def encode(ctx: BaboonCodecContext, value: DeliveryRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "capsuleId" -> Json.fromString(value.capsuleId.toString()),
        "capsulePayloadDigest" -> Json.fromString(value.capsulePayloadDigest),
        "workContext" -> Json.fromString(value.workContext),
        "reportedContext" -> value.reportedContext.map(v => ContextRecordInput_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "boundary" -> DeliveryBoundary_JsonCodec.instance.encode(ctx, value.boundary),
        "reportedAt" -> value.reportedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "reportedBoundaryPayload" -> value.reportedBoundaryPayload.map(v => ReportedBoundaryDigest_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DeliveryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            capsuleId <- getField(jsonObject, "capsuleId").flatMap(v => decodeUUID(v.hcursor))
            capsulePayloadDigest <- getField(jsonObject, "capsulePayloadDigest").flatMap(v => decodeString(v.hcursor))
            workContext <- getField(jsonObject, "workContext").flatMap(v => decodeString(v.hcursor))
            reportedContext <- getField(jsonObject, "reportedContext").flatMap(v => decodeOption(ContextRecordInput_JsonCodec.circeDecoder)(v.hcursor))
            boundary <- getField(jsonObject, "boundary").flatMap(v => DeliveryBoundary_JsonCodec.circeDecoder(v.hcursor))
            reportedAt <- getField(jsonObject, "reportedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            reportedBoundaryPayload <- getField(jsonObject, "reportedBoundaryPayload").flatMap(v => decodeOption(ReportedBoundaryDigest_JsonCodec.circeDecoder)(v.hcursor))
          } yield DeliveryRequest(scope,requestId,capsuleId,capsulePayloadDigest,workContext,reportedContext,boundary,reportedAt,reportedBoundaryPayload)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to DeliveryRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = DeliveryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DeliveryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DeliveryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DeliveryRequest]] = Lazy(DeliveryRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DeliveryRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DeliveryRequest] = LazyInstance.value
  }
  
  
  object DeliveryRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[DeliveryRequest, BaboonBinCodec[DeliveryRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DeliveryRequest): Unit = {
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
              // capsuleId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.capsuleId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // capsulePayloadDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.capsulePayloadDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // workContext: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.workContext)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // reportedContext: #opt[ontology.api/:#ContextRecordInput]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.reportedContext.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, fakeWriter, value.reportedContext.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // boundary: ontology.api/:#DeliveryBoundary
              val before = writeMemoryStream.size()
              DeliveryBoundary_UEBACodec.instance.encode(ctx, fakeWriter, value.boundary)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // reportedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.reportedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.reportedAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // reportedBoundaryPayload: #opt[ontology.api/:#ReportedBoundaryDigest]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.reportedBoundaryPayload.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ReportedBoundaryDigest_UEBACodec.instance.encode(ctx, fakeWriter, value.reportedBoundaryPayload.get)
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
        BaboonBinTools.writeString(writer, value.scope)
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeUid(writer, value.capsuleId)
        BaboonBinTools.writeString(writer, value.capsulePayloadDigest)
        BaboonBinTools.writeString(writer, value.workContext)
        if (value.reportedContext.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ContextRecordInput_UEBACodec.instance.encode(ctx, writer, value.reportedContext.get)
        }
        DeliveryBoundary_UEBACodec.instance.encode(ctx, writer, value.boundary)
        if (value.reportedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.reportedAt.get)
        }
        if (value.reportedBoundaryPayload.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ReportedBoundaryDigest_UEBACodec.instance.encode(ctx, writer, value.reportedBoundaryPayload.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DeliveryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          DeliveryRequest(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire),
            capsuleId = BaboonBinTools.readUid(wire),
            capsulePayloadDigest = _root_.ponygirls.wire.Ueba.string(wire),
            workContext = _root_.ponygirls.wire.Ueba.string(wire),
            reportedContext = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContextRecordInput_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            boundary = DeliveryBoundary_UEBACodec.instance.decode(ctx, wire).toTry.get,
            reportedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            reportedBoundaryPayload = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ReportedBoundaryDigest_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // capsulePayloadDigest: #str
      // workContext: #str
      // reportedContext: #opt[ontology.api/:#ContextRecordInput]
      // reportedAt: #opt[#str]
      // reportedBoundaryPayload: #opt[ontology.api/:#ReportedBoundaryDigest]
      6
    }
  
    def baboonDomainVersion: String = DeliveryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DeliveryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DeliveryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DeliveryRequest]] = Lazy(DeliveryRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DeliveryRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DeliveryRequest] = LazyInstance.value
  }
}