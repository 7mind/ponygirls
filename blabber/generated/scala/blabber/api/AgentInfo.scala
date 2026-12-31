import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class AgentInfo(
    username: String,
    hostname: String,
    harness: String,
    sessionId: String,
    model: String,
    effort: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AgentInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = AgentInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AgentInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AgentInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AgentInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AgentInfo.baboonMinReaderVersions
  }
  
  object AgentInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#AgentInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AgentInfo] = AgentInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[AgentInfo] = AgentInfo_UEBACodec.instance
  }
  
  object AgentInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[AgentInfo, BaboonJsonCodec[AgentInfo]] {
    def encode(ctx: BaboonCodecContext, value: AgentInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "username" -> Json.fromString(value.username),
        "hostname" -> Json.fromString(value.hostname),
        "harness" -> Json.fromString(value.harness),
        "sessionId" -> Json.fromString(value.sessionId),
        "model" -> Json.fromString(value.model),
        "effort" -> Json.fromString(value.effort)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AgentInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            username <- getField(jsonObject, "username").flatMap(v => decodeString(v.hcursor))
            hostname <- getField(jsonObject, "hostname").flatMap(v => decodeString(v.hcursor))
            harness <- getField(jsonObject, "harness").flatMap(v => decodeString(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeString(v.hcursor))
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            effort <- getField(jsonObject, "effort").flatMap(v => decodeString(v.hcursor))
          } yield AgentInfo(username,hostname,harness,sessionId,model,effort)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AgentInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AgentInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AgentInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AgentInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AgentInfo]] = Lazy(AgentInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AgentInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AgentInfo] = LazyInstance.value
  }
  
  
  object AgentInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[AgentInfo, BaboonBinCodec[AgentInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AgentInfo): Unit = {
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
              // username: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.username)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // hostname: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.hostname)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // harness: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.harness)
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
              // model: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.model)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // effort: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.effort)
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
        BaboonBinTools.writeString(writer, value.username)
        BaboonBinTools.writeString(writer, value.hostname)
        BaboonBinTools.writeString(writer, value.harness)
        BaboonBinTools.writeString(writer, value.sessionId)
        BaboonBinTools.writeString(writer, value.model)
        BaboonBinTools.writeString(writer, value.effort)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AgentInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          AgentInfo(
            username = _root_.ponygirls.wire.Ueba.string(wire),
            hostname = _root_.ponygirls.wire.Ueba.string(wire),
            harness = _root_.ponygirls.wire.Ueba.string(wire),
            sessionId = _root_.ponygirls.wire.Ueba.string(wire),
            model = _root_.ponygirls.wire.Ueba.string(wire),
            effort = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // username: #str
      // hostname: #str
      // harness: #str
      // sessionId: #str
      // model: #str
      // effort: #str
      6
    }
  
    def baboonDomainVersion: String = AgentInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AgentInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AgentInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AgentInfo]] = Lazy(AgentInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AgentInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AgentInfo] = LazyInstance.value
  }
}