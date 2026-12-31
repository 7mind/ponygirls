import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class ActivityJobClaimOrder(
    jobId: UUID,
    waitingSince: Option[String],
    bulk: Option[Boolean],
    waiting: Option[ActivityJobWaiting],
    ahead: Option[Long]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityJobClaimOrder.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityJobClaimOrder.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityJobClaimOrder.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityJobClaimOrder.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityJobClaimOrder.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityJobClaimOrder.baboonMinReaderVersions
  }
  
  object ActivityJobClaimOrder {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityJobClaimOrder"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityJobClaimOrder] = ActivityJobClaimOrder_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityJobClaimOrder] = ActivityJobClaimOrder_UEBACodec.instance
  }
  
  object ActivityJobClaimOrder_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityJobClaimOrder, BaboonJsonCodec[ActivityJobClaimOrder]] {
    def encode(ctx: BaboonCodecContext, value: ActivityJobClaimOrder): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "jobId" -> Json.fromString(value.jobId.toString()),
        "waitingSince" -> value.waitingSince.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "bulk" -> value.bulk.map(v => Json.fromBoolean(v)).getOrElse(Json.Null),
        "waiting" -> value.waiting.map(v => ActivityJobWaiting_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "ahead" -> value.ahead.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityJobClaimOrder] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            jobId <- getField(jsonObject, "jobId").flatMap(v => decodeUUID(v.hcursor))
            waitingSince <- getField(jsonObject, "waitingSince").flatMap(v => decodeOption(decodeString)(v.hcursor))
            bulk <- getField(jsonObject, "bulk").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
            waiting <- getField(jsonObject, "waiting").flatMap(v => decodeOption(ActivityJobWaiting_JsonCodec.circeDecoder)(v.hcursor))
            ahead <- getField(jsonObject, "ahead").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
          } yield ActivityJobClaimOrder(jobId,waitingSince,bulk,waiting,ahead)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityJobClaimOrder: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityJobClaimOrder.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityJobClaimOrder.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityJobClaimOrder.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityJobClaimOrder]] = Lazy(ActivityJobClaimOrder_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityJobClaimOrder]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityJobClaimOrder] = LazyInstance.value
  }
  
  
  object ActivityJobClaimOrder_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityJobClaimOrder, BaboonBinCodec[ActivityJobClaimOrder]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityJobClaimOrder): Unit = {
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
              // waitingSince: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.waitingSince.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.waitingSince.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // bulk: #opt[#bit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.bulk.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeBoolean(value.bulk.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // waiting: #opt[chronicle.api/:#ActivityJobWaiting]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.waiting.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ActivityJobWaiting_UEBACodec.instance.encode(ctx, fakeWriter, value.waiting.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // ahead: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.ahead.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.ahead.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
        if (value.waitingSince.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.waitingSince.get)
        }
        if (value.bulk.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeBoolean(value.bulk.get)
        }
        if (value.waiting.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ActivityJobWaiting_UEBACodec.instance.encode(ctx, writer, value.waiting.get)
        }
        if (value.ahead.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.ahead.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityJobClaimOrder] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityJobClaimOrder(
            jobId = BaboonBinTools.readUid(wire),
            waitingSince = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            bulk = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire))),
            waiting = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ActivityJobWaiting_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            ahead = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // waitingSince: #opt[#str]
      // bulk: #opt[#bit]
      // waiting: #opt[chronicle.api/:#ActivityJobWaiting]
      // ahead: #opt[#i64]
      4
    }
  
    def baboonDomainVersion: String = ActivityJobClaimOrder.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityJobClaimOrder.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityJobClaimOrder.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityJobClaimOrder]] = Lazy(ActivityJobClaimOrder_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityJobClaimOrder]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityJobClaimOrder] = LazyInstance.value
  }
}