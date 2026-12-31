import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.api {
  final case class RunInfo(
    id: UUID,
    repositoryId: String,
    riteId: String,
    trigger: RunTrigger,
    scheduledFor: String,
    createdAt: String,
    startedAt: Option[String],
    finishedAt: Option[String],
    state: RunState,
    failureCode: Option[String],
    baseRevision: Option[String],
    promptDigest: Option[String],
    branch: Option[String],
    proposalUrl: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RunInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = RunInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RunInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RunInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RunInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RunInfo.baboonMinReaderVersions
  }
  
  object RunInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#RunInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RunInfo] = RunInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RunInfo] = RunInfo_UEBACodec.instance
  }
  
  object RunInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[RunInfo, BaboonJsonCodec[RunInfo]] {
    def encode(ctx: BaboonCodecContext, value: RunInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "repositoryId" -> Json.fromString(value.repositoryId),
        "riteId" -> Json.fromString(value.riteId),
        "trigger" -> RunTrigger_JsonCodec.instance.encode(ctx, value.trigger),
        "scheduledFor" -> Json.fromString(value.scheduledFor),
        "createdAt" -> Json.fromString(value.createdAt),
        "startedAt" -> value.startedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "finishedAt" -> value.finishedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "state" -> RunState_JsonCodec.instance.encode(ctx, value.state),
        "failureCode" -> value.failureCode.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "baseRevision" -> value.baseRevision.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "promptDigest" -> value.promptDigest.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "branch" -> value.branch.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "proposalUrl" -> value.proposalUrl.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RunInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            repositoryId <- getField(jsonObject, "repositoryId").flatMap(v => decodeString(v.hcursor))
            riteId <- getField(jsonObject, "riteId").flatMap(v => decodeString(v.hcursor))
            trigger <- getField(jsonObject, "trigger").flatMap(v => RunTrigger_JsonCodec.circeDecoder(v.hcursor))
            scheduledFor <- getField(jsonObject, "scheduledFor").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            startedAt <- getField(jsonObject, "startedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            finishedAt <- getField(jsonObject, "finishedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => RunState_JsonCodec.circeDecoder(v.hcursor))
            failureCode <- getField(jsonObject, "failureCode").flatMap(v => decodeOption(decodeString)(v.hcursor))
            baseRevision <- getField(jsonObject, "baseRevision").flatMap(v => decodeOption(decodeString)(v.hcursor))
            promptDigest <- getField(jsonObject, "promptDigest").flatMap(v => decodeOption(decodeString)(v.hcursor))
            branch <- getField(jsonObject, "branch").flatMap(v => decodeOption(decodeString)(v.hcursor))
            proposalUrl <- getField(jsonObject, "proposalUrl").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield RunInfo(id,repositoryId,riteId,trigger,scheduledFor,createdAt,startedAt,finishedAt,state,failureCode,baseRevision,promptDigest,branch,proposalUrl)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RunInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RunInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RunInfo]] = Lazy(RunInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RunInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RunInfo] = LazyInstance.value
  }
  
  
  object RunInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[RunInfo, BaboonBinCodec[RunInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RunInfo): Unit = {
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
              // repositoryId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.repositoryId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // riteId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.riteId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // trigger: rites.api/:#RunTrigger
              val before = writeMemoryStream.size()
              RunTrigger_UEBACodec.instance.encode(ctx, fakeWriter, value.trigger)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // scheduledFor: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scheduledFor)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // createdAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // startedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.startedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.startedAt.get)
              }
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
            {
              // state: rites.api/:#RunState
              val before = writeMemoryStream.size()
              RunState_UEBACodec.instance.encode(ctx, fakeWriter, value.state)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // failureCode: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.failureCode.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.failureCode.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // baseRevision: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.baseRevision.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.baseRevision.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // promptDigest: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.promptDigest.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.promptDigest.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // branch: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.branch.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.branch.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // proposalUrl: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.proposalUrl.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.proposalUrl.get)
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
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeString(writer, value.repositoryId)
        BaboonBinTools.writeString(writer, value.riteId)
        RunTrigger_UEBACodec.instance.encode(ctx, writer, value.trigger)
        BaboonBinTools.writeString(writer, value.scheduledFor)
        BaboonBinTools.writeString(writer, value.createdAt)
        if (value.startedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.startedAt.get)
        }
        if (value.finishedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.finishedAt.get)
        }
        RunState_UEBACodec.instance.encode(ctx, writer, value.state)
        if (value.failureCode.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.failureCode.get)
        }
        if (value.baseRevision.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.baseRevision.get)
        }
        if (value.promptDigest.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.promptDigest.get)
        }
        if (value.branch.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.branch.get)
        }
        if (value.proposalUrl.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.proposalUrl.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RunInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RunInfo(
            id = BaboonBinTools.readUid(wire),
            repositoryId = _root_.ponygirls.wire.Ueba.string(wire),
            riteId = _root_.ponygirls.wire.Ueba.string(wire),
            trigger = RunTrigger_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scheduledFor = _root_.ponygirls.wire.Ueba.string(wire),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            startedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            finishedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            state = RunState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            failureCode = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            baseRevision = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            promptDigest = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            branch = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            proposalUrl = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // repositoryId: #str
      // riteId: #str
      // scheduledFor: #str
      // createdAt: #str
      // startedAt: #opt[#str]
      // finishedAt: #opt[#str]
      // failureCode: #opt[#str]
      // baseRevision: #opt[#str]
      // promptDigest: #opt[#str]
      // branch: #opt[#str]
      // proposalUrl: #opt[#str]
      11
    }
  
    def baboonDomainVersion: String = RunInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RunInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RunInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RunInfo]] = Lazy(RunInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RunInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RunInfo] = LazyInstance.value
  }
}