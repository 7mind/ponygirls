import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class DetachRequest(
    room: String,
    sessionKey: Option[String],
    handle: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = DetachRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = DetachRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = DetachRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = DetachRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = DetachRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = DetachRequest.baboonMinReaderVersions
  }
  
  object DetachRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#DetachRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[DetachRequest] = DetachRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[DetachRequest] = DetachRequest_UEBACodec.instance
  }
  
  object DetachRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[DetachRequest, BaboonJsonCodec[DetachRequest]] {
    def encode(ctx: BaboonCodecContext, value: DetachRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "sessionKey" -> value.sessionKey.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "handle" -> value.handle.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DetachRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            sessionKey <- getField(jsonObject, "sessionKey").flatMap(v => decodeOption(decodeString)(v.hcursor))
            handle <- getField(jsonObject, "handle").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield DetachRequest(room,sessionKey,handle)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to DetachRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = DetachRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DetachRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DetachRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DetachRequest]] = Lazy(DetachRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DetachRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DetachRequest] = LazyInstance.value
  }
  
  
  object DetachRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[DetachRequest, BaboonBinCodec[DetachRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DetachRequest): Unit = {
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
              // sessionKey: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.sessionKey.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.sessionKey.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // handle: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.handle.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.handle.get)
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
        BaboonBinTools.writeString(writer, value.room)
        if (value.sessionKey.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.sessionKey.get)
        }
        if (value.handle.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.handle.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DetachRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          DetachRequest(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            sessionKey = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            handle = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      // sessionKey: #opt[#str]
      // handle: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = DetachRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DetachRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DetachRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DetachRequest]] = Lazy(DetachRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DetachRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DetachRequest] = LazyInstance.value
  }
}