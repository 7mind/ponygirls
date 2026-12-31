import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CurationAuditRecord(
    attemptId: UUID,
    scope: String,
    fence: CoordinatorFence,
    ordinal: Int,
    stage: CurationAuditStage,
    requestDigest: String,
    payload: Option[CurationAuditPayload],
    observedAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationAuditRecord.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationAuditRecord.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationAuditRecord.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationAuditRecord.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationAuditRecord.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationAuditRecord.baboonMinReaderVersions
  }
  
  object CurationAuditRecord {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationAuditRecord"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationAuditRecord] = CurationAuditRecord_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationAuditRecord] = CurationAuditRecord_UEBACodec.instance
  }
  
  object CurationAuditRecord_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationAuditRecord, BaboonJsonCodec[CurationAuditRecord]] {
    def encode(ctx: BaboonCodecContext, value: CurationAuditRecord): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "attemptId" -> Json.fromString(value.attemptId.toString()),
        "scope" -> Json.fromString(value.scope),
        "fence" -> CoordinatorFence_JsonCodec.instance.encode(ctx, value.fence),
        "ordinal" -> Json.fromInt(value.ordinal),
        "stage" -> CurationAuditStage_JsonCodec.instance.encode(ctx, value.stage),
        "requestDigest" -> Json.fromString(value.requestDigest),
        "payload" -> value.payload.map(v => CurationAuditPayload_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "observedAt" -> Json.fromString(value.observedAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationAuditRecord] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            attemptId <- getField(jsonObject, "attemptId").flatMap(v => decodeUUID(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            fence <- getField(jsonObject, "fence").flatMap(v => CoordinatorFence_JsonCodec.circeDecoder(v.hcursor))
            ordinal <- getField(jsonObject, "ordinal").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            stage <- getField(jsonObject, "stage").flatMap(v => CurationAuditStage_JsonCodec.circeDecoder(v.hcursor))
            requestDigest <- getField(jsonObject, "requestDigest").flatMap(v => decodeString(v.hcursor))
            payload <- getField(jsonObject, "payload").flatMap(v => decodeOption(CurationAuditPayload_JsonCodec.circeDecoder)(v.hcursor))
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeString(v.hcursor))
          } yield CurationAuditRecord(attemptId,scope,fence,ordinal,stage,requestDigest,payload,observedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationAuditRecord: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationAuditRecord.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationAuditRecord.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationAuditRecord.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationAuditRecord]] = Lazy(CurationAuditRecord_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationAuditRecord]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationAuditRecord] = LazyInstance.value
  }
  
  
  object CurationAuditRecord_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationAuditRecord, BaboonBinCodec[CurationAuditRecord]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationAuditRecord): Unit = {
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
              // attemptId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.attemptId)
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
              // fence: ontology.api/:#CoordinatorFence
              val before = writeMemoryStream.size()
              CoordinatorFence_UEBACodec.instance.encode(ctx, fakeWriter, value.fence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 25, "Invalid UEBA field length: " + length)
            }
            {
              // ordinal: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.ordinal)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // stage: ontology.api/:#CurationAuditStage
              val before = writeMemoryStream.size()
              CurationAuditStage_UEBACodec.instance.encode(ctx, fakeWriter, value.stage)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // requestDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.requestDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // payload: #opt[ontology.api/:#CurationAuditPayload]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.payload.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                CurationAuditPayload_UEBACodec.instance.encode(ctx, fakeWriter, value.payload.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // observedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.observedAt)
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
        BaboonBinTools.writeUid(writer, value.attemptId)
        BaboonBinTools.writeString(writer, value.scope)
        CoordinatorFence_UEBACodec.instance.encode(ctx, writer, value.fence)
        writer.writeInt(value.ordinal)
        CurationAuditStage_UEBACodec.instance.encode(ctx, writer, value.stage)
        BaboonBinTools.writeString(writer, value.requestDigest)
        if (value.payload.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          CurationAuditPayload_UEBACodec.instance.encode(ctx, writer, value.payload.get)
        }
        BaboonBinTools.writeString(writer, value.observedAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationAuditRecord] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationAuditRecord(
            attemptId = BaboonBinTools.readUid(wire),
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            fence = CoordinatorFence_UEBACodec.instance.decode(ctx, wire).toTry.get,
            ordinal = wire.readInt(),
            stage = CurationAuditStage_UEBACodec.instance.decode(ctx, wire).toTry.get,
            requestDigest = _root_.ponygirls.wire.Ueba.string(wire),
            payload = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(CurationAuditPayload_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            observedAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // requestDigest: #str
      // payload: #opt[ontology.api/:#CurationAuditPayload]
      // observedAt: #str
      4
    }
  
    def baboonDomainVersion: String = CurationAuditRecord.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationAuditRecord.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationAuditRecord.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationAuditRecord]] = Lazy(CurationAuditRecord_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationAuditRecord]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationAuditRecord] = LazyInstance.value
  }
}