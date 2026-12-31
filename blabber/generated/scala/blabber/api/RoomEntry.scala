import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class RoomEntry(
    room: RoomInfo,
    member: Boolean,
    joined: Boolean,
    people: Int,
    agents: Int,
    peopleOnline: Int,
    agentsOnline: Int,
    lastVisibleAt: Option[String],
    readSeq: Option[Int],
    unread: Option[Int],
    unreadDirect: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RoomEntry.baboonDomainVersion
    override def baboonDomainIdentifier: String = RoomEntry.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RoomEntry.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RoomEntry.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RoomEntry.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RoomEntry.baboonMinReaderVersions
  }
  
  object RoomEntry {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RoomEntry"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RoomEntry] = RoomEntry_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RoomEntry] = RoomEntry_UEBACodec.instance
  }
  
  object RoomEntry_JsonCodec extends BaboonJsonCodec.BaseGenerated[RoomEntry, BaboonJsonCodec[RoomEntry]] {
    def encode(ctx: BaboonCodecContext, value: RoomEntry): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> RoomInfo_JsonCodec.instance.encode(ctx, value.room),
        "member" -> Json.fromBoolean(value.member),
        "joined" -> Json.fromBoolean(value.joined),
        "people" -> Json.fromInt(value.people),
        "agents" -> Json.fromInt(value.agents),
        "peopleOnline" -> Json.fromInt(value.peopleOnline),
        "agentsOnline" -> Json.fromInt(value.agentsOnline),
        "lastVisibleAt" -> value.lastVisibleAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "readSeq" -> value.readSeq.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "unread" -> value.unread.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "unreadDirect" -> value.unreadDirect.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RoomEntry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => RoomInfo_JsonCodec.circeDecoder(v.hcursor))
            member <- getField(jsonObject, "member").flatMap(v => decodeBoolean(v.hcursor))
            joined <- getField(jsonObject, "joined").flatMap(v => decodeBoolean(v.hcursor))
            people <- getField(jsonObject, "people").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            agents <- getField(jsonObject, "agents").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            peopleOnline <- getField(jsonObject, "peopleOnline").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            agentsOnline <- getField(jsonObject, "agentsOnline").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            lastVisibleAt <- getField(jsonObject, "lastVisibleAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            readSeq <- getField(jsonObject, "readSeq").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            unread <- getField(jsonObject, "unread").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            unreadDirect <- getField(jsonObject, "unreadDirect").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield RoomEntry(room,member,joined,people,agents,peopleOnline,agentsOnline,lastVisibleAt,readSeq,unread,unreadDirect)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RoomEntry: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RoomEntry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RoomEntry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RoomEntry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RoomEntry]] = Lazy(RoomEntry_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RoomEntry]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RoomEntry] = LazyInstance.value
  }
  
  
  object RoomEntry_UEBACodec extends BaboonBinCodec.BaseGenerated[RoomEntry, BaboonBinCodec[RoomEntry]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RoomEntry): Unit = {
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
              // room: blabber.api/:#RoomInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RoomInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.room)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // member: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.member)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // joined: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.joined)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // people: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.people)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // agents: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.agents)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // peopleOnline: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.peopleOnline)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // agentsOnline: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.agentsOnline)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // lastVisibleAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.lastVisibleAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.lastVisibleAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // readSeq: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.readSeq.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.readSeq.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // unread: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.unread.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.unread.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // unreadDirect: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.unreadDirect.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.unreadDirect.get)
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
        RoomInfo_UEBACodec.instance.encode(ctx, writer, value.room)
        writer.writeBoolean(value.member)
        writer.writeBoolean(value.joined)
        writer.writeInt(value.people)
        writer.writeInt(value.agents)
        writer.writeInt(value.peopleOnline)
        writer.writeInt(value.agentsOnline)
        if (value.lastVisibleAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.lastVisibleAt.get)
        }
        if (value.readSeq.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.readSeq.get)
        }
        if (value.unread.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.unread.get)
        }
        if (value.unreadDirect.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.unreadDirect.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RoomEntry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RoomEntry(
            room = RoomInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            member = _root_.ponygirls.wire.Ueba.flag(wire),
            joined = _root_.ponygirls.wire.Ueba.flag(wire),
            people = wire.readInt(),
            agents = wire.readInt(),
            peopleOnline = wire.readInt(),
            agentsOnline = wire.readInt(),
            lastVisibleAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            readSeq = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            unread = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            unreadDirect = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: blabber.api/:#RoomInfo
      // lastVisibleAt: #opt[#str]
      // readSeq: #opt[#i32]
      // unread: #opt[#i32]
      // unreadDirect: #opt[#i32]
      5
    }
  
    def baboonDomainVersion: String = RoomEntry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RoomEntry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RoomEntry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RoomEntry]] = Lazy(RoomEntry_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RoomEntry]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RoomEntry] = LazyInstance.value
  }
}