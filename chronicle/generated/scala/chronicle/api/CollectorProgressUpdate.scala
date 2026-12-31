import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class CollectorProgressUpdate(
    collectorId: String,
    sequence: Long,
    runId: UUID,
    phase: CollectorPhase,
    startedAt: String,
    counters: CollectorCounters,
    totalUploadBytes: Long,
    uploadedBytes: Long,
    currentUploadTotalBytes: Option[Long],
    error: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CollectorProgressUpdate.baboonDomainVersion
    override def baboonDomainIdentifier: String = CollectorProgressUpdate.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CollectorProgressUpdate.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CollectorProgressUpdate.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CollectorProgressUpdate.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CollectorProgressUpdate.baboonMinReaderVersions
  }
  
  object CollectorProgressUpdate {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#CollectorProgressUpdate"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CollectorProgressUpdate] = CollectorProgressUpdate_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CollectorProgressUpdate] = CollectorProgressUpdate_UEBACodec.instance
  }
  
  object CollectorProgressUpdate_JsonCodec extends BaboonJsonCodec.BaseGenerated[CollectorProgressUpdate, BaboonJsonCodec[CollectorProgressUpdate]] {
    def encode(ctx: BaboonCodecContext, value: CollectorProgressUpdate): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "collectorId" -> Json.fromString(value.collectorId),
        "sequence" -> Json.fromString(value.sequence.toString),
        "runId" -> Json.fromString(value.runId.toString()),
        "phase" -> CollectorPhase_JsonCodec.instance.encode(ctx, value.phase),
        "startedAt" -> Json.fromString(value.startedAt),
        "counters" -> CollectorCounters_JsonCodec.instance.encode(ctx, value.counters),
        "totalUploadBytes" -> Json.fromString(value.totalUploadBytes.toString),
        "uploadedBytes" -> Json.fromString(value.uploadedBytes.toString),
        "currentUploadTotalBytes" -> value.currentUploadTotalBytes.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "error" -> value.error.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CollectorProgressUpdate] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            collectorId <- getField(jsonObject, "collectorId").flatMap(v => decodeString(v.hcursor))
            sequence <- getField(jsonObject, "sequence").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            runId <- getField(jsonObject, "runId").flatMap(v => decodeUUID(v.hcursor))
            phase <- getField(jsonObject, "phase").flatMap(v => CollectorPhase_JsonCodec.circeDecoder(v.hcursor))
            startedAt <- getField(jsonObject, "startedAt").flatMap(v => decodeString(v.hcursor))
            counters <- getField(jsonObject, "counters").flatMap(v => CollectorCounters_JsonCodec.circeDecoder(v.hcursor))
            totalUploadBytes <- getField(jsonObject, "totalUploadBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            uploadedBytes <- getField(jsonObject, "uploadedBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            currentUploadTotalBytes <- getField(jsonObject, "currentUploadTotalBytes").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            error <- getField(jsonObject, "error").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield CollectorProgressUpdate(collectorId,sequence,runId,phase,startedAt,counters,totalUploadBytes,uploadedBytes,currentUploadTotalBytes,error)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CollectorProgressUpdate: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CollectorProgressUpdate.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorProgressUpdate.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorProgressUpdate.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CollectorProgressUpdate]] = Lazy(CollectorProgressUpdate_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CollectorProgressUpdate]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CollectorProgressUpdate] = LazyInstance.value
  }
  
  
  object CollectorProgressUpdate_UEBACodec extends BaboonBinCodec.BaseGenerated[CollectorProgressUpdate, BaboonBinCodec[CollectorProgressUpdate]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CollectorProgressUpdate): Unit = {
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
              // sequence: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.sequence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // runId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.runId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // phase: chronicle.api/:#CollectorPhase
              val before = writeMemoryStream.size()
              CollectorPhase_UEBACodec.instance.encode(ctx, fakeWriter, value.phase)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // startedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.startedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // counters: chronicle.api/:#CollectorCounters
              val before = writeMemoryStream.size()
              CollectorCounters_UEBACodec.instance.encode(ctx, fakeWriter, value.counters)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 57, "Invalid UEBA field length: " + length)
            }
            {
              // totalUploadBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.totalUploadBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // uploadedBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.uploadedBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // currentUploadTotalBytes: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.currentUploadTotalBytes.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.currentUploadTotalBytes.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
        writer.writeLong(value.sequence)
        BaboonBinTools.writeUid(writer, value.runId)
        CollectorPhase_UEBACodec.instance.encode(ctx, writer, value.phase)
        BaboonBinTools.writeString(writer, value.startedAt)
        CollectorCounters_UEBACodec.instance.encode(ctx, writer, value.counters)
        writer.writeLong(value.totalUploadBytes)
        writer.writeLong(value.uploadedBytes)
        if (value.currentUploadTotalBytes.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.currentUploadTotalBytes.get)
        }
        if (value.error.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.error.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CollectorProgressUpdate] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CollectorProgressUpdate(
            collectorId = _root_.ponygirls.wire.Ueba.string(wire),
            sequence = wire.readLong(),
            runId = BaboonBinTools.readUid(wire),
            phase = CollectorPhase_UEBACodec.instance.decode(ctx, wire).toTry.get,
            startedAt = _root_.ponygirls.wire.Ueba.string(wire),
            counters = CollectorCounters_UEBACodec.instance.decode(ctx, wire).toTry.get,
            totalUploadBytes = wire.readLong(),
            uploadedBytes = wire.readLong(),
            currentUploadTotalBytes = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            error = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // collectorId: #str
      // startedAt: #str
      // currentUploadTotalBytes: #opt[#i64]
      // error: #opt[#str]
      4
    }
  
    def baboonDomainVersion: String = CollectorProgressUpdate.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorProgressUpdate.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorProgressUpdate.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CollectorProgressUpdate]] = Lazy(CollectorProgressUpdate_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CollectorProgressUpdate]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CollectorProgressUpdate] = LazyInstance.value
  }
}