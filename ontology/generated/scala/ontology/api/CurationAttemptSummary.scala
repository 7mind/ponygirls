import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CurationAttemptSummary(
    attemptId: UUID,
    baseGeneration: Long,
    frontier: Long,
    previousCoveredFrontier: Long,
    state: CurationAttemptState,
    inputDigest: Option[String],
    lastOrdinal: Option[Int],
    lastStage: Option[CurationAuditStage],
    terminalCode: Option[String],
    auditUncertain: Boolean,
    claimedAt: String,
    deadlineAt: String,
    finishedAt: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationAttemptSummary.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationAttemptSummary.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationAttemptSummary.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationAttemptSummary.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationAttemptSummary.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationAttemptSummary.baboonMinReaderVersions
  }
  
  object CurationAttemptSummary {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationAttemptSummary"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationAttemptSummary] = CurationAttemptSummary_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationAttemptSummary] = CurationAttemptSummary_UEBACodec.instance
  }
  
  object CurationAttemptSummary_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationAttemptSummary, BaboonJsonCodec[CurationAttemptSummary]] {
    def encode(ctx: BaboonCodecContext, value: CurationAttemptSummary): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "attemptId" -> Json.fromString(value.attemptId.toString()),
        "baseGeneration" -> Json.fromString(value.baseGeneration.toString),
        "frontier" -> Json.fromString(value.frontier.toString),
        "previousCoveredFrontier" -> Json.fromString(value.previousCoveredFrontier.toString),
        "state" -> CurationAttemptState_JsonCodec.instance.encode(ctx, value.state),
        "inputDigest" -> value.inputDigest.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "lastOrdinal" -> value.lastOrdinal.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "lastStage" -> value.lastStage.map(v => CurationAuditStage_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "terminalCode" -> value.terminalCode.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "auditUncertain" -> Json.fromBoolean(value.auditUncertain),
        "claimedAt" -> Json.fromString(value.claimedAt),
        "deadlineAt" -> Json.fromString(value.deadlineAt),
        "finishedAt" -> value.finishedAt.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationAttemptSummary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            attemptId <- getField(jsonObject, "attemptId").flatMap(v => decodeUUID(v.hcursor))
            baseGeneration <- getField(jsonObject, "baseGeneration").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            previousCoveredFrontier <- getField(jsonObject, "previousCoveredFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => CurationAttemptState_JsonCodec.circeDecoder(v.hcursor))
            inputDigest <- getField(jsonObject, "inputDigest").flatMap(v => decodeOption(decodeString)(v.hcursor))
            lastOrdinal <- getField(jsonObject, "lastOrdinal").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            lastStage <- getField(jsonObject, "lastStage").flatMap(v => decodeOption(CurationAuditStage_JsonCodec.circeDecoder)(v.hcursor))
            terminalCode <- getField(jsonObject, "terminalCode").flatMap(v => decodeOption(decodeString)(v.hcursor))
            auditUncertain <- getField(jsonObject, "auditUncertain").flatMap(v => decodeBoolean(v.hcursor))
            claimedAt <- getField(jsonObject, "claimedAt").flatMap(v => decodeString(v.hcursor))
            deadlineAt <- getField(jsonObject, "deadlineAt").flatMap(v => decodeString(v.hcursor))
            finishedAt <- getField(jsonObject, "finishedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield CurationAttemptSummary(attemptId,baseGeneration,frontier,previousCoveredFrontier,state,inputDigest,lastOrdinal,lastStage,terminalCode,auditUncertain,claimedAt,deadlineAt,finishedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationAttemptSummary: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationAttemptSummary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationAttemptSummary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationAttemptSummary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationAttemptSummary]] = Lazy(CurationAttemptSummary_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationAttemptSummary]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationAttemptSummary] = LazyInstance.value
  }
  
  
  object CurationAttemptSummary_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationAttemptSummary, BaboonBinCodec[CurationAttemptSummary]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationAttemptSummary): Unit = {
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
              // baseGeneration: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.baseGeneration)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
              // previousCoveredFrontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.previousCoveredFrontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // state: ontology.api/:#CurationAttemptState
              val before = writeMemoryStream.size()
              CurationAttemptState_UEBACodec.instance.encode(ctx, fakeWriter, value.state)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // inputDigest: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.inputDigest.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.inputDigest.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // lastOrdinal: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.lastOrdinal.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.lastOrdinal.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // lastStage: #opt[ontology.api/:#CurationAuditStage]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.lastStage.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                CurationAuditStage_UEBACodec.instance.encode(ctx, fakeWriter, value.lastStage.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // terminalCode: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.terminalCode.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.terminalCode.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // auditUncertain: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.auditUncertain)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // claimedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.claimedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // deadlineAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.deadlineAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // finishedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.finishedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.finishedAt.get)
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
        BaboonBinTools.writeUid(writer, value.attemptId)
        writer.writeLong(value.baseGeneration)
        writer.writeLong(value.frontier)
        writer.writeLong(value.previousCoveredFrontier)
        CurationAttemptState_UEBACodec.instance.encode(ctx, writer, value.state)
        if (value.inputDigest.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.inputDigest.get)
        }
        if (value.lastOrdinal.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.lastOrdinal.get)
        }
        if (value.lastStage.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          CurationAuditStage_UEBACodec.instance.encode(ctx, writer, value.lastStage.get)
        }
        if (value.terminalCode.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.terminalCode.get)
        }
        writer.writeBoolean(value.auditUncertain)
        BaboonBinTools.writeString(writer, value.claimedAt)
        BaboonBinTools.writeString(writer, value.deadlineAt)
        if (value.finishedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.finishedAt.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationAttemptSummary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationAttemptSummary(
            attemptId = BaboonBinTools.readUid(wire),
            baseGeneration = wire.readLong(),
            frontier = wire.readLong(),
            previousCoveredFrontier = wire.readLong(),
            state = CurationAttemptState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            inputDigest = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            lastOrdinal = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            lastStage = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(CurationAuditStage_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            terminalCode = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            auditUncertain = _root_.ponygirls.wire.Ueba.flag(wire),
            claimedAt = _root_.ponygirls.wire.Ueba.string(wire),
            deadlineAt = _root_.ponygirls.wire.Ueba.string(wire),
            finishedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // inputDigest: #opt[#str]
      // lastOrdinal: #opt[#i32]
      // lastStage: #opt[ontology.api/:#CurationAuditStage]
      // terminalCode: #opt[#str]
      // claimedAt: #str
      // deadlineAt: #str
      // finishedAt: #opt[#str]
      7
    }
  
    def baboonDomainVersion: String = CurationAttemptSummary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationAttemptSummary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationAttemptSummary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationAttemptSummary]] = Lazy(CurationAttemptSummary_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationAttemptSummary]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationAttemptSummary] = LazyInstance.value
  }
}