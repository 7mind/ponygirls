import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ActivityJobsResult(
    observedAt: String,
    jobs: List[ActivityJob],
    total: Long,
    nextCursor: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityJobsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityJobsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityJobsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityJobsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityJobsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityJobsResult.baboonMinReaderVersions
  }
  
  object ActivityJobsResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityJobsResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityJobsResult] = ActivityJobsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityJobsResult] = ActivityJobsResult_UEBACodec.instance
  }
  
  object ActivityJobsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityJobsResult, BaboonJsonCodec[ActivityJobsResult]] {
    def encode(ctx: BaboonCodecContext, value: ActivityJobsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "observedAt" -> Json.fromString(value.observedAt),
        "jobs" -> Json.fromValues(value.jobs.map(e => ActivityJob_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromString(value.total.toString),
        "nextCursor" -> value.nextCursor.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityJobsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeString(v.hcursor))
            jobs <- getField(jsonObject, "jobs").flatMap(v => decodeList(ActivityJob_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            nextCursor <- getField(jsonObject, "nextCursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield ActivityJobsResult(observedAt,jobs,total,nextCursor)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityJobsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityJobsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityJobsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityJobsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityJobsResult]] = Lazy(ActivityJobsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityJobsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityJobsResult] = LazyInstance.value
  }
  
  
  object ActivityJobsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityJobsResult, BaboonBinCodec[ActivityJobsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityJobsResult): Unit = {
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
            {
              // jobs: #lst[chronicle.api/:#ActivityJob]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.jobs.size)
              value.jobs.foreach {
                i =>
                  ActivityJob_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // total: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // nextCursor: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nextCursor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.nextCursor.get)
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
        BaboonBinTools.writeString(writer, value.observedAt)
        writer.writeInt(value.jobs.size)
        value.jobs.foreach {
          i =>
            ActivityJob_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.total)
        if (value.nextCursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.nextCursor.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityJobsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityJobsResult(
            observedAt = _root_.ponygirls.wire.Ueba.string(wire),
            jobs = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ActivityJob_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readLong(),
            nextCursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // observedAt: #str
      // jobs: #lst[chronicle.api/:#ActivityJob]
      // nextCursor: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = ActivityJobsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityJobsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityJobsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityJobsResult]] = Lazy(ActivityJobsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityJobsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityJobsResult] = LazyInstance.value
  }
}