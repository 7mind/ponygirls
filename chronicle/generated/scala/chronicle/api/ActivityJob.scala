import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ActivityJob(
    job: JobInfo,
    profile: String,
    classification: ActivityJobClass,
    leaseExpiresAt: Option[String],
    leaseActive: Boolean,
    retryable: Boolean,
    collectorId: String,
    session: SessionInfo,
    lastTimestamp: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityJob.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityJob.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityJob.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityJob.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityJob.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityJob.baboonMinReaderVersions
  }
  
  object ActivityJob {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityJob"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityJob] = ActivityJob_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityJob] = ActivityJob_UEBACodec.instance
  }
  
  object ActivityJob_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityJob, BaboonJsonCodec[ActivityJob]] {
    def encode(ctx: BaboonCodecContext, value: ActivityJob): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "job" -> JobInfo_JsonCodec.instance.encode(ctx, value.job),
        "profile" -> Json.fromString(value.profile),
        "classification" -> ActivityJobClass_JsonCodec.instance.encode(ctx, value.classification),
        "leaseExpiresAt" -> value.leaseExpiresAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "leaseActive" -> Json.fromBoolean(value.leaseActive),
        "retryable" -> Json.fromBoolean(value.retryable),
        "collectorId" -> Json.fromString(value.collectorId),
        "session" -> SessionInfo_JsonCodec.instance.encode(ctx, value.session),
        "lastTimestamp" -> value.lastTimestamp.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityJob] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            job <- getField(jsonObject, "job").flatMap(v => JobInfo_JsonCodec.circeDecoder(v.hcursor))
            profile <- getField(jsonObject, "profile").flatMap(v => decodeString(v.hcursor))
            classification <- getField(jsonObject, "classification").flatMap(v => ActivityJobClass_JsonCodec.circeDecoder(v.hcursor))
            leaseExpiresAt <- getField(jsonObject, "leaseExpiresAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            leaseActive <- getField(jsonObject, "leaseActive").flatMap(v => decodeBoolean(v.hcursor))
            retryable <- getField(jsonObject, "retryable").flatMap(v => decodeBoolean(v.hcursor))
            collectorId <- getField(jsonObject, "collectorId").flatMap(v => decodeString(v.hcursor))
            session <- getField(jsonObject, "session").flatMap(v => SessionInfo_JsonCodec.circeDecoder(v.hcursor))
            lastTimestamp <- getField(jsonObject, "lastTimestamp").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield ActivityJob(job,profile,classification,leaseExpiresAt,leaseActive,retryable,collectorId,session,lastTimestamp)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityJob: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityJob.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityJob.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityJob.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityJob]] = Lazy(ActivityJob_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityJob]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityJob] = LazyInstance.value
  }
  
  
  object ActivityJob_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityJob, BaboonBinCodec[ActivityJob]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityJob): Unit = {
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
              // job: chronicle.api/:#JobInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              JobInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.job)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // profile: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.profile)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // classification: chronicle.api/:#ActivityJobClass
              val before = writeMemoryStream.size()
              ActivityJobClass_UEBACodec.instance.encode(ctx, fakeWriter, value.classification)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // leaseExpiresAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.leaseExpiresAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.leaseExpiresAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // leaseActive: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.leaseActive)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // retryable: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.retryable)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // collectorId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.collectorId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // session: chronicle.api/:#SessionInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              SessionInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.session)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // lastTimestamp: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.lastTimestamp.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.lastTimestamp.get)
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
        JobInfo_UEBACodec.instance.encode(ctx, writer, value.job)
        BaboonBinTools.writeString(writer, value.profile)
        ActivityJobClass_UEBACodec.instance.encode(ctx, writer, value.classification)
        if (value.leaseExpiresAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.leaseExpiresAt.get)
        }
        writer.writeBoolean(value.leaseActive)
        writer.writeBoolean(value.retryable)
        BaboonBinTools.writeString(writer, value.collectorId)
        SessionInfo_UEBACodec.instance.encode(ctx, writer, value.session)
        if (value.lastTimestamp.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.lastTimestamp.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityJob] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityJob(
            job = JobInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            profile = _root_.ponygirls.wire.Ueba.string(wire),
            classification = ActivityJobClass_UEBACodec.instance.decode(ctx, wire).toTry.get,
            leaseExpiresAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            leaseActive = _root_.ponygirls.wire.Ueba.flag(wire),
            retryable = _root_.ponygirls.wire.Ueba.flag(wire),
            collectorId = _root_.ponygirls.wire.Ueba.string(wire),
            session = SessionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            lastTimestamp = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // job: chronicle.api/:#JobInfo
      // profile: #str
      // leaseExpiresAt: #opt[#str]
      // collectorId: #str
      // session: chronicle.api/:#SessionInfo
      // lastTimestamp: #opt[#str]
      6
    }
  
    def baboonDomainVersion: String = ActivityJob.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityJob.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityJob.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityJob]] = Lazy(ActivityJob_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityJob]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityJob] = LazyInstance.value
  }
}