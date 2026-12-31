import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class HistoryRequest(
    room: String,
    before: Option[Int],
    after: Option[Int],
    limit: Int,
    othersDirect: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = HistoryRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = HistoryRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = HistoryRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = HistoryRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = HistoryRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = HistoryRequest.baboonMinReaderVersions
  }
  
  object HistoryRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#HistoryRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[HistoryRequest] = HistoryRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[HistoryRequest] = HistoryRequest_UEBACodec.instance
  }
  
  object HistoryRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[HistoryRequest, BaboonJsonCodec[HistoryRequest]] {
    def encode(ctx: BaboonCodecContext, value: HistoryRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "before" -> value.before.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "after" -> value.after.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "limit" -> Json.fromInt(value.limit),
        "othersDirect" -> Json.fromBoolean(value.othersDirect)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, HistoryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            before <- getField(jsonObject, "before").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            after <- getField(jsonObject, "after").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            othersDirect <- getField(jsonObject, "othersDirect").flatMap(v => decodeBoolean(v.hcursor))
          } yield HistoryRequest(room,before,after,limit,othersDirect)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to HistoryRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = HistoryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[HistoryRequest]] = Lazy(HistoryRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[HistoryRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[HistoryRequest] = LazyInstance.value
  }
  
  
  object HistoryRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[HistoryRequest, BaboonBinCodec[HistoryRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: HistoryRequest): Unit = {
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
              // room: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.room)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // before: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.before.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.before.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // after: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.after.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.after.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // limit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.limit)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // othersDirect: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.othersDirect)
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
        BaboonBinTools.writeString(writer, value.room)
        if (value.before.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.before.get)
        }
        if (value.after.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.after.get)
        }
        writer.writeInt(value.limit)
        writer.writeBoolean(value.othersDirect)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, HistoryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          HistoryRequest(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            before = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            after = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            limit = wire.readInt(),
            othersDirect = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      // before: #opt[#i32]
      // after: #opt[#i32]
      3
    }
  
    def baboonDomainVersion: String = HistoryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[HistoryRequest]] = Lazy(HistoryRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[HistoryRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[HistoryRequest] = LazyInstance.value
  }
}