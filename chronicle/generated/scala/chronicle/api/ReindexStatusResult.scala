import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class ReindexStatusResult(
    requestId: UUID,
    targetProfile: String,
    total: Long,
    complete: Long,
    superseded: Long,
    failed: Long,
    pending: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ReindexStatusResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ReindexStatusResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ReindexStatusResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ReindexStatusResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ReindexStatusResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ReindexStatusResult.baboonMinReaderVersions
  }
  
  object ReindexStatusResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ReindexStatusResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ReindexStatusResult] = ReindexStatusResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ReindexStatusResult] = ReindexStatusResult_UEBACodec.instance
  }
  
  object ReindexStatusResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ReindexStatusResult, BaboonJsonCodec[ReindexStatusResult]] {
    def encode(ctx: BaboonCodecContext, value: ReindexStatusResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "targetProfile" -> Json.fromString(value.targetProfile),
        "total" -> Json.fromString(value.total.toString),
        "complete" -> Json.fromString(value.complete.toString),
        "superseded" -> Json.fromString(value.superseded.toString),
        "failed" -> Json.fromString(value.failed.toString),
        "pending" -> Json.fromString(value.pending.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ReindexStatusResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            complete <- getField(jsonObject, "complete").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            superseded <- getField(jsonObject, "superseded").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield ReindexStatusResult(requestId,targetProfile,total,complete,superseded,failed,pending)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReindexStatusResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ReindexStatusResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReindexStatusResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReindexStatusResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ReindexStatusResult]] = Lazy(ReindexStatusResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ReindexStatusResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ReindexStatusResult] = LazyInstance.value
  }
  
  
  object ReindexStatusResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ReindexStatusResult, BaboonBinCodec[ReindexStatusResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ReindexStatusResult): Unit = {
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // targetProfile: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.targetProfile)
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
              // complete: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.complete)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // superseded: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.superseded)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // failed: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.failed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // pending: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.pending)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeString(writer, value.targetProfile)
        writer.writeLong(value.total)
        writer.writeLong(value.complete)
        writer.writeLong(value.superseded)
        writer.writeLong(value.failed)
        writer.writeLong(value.pending)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ReindexStatusResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ReindexStatusResult(
            requestId = BaboonBinTools.readUid(wire),
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            total = wire.readLong(),
            complete = wire.readLong(),
            superseded = wire.readLong(),
            failed = wire.readLong(),
            pending = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetProfile: #str
      1
    }
  
    def baboonDomainVersion: String = ReindexStatusResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReindexStatusResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReindexStatusResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ReindexStatusResult]] = Lazy(ReindexStatusResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ReindexStatusResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ReindexStatusResult] = LazyInstance.value
  }
}