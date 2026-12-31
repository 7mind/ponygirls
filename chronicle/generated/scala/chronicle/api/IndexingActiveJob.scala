import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class IndexingActiveJob(
    jobId: UUID,
    project: String,
    completedWindows: Int,
    totalWindows: Option[Int],
    bulk: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingActiveJob.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingActiveJob.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingActiveJob.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingActiveJob.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingActiveJob.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingActiveJob.baboonMinReaderVersions
  }
  
  object IndexingActiveJob {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingActiveJob"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingActiveJob] = IndexingActiveJob_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingActiveJob] = IndexingActiveJob_UEBACodec.instance
  }
  
  object IndexingActiveJob_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingActiveJob, BaboonJsonCodec[IndexingActiveJob]] {
    def encode(ctx: BaboonCodecContext, value: IndexingActiveJob): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "jobId" -> Json.fromString(value.jobId.toString()),
        "project" -> Json.fromString(value.project),
        "completedWindows" -> Json.fromInt(value.completedWindows),
        "totalWindows" -> value.totalWindows.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "bulk" -> Json.fromBoolean(value.bulk)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingActiveJob] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            jobId <- getField(jsonObject, "jobId").flatMap(v => decodeUUID(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeString(v.hcursor))
            completedWindows <- getField(jsonObject, "completedWindows").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            totalWindows <- getField(jsonObject, "totalWindows").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            bulk <- getField(jsonObject, "bulk").flatMap(v => decodeBoolean(v.hcursor))
          } yield IndexingActiveJob(jobId,project,completedWindows,totalWindows,bulk)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingActiveJob: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingActiveJob.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingActiveJob.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingActiveJob.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingActiveJob]] = Lazy(IndexingActiveJob_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingActiveJob]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingActiveJob] = LazyInstance.value
  }
  
  
  object IndexingActiveJob_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingActiveJob, BaboonBinCodec[IndexingActiveJob]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingActiveJob): Unit = {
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
              // jobId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.jobId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // project: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.project)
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
              // bulk: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.bulk)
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
        BaboonBinTools.writeUid(writer, value.jobId)
        BaboonBinTools.writeString(writer, value.project)
        writer.writeInt(value.completedWindows)
        if (value.totalWindows.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.totalWindows.get)
        }
        writer.writeBoolean(value.bulk)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingActiveJob] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingActiveJob(
            jobId = BaboonBinTools.readUid(wire),
            project = _root_.ponygirls.wire.Ueba.string(wire),
            completedWindows = wire.readInt(),
            totalWindows = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            bulk = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // project: #str
      // totalWindows: #opt[#i32]
      2
    }
  
    def baboonDomainVersion: String = IndexingActiveJob.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingActiveJob.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingActiveJob.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingActiveJob]] = Lazy(IndexingActiveJob_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingActiveJob]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingActiveJob] = LazyInstance.value
  }
}