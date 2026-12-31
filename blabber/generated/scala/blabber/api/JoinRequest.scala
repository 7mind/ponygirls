import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class JoinRequest(
    room: String,
    about: String,
    topic: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = JoinRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = JoinRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = JoinRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = JoinRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = JoinRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = JoinRequest.baboonMinReaderVersions
  }
  
  object JoinRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#JoinRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[JoinRequest] = JoinRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[JoinRequest] = JoinRequest_UEBACodec.instance
  }
  
  object JoinRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[JoinRequest, BaboonJsonCodec[JoinRequest]] {
    def encode(ctx: BaboonCodecContext, value: JoinRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "about" -> Json.fromString(value.about),
        "topic" -> value.topic.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, JoinRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            about <- getField(jsonObject, "about").flatMap(v => decodeString(v.hcursor))
            topic <- getField(jsonObject, "topic").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield JoinRequest(room,about,topic)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to JoinRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = JoinRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JoinRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JoinRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[JoinRequest]] = Lazy(JoinRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[JoinRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[JoinRequest] = LazyInstance.value
  }
  
  
  object JoinRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[JoinRequest, BaboonBinCodec[JoinRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: JoinRequest): Unit = {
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
              // about: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.about)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // topic: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.topic.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.topic.get)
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
        BaboonBinTools.writeString(writer, value.about)
        if (value.topic.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.topic.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, JoinRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          JoinRequest(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            about = _root_.ponygirls.wire.Ueba.string(wire),
            topic = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      // about: #str
      // topic: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = JoinRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JoinRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JoinRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[JoinRequest]] = Lazy(JoinRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[JoinRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[JoinRequest] = LazyInstance.value
  }
}