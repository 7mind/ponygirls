import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class CollectorStatus(
    report: CollectorProgressUpdate,
    receivedAt: String,
    stale: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CollectorStatus.baboonDomainVersion
    override def baboonDomainIdentifier: String = CollectorStatus.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CollectorStatus.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CollectorStatus.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CollectorStatus.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CollectorStatus.baboonMinReaderVersions
  }
  
  object CollectorStatus {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#CollectorStatus"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CollectorStatus] = CollectorStatus_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CollectorStatus] = CollectorStatus_UEBACodec.instance
  }
  
  object CollectorStatus_JsonCodec extends BaboonJsonCodec.BaseGenerated[CollectorStatus, BaboonJsonCodec[CollectorStatus]] {
    def encode(ctx: BaboonCodecContext, value: CollectorStatus): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "report" -> CollectorProgressUpdate_JsonCodec.instance.encode(ctx, value.report),
        "receivedAt" -> Json.fromString(value.receivedAt),
        "stale" -> Json.fromBoolean(value.stale)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CollectorStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            report <- getField(jsonObject, "report").flatMap(v => CollectorProgressUpdate_JsonCodec.circeDecoder(v.hcursor))
            receivedAt <- getField(jsonObject, "receivedAt").flatMap(v => decodeString(v.hcursor))
            stale <- getField(jsonObject, "stale").flatMap(v => decodeBoolean(v.hcursor))
          } yield CollectorStatus(report,receivedAt,stale)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CollectorStatus: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CollectorStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CollectorStatus]] = Lazy(CollectorStatus_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CollectorStatus]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CollectorStatus] = LazyInstance.value
  }
  
  
  object CollectorStatus_UEBACodec extends BaboonBinCodec.BaseGenerated[CollectorStatus, BaboonBinCodec[CollectorStatus]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CollectorStatus): Unit = {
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
              // report: chronicle.api/:#CollectorProgressUpdate
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CollectorProgressUpdate_UEBACodec.instance.encode(ctx, fakeWriter, value.report)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // receivedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.receivedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // stale: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.stale)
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
        CollectorProgressUpdate_UEBACodec.instance.encode(ctx, writer, value.report)
        BaboonBinTools.writeString(writer, value.receivedAt)
        writer.writeBoolean(value.stale)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CollectorStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CollectorStatus(
            report = CollectorProgressUpdate_UEBACodec.instance.decode(ctx, wire).toTry.get,
            receivedAt = _root_.ponygirls.wire.Ueba.string(wire),
            stale = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // report: chronicle.api/:#CollectorProgressUpdate
      // receivedAt: #str
      2
    }
  
    def baboonDomainVersion: String = CollectorStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CollectorStatus]] = Lazy(CollectorStatus_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CollectorStatus]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CollectorStatus] = LazyInstance.value
  }
}