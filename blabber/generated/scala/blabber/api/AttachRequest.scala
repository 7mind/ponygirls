import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class AttachRequest(
    room: String,
    sessionKey: String,
    agent: AgentInfo,
    nick: String,
    about: String,
    accept: Accept,
    topic: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AttachRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = AttachRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AttachRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AttachRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AttachRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AttachRequest.baboonMinReaderVersions
  }
  
  object AttachRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#AttachRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AttachRequest] = AttachRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[AttachRequest] = AttachRequest_UEBACodec.instance
  }
  
  object AttachRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[AttachRequest, BaboonJsonCodec[AttachRequest]] {
    def encode(ctx: BaboonCodecContext, value: AttachRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "sessionKey" -> Json.fromString(value.sessionKey),
        "agent" -> AgentInfo_JsonCodec.instance.encode(ctx, value.agent),
        "nick" -> Json.fromString(value.nick),
        "about" -> Json.fromString(value.about),
        "accept" -> Accept_JsonCodec.instance.encode(ctx, value.accept),
        "topic" -> value.topic.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AttachRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            sessionKey <- getField(jsonObject, "sessionKey").flatMap(v => decodeString(v.hcursor))
            agent <- getField(jsonObject, "agent").flatMap(v => AgentInfo_JsonCodec.circeDecoder(v.hcursor))
            nick <- getField(jsonObject, "nick").flatMap(v => decodeString(v.hcursor))
            about <- getField(jsonObject, "about").flatMap(v => decodeString(v.hcursor))
            accept <- getField(jsonObject, "accept").flatMap(v => Accept_JsonCodec.circeDecoder(v.hcursor))
            topic <- getField(jsonObject, "topic").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield AttachRequest(room,sessionKey,agent,nick,about,accept,topic)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AttachRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AttachRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AttachRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AttachRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AttachRequest]] = Lazy(AttachRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AttachRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AttachRequest] = LazyInstance.value
  }
  
  
  object AttachRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[AttachRequest, BaboonBinCodec[AttachRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AttachRequest): Unit = {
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
              // sessionKey: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sessionKey)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // agent: blabber.api/:#AgentInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              AgentInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.agent)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // nick: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.nick)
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
              // accept: blabber.api/:#Accept
              val before = writeMemoryStream.size()
              Accept_UEBACodec.instance.encode(ctx, fakeWriter, value.accept)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.sessionKey)
        AgentInfo_UEBACodec.instance.encode(ctx, writer, value.agent)
        BaboonBinTools.writeString(writer, value.nick)
        BaboonBinTools.writeString(writer, value.about)
        Accept_UEBACodec.instance.encode(ctx, writer, value.accept)
        if (value.topic.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.topic.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AttachRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          AttachRequest(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            sessionKey = _root_.ponygirls.wire.Ueba.string(wire),
            agent = AgentInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            nick = _root_.ponygirls.wire.Ueba.string(wire),
            about = _root_.ponygirls.wire.Ueba.string(wire),
            accept = Accept_UEBACodec.instance.decode(ctx, wire).toTry.get,
            topic = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      // sessionKey: #str
      // agent: blabber.api/:#AgentInfo
      // nick: #str
      // about: #str
      // topic: #opt[#str]
      6
    }
  
    def baboonDomainVersion: String = AttachRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AttachRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AttachRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AttachRequest]] = Lazy(AttachRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AttachRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AttachRequest] = LazyInstance.value
  }
}