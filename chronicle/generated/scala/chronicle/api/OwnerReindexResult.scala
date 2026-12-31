import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class OwnerReindexResult(
    requestId: UUID,
    targetProfile: String,
    heads: Long,
    queued: Long,
    alreadyCurrent: Long,
    invalidatedClaims: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = OwnerReindexResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = OwnerReindexResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = OwnerReindexResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = OwnerReindexResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = OwnerReindexResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = OwnerReindexResult.baboonMinReaderVersions
  }
  
  object OwnerReindexResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#OwnerReindexResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[OwnerReindexResult] = OwnerReindexResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[OwnerReindexResult] = OwnerReindexResult_UEBACodec.instance
  }
  
  object OwnerReindexResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[OwnerReindexResult, BaboonJsonCodec[OwnerReindexResult]] {
    def encode(ctx: BaboonCodecContext, value: OwnerReindexResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "targetProfile" -> Json.fromString(value.targetProfile),
        "heads" -> Json.fromString(value.heads.toString),
        "queued" -> Json.fromString(value.queued.toString),
        "alreadyCurrent" -> Json.fromString(value.alreadyCurrent.toString),
        "invalidatedClaims" -> Json.fromString(value.invalidatedClaims.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, OwnerReindexResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            heads <- getField(jsonObject, "heads").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            queued <- getField(jsonObject, "queued").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            alreadyCurrent <- getField(jsonObject, "alreadyCurrent").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            invalidatedClaims <- getField(jsonObject, "invalidatedClaims").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield OwnerReindexResult(requestId,targetProfile,heads,queued,alreadyCurrent,invalidatedClaims)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to OwnerReindexResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = OwnerReindexResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OwnerReindexResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OwnerReindexResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[OwnerReindexResult]] = Lazy(OwnerReindexResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[OwnerReindexResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[OwnerReindexResult] = LazyInstance.value
  }
  
  
  object OwnerReindexResult_UEBACodec extends BaboonBinCodec.BaseGenerated[OwnerReindexResult, BaboonBinCodec[OwnerReindexResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: OwnerReindexResult): Unit = {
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
              // heads: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.heads)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // queued: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.queued)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // alreadyCurrent: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.alreadyCurrent)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // invalidatedClaims: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.invalidatedClaims)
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
        writer.writeLong(value.heads)
        writer.writeLong(value.queued)
        writer.writeLong(value.alreadyCurrent)
        writer.writeLong(value.invalidatedClaims)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, OwnerReindexResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          OwnerReindexResult(
            requestId = BaboonBinTools.readUid(wire),
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            heads = wire.readLong(),
            queued = wire.readLong(),
            alreadyCurrent = wire.readLong(),
            invalidatedClaims = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetProfile: #str
      1
    }
  
    def baboonDomainVersion: String = OwnerReindexResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OwnerReindexResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OwnerReindexResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[OwnerReindexResult]] = Lazy(OwnerReindexResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[OwnerReindexResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[OwnerReindexResult] = LazyInstance.value
  }
}