import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ActivityCollector(
    collectorId: String,
    status: Option[CollectorStatus],
    archiveHeads: Long,
    headsWithoutTargetJob: Long,
    current: JobCounts,
    historical: JobCounts
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityCollector.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityCollector.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityCollector.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityCollector.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityCollector.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityCollector.baboonMinReaderVersions
  }
  
  object ActivityCollector {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityCollector"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityCollector] = ActivityCollector_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityCollector] = ActivityCollector_UEBACodec.instance
  }
  
  object ActivityCollector_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityCollector, BaboonJsonCodec[ActivityCollector]] {
    def encode(ctx: BaboonCodecContext, value: ActivityCollector): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "collectorId" -> Json.fromString(value.collectorId),
        "status" -> value.status.map(v => CollectorStatus_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "archiveHeads" -> Json.fromString(value.archiveHeads.toString),
        "headsWithoutTargetJob" -> Json.fromString(value.headsWithoutTargetJob.toString),
        "current" -> JobCounts_JsonCodec.instance.encode(ctx, value.current),
        "historical" -> JobCounts_JsonCodec.instance.encode(ctx, value.historical)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityCollector] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            collectorId <- getField(jsonObject, "collectorId").flatMap(v => decodeString(v.hcursor))
            status <- getField(jsonObject, "status").flatMap(v => decodeOption(CollectorStatus_JsonCodec.circeDecoder)(v.hcursor))
            archiveHeads <- getField(jsonObject, "archiveHeads").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            headsWithoutTargetJob <- getField(jsonObject, "headsWithoutTargetJob").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            current <- getField(jsonObject, "current").flatMap(v => JobCounts_JsonCodec.circeDecoder(v.hcursor))
            historical <- getField(jsonObject, "historical").flatMap(v => JobCounts_JsonCodec.circeDecoder(v.hcursor))
          } yield ActivityCollector(collectorId,status,archiveHeads,headsWithoutTargetJob,current,historical)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityCollector: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityCollector.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityCollector.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityCollector.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityCollector]] = Lazy(ActivityCollector_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityCollector]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityCollector] = LazyInstance.value
  }
  
  
  object ActivityCollector_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityCollector, BaboonBinCodec[ActivityCollector]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityCollector): Unit = {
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
              // status: #opt[chronicle.api/:#CollectorStatus]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.status.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                CollectorStatus_UEBACodec.instance.encode(ctx, fakeWriter, value.status.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // archiveHeads: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.archiveHeads)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // headsWithoutTargetJob: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.headsWithoutTargetJob)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // current: chronicle.api/:#JobCounts
              val before = writeMemoryStream.size()
              JobCounts_UEBACodec.instance.encode(ctx, fakeWriter, value.current)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 65, "Invalid UEBA field length: " + length)
            }
            {
              // historical: chronicle.api/:#JobCounts
              val before = writeMemoryStream.size()
              JobCounts_UEBACodec.instance.encode(ctx, fakeWriter, value.historical)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 65, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.collectorId)
        if (value.status.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          CollectorStatus_UEBACodec.instance.encode(ctx, writer, value.status.get)
        }
        writer.writeLong(value.archiveHeads)
        writer.writeLong(value.headsWithoutTargetJob)
        JobCounts_UEBACodec.instance.encode(ctx, writer, value.current)
        JobCounts_UEBACodec.instance.encode(ctx, writer, value.historical)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityCollector] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityCollector(
            collectorId = _root_.ponygirls.wire.Ueba.string(wire),
            status = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(CollectorStatus_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            archiveHeads = wire.readLong(),
            headsWithoutTargetJob = wire.readLong(),
            current = JobCounts_UEBACodec.instance.decode(ctx, wire).toTry.get,
            historical = JobCounts_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // collectorId: #str
      // status: #opt[chronicle.api/:#CollectorStatus]
      2
    }
  
    def baboonDomainVersion: String = ActivityCollector.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityCollector.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityCollector.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityCollector]] = Lazy(ActivityCollector_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityCollector]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityCollector] = LazyInstance.value
  }
}