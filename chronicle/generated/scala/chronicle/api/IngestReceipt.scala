import scala.util.Try
import io.circe.Decoder.decodeUUID
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class IngestReceipt(
    requestId: UUID,
    sessionId: UUID,
    revision: Int,
    jobId: UUID
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IngestReceipt.baboonDomainVersion
    override def baboonDomainIdentifier: String = IngestReceipt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IngestReceipt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IngestReceipt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IngestReceipt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IngestReceipt.baboonMinReaderVersions
  }
  
  object IngestReceipt {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IngestReceipt"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IngestReceipt] = IngestReceipt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IngestReceipt] = IngestReceipt_UEBACodec.instance
  }
  
  object IngestReceipt_JsonCodec extends BaboonJsonCodec.BaseGenerated[IngestReceipt, BaboonJsonCodec[IngestReceipt]] {
    def encode(ctx: BaboonCodecContext, value: IngestReceipt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "sessionId" -> Json.fromString(value.sessionId.toString()),
        "revision" -> Json.fromInt(value.revision),
        "jobId" -> Json.fromString(value.jobId.toString())
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IngestReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            jobId <- getField(jsonObject, "jobId").flatMap(v => decodeUUID(v.hcursor))
          } yield IngestReceipt(requestId,sessionId,revision,jobId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IngestReceipt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IngestReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IngestReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IngestReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IngestReceipt]] = Lazy(IngestReceipt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IngestReceipt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IngestReceipt] = LazyInstance.value
  }
  
  
  object IngestReceipt_UEBACodec extends BaboonBinCodec.BaseGenerated[IngestReceipt, BaboonBinCodec[IngestReceipt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IngestReceipt): Unit = {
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
              // jobId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.jobId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.sessionId)
        writer.writeInt(value.revision)
        BaboonBinTools.writeUid(writer, value.jobId)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IngestReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IngestReceipt(
            requestId = BaboonBinTools.readUid(wire),
            sessionId = BaboonBinTools.readUid(wire),
            revision = wire.readInt(),
            jobId = BaboonBinTools.readUid(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = IngestReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IngestReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IngestReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IngestReceipt]] = Lazy(IngestReceipt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IngestReceipt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IngestReceipt] = LazyInstance.value
  }
}