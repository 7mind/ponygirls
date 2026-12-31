import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class Message(
    room: String,
    seq: Int,
    kind: MessageKind,
    actor: String,
    sender: Option[String],
    senderKind: Option[ParticipantKind],
    agent: Option[AgentInfo],
    event: Option[SystemEvent],
    to: List[String],
    body: String,
    replyTo: Option[Int],
    createdAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Message.baboonDomainVersion
    override def baboonDomainIdentifier: String = Message.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Message.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Message.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Message.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Message.baboonMinReaderVersions
  }
  
  object Message {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#Message"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Message] = Message_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Message] = Message_UEBACodec.instance
  }
  
  object Message_JsonCodec extends BaboonJsonCodec.BaseGenerated[Message, BaboonJsonCodec[Message]] {
    def encode(ctx: BaboonCodecContext, value: Message): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "seq" -> Json.fromInt(value.seq),
        "kind" -> MessageKind_JsonCodec.instance.encode(ctx, value.kind),
        "actor" -> Json.fromString(value.actor),
        "sender" -> value.sender.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "senderKind" -> value.senderKind.map(v => ParticipantKind_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "agent" -> value.agent.map(v => AgentInfo_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "event" -> value.event.map(v => SystemEvent_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "to" -> Json.fromValues(value.to.map(e => Json.fromString(e))),
        "body" -> Json.fromString(value.body),
        "replyTo" -> value.replyTo.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "createdAt" -> Json.fromString(value.createdAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Message] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            seq <- getField(jsonObject, "seq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => MessageKind_JsonCodec.circeDecoder(v.hcursor))
            actor <- getField(jsonObject, "actor").flatMap(v => decodeString(v.hcursor))
            sender <- getField(jsonObject, "sender").flatMap(v => decodeOption(decodeString)(v.hcursor))
            senderKind <- getField(jsonObject, "senderKind").flatMap(v => decodeOption(ParticipantKind_JsonCodec.circeDecoder)(v.hcursor))
            agent <- getField(jsonObject, "agent").flatMap(v => decodeOption(AgentInfo_JsonCodec.circeDecoder)(v.hcursor))
            event <- getField(jsonObject, "event").flatMap(v => decodeOption(SystemEvent_JsonCodec.circeDecoder)(v.hcursor))
            to <- getField(jsonObject, "to").flatMap(v => decodeList(decodeString)(v.hcursor))
            body <- getField(jsonObject, "body").flatMap(v => decodeString(v.hcursor))
            replyTo <- getField(jsonObject, "replyTo").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
          } yield Message(room,seq,kind,actor,sender,senderKind,agent,event,to,body,replyTo,createdAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Message: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Message.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Message.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Message.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Message]] = Lazy(Message_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Message]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Message] = LazyInstance.value
  }
  
  
  object Message_UEBACodec extends BaboonBinCodec.BaseGenerated[Message, BaboonBinCodec[Message]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Message): Unit = {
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
              // seq: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.seq)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // kind: blabber.api/:#MessageKind
              val before = writeMemoryStream.size()
              MessageKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // actor: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.actor)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sender: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.sender.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.sender.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // senderKind: #opt[blabber.api/:#ParticipantKind]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.senderKind.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ParticipantKind_UEBACodec.instance.encode(ctx, fakeWriter, value.senderKind.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // agent: #opt[blabber.api/:#AgentInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.agent.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                AgentInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.agent.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // event: #opt[blabber.api/:#SystemEvent]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.event.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                SystemEvent_UEBACodec.instance.encode(ctx, fakeWriter, value.event.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // to: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.to.size)
              value.to.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // body: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.body)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // replyTo: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.replyTo.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.replyTo.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.seq)
        MessageKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        BaboonBinTools.writeString(writer, value.actor)
        if (value.sender.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.sender.get)
        }
        if (value.senderKind.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ParticipantKind_UEBACodec.instance.encode(ctx, writer, value.senderKind.get)
        }
        if (value.agent.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          AgentInfo_UEBACodec.instance.encode(ctx, writer, value.agent.get)
        }
        if (value.event.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          SystemEvent_UEBACodec.instance.encode(ctx, writer, value.event.get)
        }
        writer.writeInt(value.to.size)
        value.to.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        BaboonBinTools.writeString(writer, value.body)
        if (value.replyTo.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.replyTo.get)
        }
        BaboonBinTools.writeString(writer, value.createdAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Message] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Message(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            seq = wire.readInt(),
            kind = MessageKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            actor = _root_.ponygirls.wire.Ueba.string(wire),
            sender = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            senderKind = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ParticipantKind_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            agent = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(AgentInfo_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            event = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(SystemEvent_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            to = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            body = _root_.ponygirls.wire.Ueba.string(wire),
            replyTo = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      // actor: #str
      // sender: #opt[#str]
      // senderKind: #opt[blabber.api/:#ParticipantKind]
      // agent: #opt[blabber.api/:#AgentInfo]
      // event: #opt[blabber.api/:#SystemEvent]
      // to: #lst[#str]
      // body: #str
      // replyTo: #opt[#i32]
      // createdAt: #str
      10
    }
  
    def baboonDomainVersion: String = Message.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Message.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Message.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Message]] = Lazy(Message_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Message]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Message] = LazyInstance.value
  }
}