import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ActivityResult(
    observedAt: String,
    user: UserInfo,
    archiveHeads: Long,
    headsWithoutTargetJob: Long,
    current: JobCounts,
    historical: JobCounts,
    collectors: List[ActivityCollector],
    totalCollectors: Long,
    allCollectors: Long,
    nextCursor: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityResult.baboonMinReaderVersions
  }
  
  object ActivityResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityResult] = ActivityResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityResult] = ActivityResult_UEBACodec.instance
  }
  
  object ActivityResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityResult, BaboonJsonCodec[ActivityResult]] {
    def encode(ctx: BaboonCodecContext, value: ActivityResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "observedAt" -> Json.fromString(value.observedAt),
        "user" -> UserInfo_JsonCodec.instance.encode(ctx, value.user),
        "archiveHeads" -> Json.fromString(value.archiveHeads.toString),
        "headsWithoutTargetJob" -> Json.fromString(value.headsWithoutTargetJob.toString),
        "current" -> JobCounts_JsonCodec.instance.encode(ctx, value.current),
        "historical" -> JobCounts_JsonCodec.instance.encode(ctx, value.historical),
        "collectors" -> Json.fromValues(value.collectors.map(e => ActivityCollector_JsonCodec.instance.encode(ctx, e))),
        "totalCollectors" -> Json.fromString(value.totalCollectors.toString),
        "allCollectors" -> Json.fromString(value.allCollectors.toString),
        "nextCursor" -> value.nextCursor.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeString(v.hcursor))
            user <- getField(jsonObject, "user").flatMap(v => UserInfo_JsonCodec.circeDecoder(v.hcursor))
            archiveHeads <- getField(jsonObject, "archiveHeads").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            headsWithoutTargetJob <- getField(jsonObject, "headsWithoutTargetJob").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            current <- getField(jsonObject, "current").flatMap(v => JobCounts_JsonCodec.circeDecoder(v.hcursor))
            historical <- getField(jsonObject, "historical").flatMap(v => JobCounts_JsonCodec.circeDecoder(v.hcursor))
            collectors <- getField(jsonObject, "collectors").flatMap(v => decodeList(ActivityCollector_JsonCodec.circeDecoder)(v.hcursor))
            totalCollectors <- getField(jsonObject, "totalCollectors").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            allCollectors <- getField(jsonObject, "allCollectors").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            nextCursor <- getField(jsonObject, "nextCursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield ActivityResult(observedAt,user,archiveHeads,headsWithoutTargetJob,current,historical,collectors,totalCollectors,allCollectors,nextCursor)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityResult]] = Lazy(ActivityResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityResult] = LazyInstance.value
  }
  
  
  object ActivityResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityResult, BaboonBinCodec[ActivityResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityResult): Unit = {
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
              // user: chronicle.api/:#UserInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              UserInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.user)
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
            {
              // collectors: #lst[chronicle.api/:#ActivityCollector]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.collectors.size)
              value.collectors.foreach {
                i =>
                  ActivityCollector_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // totalCollectors: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.totalCollectors)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // allCollectors: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.allCollectors)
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
        UserInfo_UEBACodec.instance.encode(ctx, writer, value.user)
        writer.writeLong(value.archiveHeads)
        writer.writeLong(value.headsWithoutTargetJob)
        JobCounts_UEBACodec.instance.encode(ctx, writer, value.current)
        JobCounts_UEBACodec.instance.encode(ctx, writer, value.historical)
        writer.writeInt(value.collectors.size)
        value.collectors.foreach {
          i =>
            ActivityCollector_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.totalCollectors)
        writer.writeLong(value.allCollectors)
        if (value.nextCursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.nextCursor.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityResult(
            observedAt = _root_.ponygirls.wire.Ueba.string(wire),
            user = UserInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            archiveHeads = wire.readLong(),
            headsWithoutTargetJob = wire.readLong(),
            current = JobCounts_UEBACodec.instance.decode(ctx, wire).toTry.get,
            historical = JobCounts_UEBACodec.instance.decode(ctx, wire).toTry.get,
            collectors = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ActivityCollector_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            totalCollectors = wire.readLong(),
            allCollectors = wire.readLong(),
            nextCursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // observedAt: #str
      // user: chronicle.api/:#UserInfo
      // collectors: #lst[chronicle.api/:#ActivityCollector]
      // nextCursor: #opt[#str]
      4
    }
  
    def baboonDomainVersion: String = ActivityResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityResult]] = Lazy(ActivityResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityResult] = LazyInstance.value
  }
}