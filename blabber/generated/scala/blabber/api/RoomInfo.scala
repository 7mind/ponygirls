import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class RoomInfo(
    id: String,
    topic: String,
    retentionDays: Int,
    lastSeq: Int,
    createdBy: String,
    createdAt: String,
    archivedAt: Option[String],
    archivedBy: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RoomInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = RoomInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RoomInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RoomInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RoomInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RoomInfo.baboonMinReaderVersions
  }
  
  object RoomInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RoomInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RoomInfo] = RoomInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RoomInfo] = RoomInfo_UEBACodec.instance
  }
  
  object RoomInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[RoomInfo, BaboonJsonCodec[RoomInfo]] {
    def encode(ctx: BaboonCodecContext, value: RoomInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "topic" -> Json.fromString(value.topic),
        "retentionDays" -> Json.fromInt(value.retentionDays),
        "lastSeq" -> Json.fromInt(value.lastSeq),
        "createdBy" -> Json.fromString(value.createdBy),
        "createdAt" -> Json.fromString(value.createdAt),
        "archivedAt" -> value.archivedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "archivedBy" -> value.archivedBy.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RoomInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            topic <- getField(jsonObject, "topic").flatMap(v => decodeString(v.hcursor))
            retentionDays <- getField(jsonObject, "retentionDays").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            lastSeq <- getField(jsonObject, "lastSeq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            createdBy <- getField(jsonObject, "createdBy").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            archivedAt <- getField(jsonObject, "archivedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            archivedBy <- getField(jsonObject, "archivedBy").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield RoomInfo(id,topic,retentionDays,lastSeq,createdBy,createdAt,archivedAt,archivedBy)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RoomInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RoomInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RoomInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RoomInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RoomInfo]] = Lazy(RoomInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RoomInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RoomInfo] = LazyInstance.value
  }
  
  
  object RoomInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[RoomInfo, BaboonBinCodec[RoomInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RoomInfo): Unit = {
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
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // topic: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.topic)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // retentionDays: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.retentionDays)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // lastSeq: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.lastSeq)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // createdBy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdBy)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // createdAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // archivedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.archivedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.archivedAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // archivedBy: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.archivedBy.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.archivedBy.get)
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
        BaboonBinTools.writeString(writer, value.id)
        BaboonBinTools.writeString(writer, value.topic)
        writer.writeInt(value.retentionDays)
        writer.writeInt(value.lastSeq)
        BaboonBinTools.writeString(writer, value.createdBy)
        BaboonBinTools.writeString(writer, value.createdAt)
        if (value.archivedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.archivedAt.get)
        }
        if (value.archivedBy.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.archivedBy.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RoomInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RoomInfo(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            topic = _root_.ponygirls.wire.Ueba.string(wire),
            retentionDays = wire.readInt(),
            lastSeq = wire.readInt(),
            createdBy = _root_.ponygirls.wire.Ueba.string(wire),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            archivedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            archivedBy = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // topic: #str
      // createdBy: #str
      // createdAt: #str
      // archivedAt: #opt[#str]
      // archivedBy: #opt[#str]
      6
    }
  
    def baboonDomainVersion: String = RoomInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RoomInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RoomInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RoomInfo]] = Lazy(RoomInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RoomInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RoomInfo] = LazyInstance.value
  }
}