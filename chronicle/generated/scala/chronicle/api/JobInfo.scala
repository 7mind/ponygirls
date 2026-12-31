import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class JobInfo(
    id: UUID,
    sessionId: UUID,
    revision: Int,
    state: JobState,
    attempts: Int,
    error: Option[String],
    completedWindows: Int,
    totalWindows: Option[Int],
    failureStage: Option[IndexingFailureStage]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = JobInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = JobInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = JobInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = JobInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = JobInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = JobInfo.baboonMinReaderVersions
  }
  
  object JobInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#JobInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[JobInfo] = JobInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[JobInfo] = JobInfo_UEBACodec.instance
  }
  
  object JobInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[JobInfo, BaboonJsonCodec[JobInfo]] {
    def encode(ctx: BaboonCodecContext, value: JobInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "sessionId" -> Json.fromString(value.sessionId.toString()),
        "revision" -> Json.fromInt(value.revision),
        "state" -> JobState_JsonCodec.instance.encode(ctx, value.state),
        "attempts" -> Json.fromInt(value.attempts),
        "error" -> value.error.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "completedWindows" -> Json.fromInt(value.completedWindows),
        "totalWindows" -> value.totalWindows.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "failureStage" -> value.failureStage.map(v => IndexingFailureStage_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, JobInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => JobState_JsonCodec.circeDecoder(v.hcursor))
            attempts <- getField(jsonObject, "attempts").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            error <- getField(jsonObject, "error").flatMap(v => decodeOption(decodeString)(v.hcursor))
            completedWindows <- getField(jsonObject, "completedWindows").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            totalWindows <- getField(jsonObject, "totalWindows").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            failureStage <- getField(jsonObject, "failureStage").flatMap(v => decodeOption(IndexingFailureStage_JsonCodec.circeDecoder)(v.hcursor))
          } yield JobInfo(id,sessionId,revision,state,attempts,error,completedWindows,totalWindows,failureStage)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to JobInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = JobInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JobInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JobInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[JobInfo]] = Lazy(JobInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[JobInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[JobInfo] = LazyInstance.value
  }
  
  
  object JobInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[JobInfo, BaboonBinCodec[JobInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: JobInfo): Unit = {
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
              // sessionId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.sessionId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // state: chronicle.api/:#JobState
              val before = writeMemoryStream.size()
              JobState_UEBACodec.instance.encode(ctx, fakeWriter, value.state)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // attempts: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.attempts)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // error: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.error.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.error.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // completedWindows: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.completedWindows)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // totalWindows: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.totalWindows.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.totalWindows.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // failureStage: #opt[chronicle.api/:#IndexingFailureStage]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.failureStage.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                IndexingFailureStage_UEBACodec.instance.encode(ctx, fakeWriter, value.failureStage.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.sessionId)
        writer.writeInt(value.revision)
        JobState_UEBACodec.instance.encode(ctx, writer, value.state)
        writer.writeInt(value.attempts)
        if (value.error.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.error.get)
        }
        writer.writeInt(value.completedWindows)
        if (value.totalWindows.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.totalWindows.get)
        }
        if (value.failureStage.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          IndexingFailureStage_UEBACodec.instance.encode(ctx, writer, value.failureStage.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, JobInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          JobInfo(
            id = BaboonBinTools.readUid(wire),
            sessionId = BaboonBinTools.readUid(wire),
            revision = wire.readInt(),
            state = JobState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            attempts = wire.readInt(),
            error = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            completedWindows = wire.readInt(),
            totalWindows = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            failureStage = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(IndexingFailureStage_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // error: #opt[#str]
      // totalWindows: #opt[#i32]
      // failureStage: #opt[chronicle.api/:#IndexingFailureStage]
      3
    }
  
    def baboonDomainVersion: String = JobInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JobInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JobInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[JobInfo]] = Lazy(JobInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[JobInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[JobInfo] = LazyInstance.value
  }
}