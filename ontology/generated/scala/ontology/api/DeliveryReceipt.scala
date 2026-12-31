import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class DeliveryReceipt(
    id: UUID,
    requestId: UUID,
    owner: Actor,
    scope: String,
    capsuleId: UUID,
    capsulePayloadDigest: String,
    workContext: String,
    reportedContext: ContextRecord,
    boundary: DeliveryBoundary,
    reportedAt: Option[String],
    reportedBoundaryPayload: Option[ReportedBoundaryDigest],
    receivedAt: String,
    ingress: RequestTrace,
    observedCut: CapsuleCut,
    cutComparison: DeliveryCutComparison
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = DeliveryReceipt.baboonDomainVersion
    override def baboonDomainIdentifier: String = DeliveryReceipt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = DeliveryReceipt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = DeliveryReceipt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = DeliveryReceipt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = DeliveryReceipt.baboonMinReaderVersions
  }
  
  object DeliveryReceipt {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#DeliveryReceipt"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[DeliveryReceipt] = DeliveryReceipt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[DeliveryReceipt] = DeliveryReceipt_UEBACodec.instance
  }
  
  object DeliveryReceipt_JsonCodec extends BaboonJsonCodec.BaseGenerated[DeliveryReceipt, BaboonJsonCodec[DeliveryReceipt]] {
    def encode(ctx: BaboonCodecContext, value: DeliveryReceipt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "owner" -> Actor_JsonCodec.instance.encode(ctx, value.owner),
        "scope" -> Json.fromString(value.scope),
        "capsuleId" -> Json.fromString(value.capsuleId.toString()),
        "capsulePayloadDigest" -> Json.fromString(value.capsulePayloadDigest),
        "workContext" -> Json.fromString(value.workContext),
        "reportedContext" -> ContextRecord_JsonCodec.instance.encode(ctx, value.reportedContext),
        "boundary" -> DeliveryBoundary_JsonCodec.instance.encode(ctx, value.boundary),
        "reportedAt" -> value.reportedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "reportedBoundaryPayload" -> value.reportedBoundaryPayload.map(v => ReportedBoundaryDigest_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "receivedAt" -> Json.fromString(value.receivedAt),
        "ingress" -> RequestTrace_JsonCodec.instance.encode(ctx, value.ingress),
        "observedCut" -> CapsuleCut_JsonCodec.instance.encode(ctx, value.observedCut),
        "cutComparison" -> DeliveryCutComparison_JsonCodec.instance.encode(ctx, value.cutComparison)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DeliveryReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            owner <- getField(jsonObject, "owner").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            capsuleId <- getField(jsonObject, "capsuleId").flatMap(v => decodeUUID(v.hcursor))
            capsulePayloadDigest <- getField(jsonObject, "capsulePayloadDigest").flatMap(v => decodeString(v.hcursor))
            workContext <- getField(jsonObject, "workContext").flatMap(v => decodeString(v.hcursor))
            reportedContext <- getField(jsonObject, "reportedContext").flatMap(v => ContextRecord_JsonCodec.circeDecoder(v.hcursor))
            boundary <- getField(jsonObject, "boundary").flatMap(v => DeliveryBoundary_JsonCodec.circeDecoder(v.hcursor))
            reportedAt <- getField(jsonObject, "reportedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            reportedBoundaryPayload <- getField(jsonObject, "reportedBoundaryPayload").flatMap(v => decodeOption(ReportedBoundaryDigest_JsonCodec.circeDecoder)(v.hcursor))
            receivedAt <- getField(jsonObject, "receivedAt").flatMap(v => decodeString(v.hcursor))
            ingress <- getField(jsonObject, "ingress").flatMap(v => RequestTrace_JsonCodec.circeDecoder(v.hcursor))
            observedCut <- getField(jsonObject, "observedCut").flatMap(v => CapsuleCut_JsonCodec.circeDecoder(v.hcursor))
            cutComparison <- getField(jsonObject, "cutComparison").flatMap(v => DeliveryCutComparison_JsonCodec.circeDecoder(v.hcursor))
          } yield DeliveryReceipt(id,requestId,owner,scope,capsuleId,capsulePayloadDigest,workContext,reportedContext,boundary,reportedAt,reportedBoundaryPayload,receivedAt,ingress,observedCut,cutComparison)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to DeliveryReceipt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = DeliveryReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DeliveryReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DeliveryReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DeliveryReceipt]] = Lazy(DeliveryReceipt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DeliveryReceipt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DeliveryReceipt] = LazyInstance.value
  }
  
  
  object DeliveryReceipt_UEBACodec extends BaboonBinCodec.BaseGenerated[DeliveryReceipt, BaboonBinCodec[DeliveryReceipt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DeliveryReceipt): Unit = {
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // owner: ontology.api/:#Actor
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Actor_UEBACodec.instance.encode(ctx, fakeWriter, value.owner)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
              // reportedContext: ontology.api/:#ContextRecord
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ContextRecord_UEBACodec.instance.encode(ctx, fakeWriter, value.reportedContext)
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
            {
              // receivedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.receivedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // ingress: ontology.api/:#RequestTrace
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RequestTrace_UEBACodec.instance.encode(ctx, fakeWriter, value.ingress)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // observedCut: ontology.api/:#CapsuleCut
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CapsuleCut_UEBACodec.instance.encode(ctx, fakeWriter, value.observedCut)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cutComparison: ontology.api/:#DeliveryCutComparison
              val before = writeMemoryStream.size()
              DeliveryCutComparison_UEBACodec.instance.encode(ctx, fakeWriter, value.cutComparison)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        Actor_UEBACodec.instance.encode(ctx, writer, value.owner)
        BaboonBinTools.writeString(writer, value.scope)
        BaboonBinTools.writeUid(writer, value.capsuleId)
        BaboonBinTools.writeString(writer, value.capsulePayloadDigest)
        BaboonBinTools.writeString(writer, value.workContext)
        ContextRecord_UEBACodec.instance.encode(ctx, writer, value.reportedContext)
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
        BaboonBinTools.writeString(writer, value.receivedAt)
        RequestTrace_UEBACodec.instance.encode(ctx, writer, value.ingress)
        CapsuleCut_UEBACodec.instance.encode(ctx, writer, value.observedCut)
        DeliveryCutComparison_UEBACodec.instance.encode(ctx, writer, value.cutComparison)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DeliveryReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          DeliveryReceipt(
            id = BaboonBinTools.readUid(wire),
            requestId = BaboonBinTools.readUid(wire),
            owner = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            capsuleId = BaboonBinTools.readUid(wire),
            capsulePayloadDigest = _root_.ponygirls.wire.Ueba.string(wire),
            workContext = _root_.ponygirls.wire.Ueba.string(wire),
            reportedContext = ContextRecord_UEBACodec.instance.decode(ctx, wire).toTry.get,
            boundary = DeliveryBoundary_UEBACodec.instance.decode(ctx, wire).toTry.get,
            reportedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            reportedBoundaryPayload = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ReportedBoundaryDigest_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            receivedAt = _root_.ponygirls.wire.Ueba.string(wire),
            ingress = RequestTrace_UEBACodec.instance.decode(ctx, wire).toTry.get,
            observedCut = CapsuleCut_UEBACodec.instance.decode(ctx, wire).toTry.get,
            cutComparison = DeliveryCutComparison_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // owner: ontology.api/:#Actor
      // scope: #str
      // capsulePayloadDigest: #str
      // workContext: #str
      // reportedContext: ontology.api/:#ContextRecord
      // reportedAt: #opt[#str]
      // reportedBoundaryPayload: #opt[ontology.api/:#ReportedBoundaryDigest]
      // receivedAt: #str
      // ingress: ontology.api/:#RequestTrace
      // observedCut: ontology.api/:#CapsuleCut
      10
    }
  
    def baboonDomainVersion: String = DeliveryReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DeliveryReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DeliveryReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DeliveryReceipt]] = Lazy(DeliveryReceipt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DeliveryReceipt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DeliveryReceipt] = LazyInstance.value
  }
}