import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class Presence(
    host: String,
    user: String,
    cwd: String,
    projectKey: String,
    project: String,
    sessionId: String,
    name: String,
    firstMessage: String,
    startedAt: Option[String],
    busy: Boolean,
    since: Option[String],
    inbox: Boolean,
    prompts: Boolean,
    inboxVersion: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Presence.baboonDomainVersion
    override def baboonDomainIdentifier: String = Presence.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Presence.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Presence.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Presence.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Presence.baboonMinReaderVersions
  }
  
  object Presence {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Presence"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Presence] = Presence_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Presence] = Presence_UEBACodec.instance
  }
  
  object Presence_JsonCodec extends BaboonJsonCodec.BaseGenerated[Presence, BaboonJsonCodec[Presence]] {
    def encode(ctx: BaboonCodecContext, value: Presence): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "host" -> Json.fromString(value.host),
        "user" -> Json.fromString(value.user),
        "cwd" -> Json.fromString(value.cwd),
        "projectKey" -> Json.fromString(value.projectKey),
        "project" -> Json.fromString(value.project),
        "sessionId" -> Json.fromString(value.sessionId),
        "name" -> Json.fromString(value.name),
        "firstMessage" -> Json.fromString(value.firstMessage),
        "startedAt" -> value.startedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "busy" -> Json.fromBoolean(value.busy),
        "since" -> value.since.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "inbox" -> Json.fromBoolean(value.inbox),
        "prompts" -> Json.fromBoolean(value.prompts),
        "inboxVersion" -> Json.fromString(value.inboxVersion)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Presence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            host <- getField(jsonObject, "host").flatMap(v => decodeString(v.hcursor))
            user <- getField(jsonObject, "user").flatMap(v => decodeString(v.hcursor))
            cwd <- getField(jsonObject, "cwd").flatMap(v => decodeString(v.hcursor))
            projectKey <- getField(jsonObject, "projectKey").flatMap(v => decodeString(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeString(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeString(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            firstMessage <- getField(jsonObject, "firstMessage").flatMap(v => decodeString(v.hcursor))
            startedAt <- getField(jsonObject, "startedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            busy <- getField(jsonObject, "busy").flatMap(v => decodeBoolean(v.hcursor))
            since <- getField(jsonObject, "since").flatMap(v => decodeOption(decodeString)(v.hcursor))
            inbox <- getField(jsonObject, "inbox").flatMap(v => decodeBoolean(v.hcursor))
            prompts <- getField(jsonObject, "prompts").flatMap(v => decodeBoolean(v.hcursor))
            inboxVersion <- getField(jsonObject, "inboxVersion").flatMap(v => decodeString(v.hcursor))
          } yield Presence(host,user,cwd,projectKey,project,sessionId,name,firstMessage,startedAt,busy,since,inbox,prompts,inboxVersion)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Presence: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Presence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Presence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Presence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Presence]] = Lazy(Presence_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Presence]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Presence] = LazyInstance.value
  }
  
  
  object Presence_UEBACodec extends BaboonBinCodec.BaseGenerated[Presence, BaboonBinCodec[Presence]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Presence): Unit = {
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
              // host: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.host)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // user: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.user)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cwd: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.cwd)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // projectKey: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.projectKey)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // project: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.project)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sessionId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sessionId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // firstMessage: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.firstMessage)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // startedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.startedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.startedAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // busy: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.busy)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // since: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.since.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.since.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // inbox: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.inbox)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // prompts: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.prompts)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // inboxVersion: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.inboxVersion)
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
        BaboonBinTools.writeString(writer, value.host)
        BaboonBinTools.writeString(writer, value.user)
        BaboonBinTools.writeString(writer, value.cwd)
        BaboonBinTools.writeString(writer, value.projectKey)
        BaboonBinTools.writeString(writer, value.project)
        BaboonBinTools.writeString(writer, value.sessionId)
        BaboonBinTools.writeString(writer, value.name)
        BaboonBinTools.writeString(writer, value.firstMessage)
        if (value.startedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.startedAt.get)
        }
        writer.writeBoolean(value.busy)
        if (value.since.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.since.get)
        }
        writer.writeBoolean(value.inbox)
        writer.writeBoolean(value.prompts)
        BaboonBinTools.writeString(writer, value.inboxVersion)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Presence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Presence(
            host = _root_.ponygirls.wire.Ueba.string(wire),
            user = _root_.ponygirls.wire.Ueba.string(wire),
            cwd = _root_.ponygirls.wire.Ueba.string(wire),
            projectKey = _root_.ponygirls.wire.Ueba.string(wire),
            project = _root_.ponygirls.wire.Ueba.string(wire),
            sessionId = _root_.ponygirls.wire.Ueba.string(wire),
            name = _root_.ponygirls.wire.Ueba.string(wire),
            firstMessage = _root_.ponygirls.wire.Ueba.string(wire),
            startedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            busy = _root_.ponygirls.wire.Ueba.flag(wire),
            since = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            inbox = _root_.ponygirls.wire.Ueba.flag(wire),
            prompts = _root_.ponygirls.wire.Ueba.flag(wire),
            inboxVersion = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // host: #str
      // user: #str
      // cwd: #str
      // projectKey: #str
      // project: #str
      // sessionId: #str
      // name: #str
      // firstMessage: #str
      // startedAt: #opt[#str]
      // since: #opt[#str]
      // inboxVersion: #str
      11
    }
  
    def baboonDomainVersion: String = Presence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Presence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Presence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Presence]] = Lazy(Presence_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Presence]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Presence] = LazyInstance.value
  }
}