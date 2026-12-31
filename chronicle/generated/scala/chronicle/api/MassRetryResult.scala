import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class MassRetryResult(
    requestId: UUID,
    targetProfile: String,
    counts: MassRetryCounts
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MassRetryResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = MassRetryResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MassRetryResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MassRetryResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MassRetryResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MassRetryResult.baboonMinReaderVersions
  }
  
  object MassRetryResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MassRetryResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MassRetryResult] = MassRetryResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MassRetryResult] = MassRetryResult_UEBACodec.instance
  }
  
  object MassRetryResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[MassRetryResult, BaboonJsonCodec[MassRetryResult]] {
    def encode(ctx: BaboonCodecContext, value: MassRetryResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "targetProfile" -> Json.fromString(value.targetProfile),
        "counts" -> MassRetryCounts_JsonCodec.instance.encode(ctx, value.counts)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MassRetryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            counts <- getField(jsonObject, "counts").flatMap(v => MassRetryCounts_JsonCodec.circeDecoder(v.hcursor))
          } yield MassRetryResult(requestId,targetProfile,counts)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MassRetryResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MassRetryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MassRetryResult]] = Lazy(MassRetryResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MassRetryResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MassRetryResult] = LazyInstance.value
  }
  
  
  object MassRetryResult_UEBACodec extends BaboonBinCodec.BaseGenerated[MassRetryResult, BaboonBinCodec[MassRetryResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MassRetryResult): Unit = {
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
              // counts: chronicle.api/:#MassRetryCounts
              val before = writeMemoryStream.size()
              MassRetryCounts_UEBACodec.instance.encode(ctx, fakeWriter, value.counts)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 90, "Invalid UEBA field length: " + length)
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
        MassRetryCounts_UEBACodec.instance.encode(ctx, writer, value.counts)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MassRetryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MassRetryResult(
            requestId = BaboonBinTools.readUid(wire),
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            counts = MassRetryCounts_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetProfile: #str
      1
    }
  
    def baboonDomainVersion: String = MassRetryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MassRetryResult]] = Lazy(MassRetryResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MassRetryResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MassRetryResult] = LazyInstance.value
  }
}