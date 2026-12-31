import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class Participant(
    handle: String,
    owner: String,
    nick: String,
    kind: ParticipantKind,
    displayName: String,
    agent: Option[AgentInfo],
    about: String,
    presence: Presence,
    activity: Activity,
    accept: Accept,
    lastSeenAt: Option[String],
    ackedSeq: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Participant.baboonDomainVersion
    override def baboonDomainIdentifier: String = Participant.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Participant.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Participant.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Participant.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Participant.baboonMinReaderVersions
  }
  
  object Participant {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#Participant"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Participant] = Participant_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Participant] = Participant_UEBACodec.instance
  }
  
  object Participant_JsonCodec extends BaboonJsonCodec.BaseGenerated[Participant, BaboonJsonCodec[Participant]] {
    def encode(ctx: BaboonCodecContext, value: Participant): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "handle" -> Json.fromString(value.handle),
        "owner" -> Json.fromString(value.owner),
        "nick" -> Json.fromString(value.nick),
        "kind" -> ParticipantKind_JsonCodec.instance.encode(ctx, value.kind),
        "displayName" -> Json.fromString(value.displayName),
        "agent" -> value.agent.map(v => AgentInfo_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "about" -> Json.fromString(value.about),
        "presence" -> Presence_JsonCodec.instance.encode(ctx, value.presence),
        "activity" -> Activity_JsonCodec.instance.encode(ctx, value.activity),
        "accept" -> Accept_JsonCodec.instance.encode(ctx, value.accept),
        "lastSeenAt" -> value.lastSeenAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "ackedSeq" -> value.ackedSeq.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Participant] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            handle <- getField(jsonObject, "handle").flatMap(v => decodeString(v.hcursor))
            owner <- getField(jsonObject, "owner").flatMap(v => decodeString(v.hcursor))
            nick <- getField(jsonObject, "nick").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => ParticipantKind_JsonCodec.circeDecoder(v.hcursor))
            displayName <- getField(jsonObject, "displayName").flatMap(v => decodeString(v.hcursor))
            agent <- getField(jsonObject, "agent").flatMap(v => decodeOption(AgentInfo_JsonCodec.circeDecoder)(v.hcursor))
            about <- getField(jsonObject, "about").flatMap(v => decodeString(v.hcursor))
            presence <- getField(jsonObject, "presence").flatMap(v => Presence_JsonCodec.circeDecoder(v.hcursor))
            activity <- getField(jsonObject, "activity").flatMap(v => Activity_JsonCodec.circeDecoder(v.hcursor))
            accept <- getField(jsonObject, "accept").flatMap(v => Accept_JsonCodec.circeDecoder(v.hcursor))
            lastSeenAt <- getField(jsonObject, "lastSeenAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            ackedSeq <- getField(jsonObject, "ackedSeq").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield Participant(handle,owner,nick,kind,displayName,agent,about,presence,activity,accept,lastSeenAt,ackedSeq)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Participant: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Participant.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Participant.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Participant.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Participant]] = Lazy(Participant_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Participant]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Participant] = LazyInstance.value
  }
  
  
  object Participant_UEBACodec extends BaboonBinCodec.BaseGenerated[Participant, BaboonBinCodec[Participant]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Participant): Unit = {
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
              // handle: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.handle)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // owner: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.owner)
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
              // kind: blabber.api/:#ParticipantKind
              val before = writeMemoryStream.size()
              ParticipantKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // displayName: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.displayName)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
              // presence: blabber.api/:#Presence
              val before = writeMemoryStream.size()
              Presence_UEBACodec.instance.encode(ctx, fakeWriter, value.presence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // activity: blabber.api/:#Activity
              val before = writeMemoryStream.size()
              Activity_UEBACodec.instance.encode(ctx, fakeWriter, value.activity)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
              // lastSeenAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.lastSeenAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.lastSeenAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // ackedSeq: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.ackedSeq.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.ackedSeq.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.handle)
        BaboonBinTools.writeString(writer, value.owner)
        BaboonBinTools.writeString(writer, value.nick)
        ParticipantKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        BaboonBinTools.writeString(writer, value.displayName)
        if (value.agent.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          AgentInfo_UEBACodec.instance.encode(ctx, writer, value.agent.get)
        }
        BaboonBinTools.writeString(writer, value.about)
        Presence_UEBACodec.instance.encode(ctx, writer, value.presence)
        Activity_UEBACodec.instance.encode(ctx, writer, value.activity)
        Accept_UEBACodec.instance.encode(ctx, writer, value.accept)
        if (value.lastSeenAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.lastSeenAt.get)
        }
        if (value.ackedSeq.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.ackedSeq.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Participant] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Participant(
            handle = _root_.ponygirls.wire.Ueba.string(wire),
            owner = _root_.ponygirls.wire.Ueba.string(wire),
            nick = _root_.ponygirls.wire.Ueba.string(wire),
            kind = ParticipantKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            displayName = _root_.ponygirls.wire.Ueba.string(wire),
            agent = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(AgentInfo_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            about = _root_.ponygirls.wire.Ueba.string(wire),
            presence = Presence_UEBACodec.instance.decode(ctx, wire).toTry.get,
            activity = Activity_UEBACodec.instance.decode(ctx, wire).toTry.get,
            accept = Accept_UEBACodec.instance.decode(ctx, wire).toTry.get,
            lastSeenAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            ackedSeq = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // handle: #str
      // owner: #str
      // nick: #str
      // displayName: #str
      // agent: #opt[blabber.api/:#AgentInfo]
      // about: #str
      // lastSeenAt: #opt[#str]
      // ackedSeq: #opt[#i32]
      8
    }
  
    def baboonDomainVersion: String = Participant.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Participant.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Participant.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Participant]] = Lazy(Participant_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Participant]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Participant] = LazyInstance.value
  }
}