import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class PullRequest(
    room: String,
    sessionKey: String,
    after: Int,
    limit: Int,
    waitMs: Int,
    activity: Activity
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PullRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = PullRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PullRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PullRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PullRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PullRequest.baboonMinReaderVersions
  }
  
  object PullRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#PullRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PullRequest] = PullRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PullRequest] = PullRequest_UEBACodec.instance
  }
  
  object PullRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[PullRequest, BaboonJsonCodec[PullRequest]] {
    def encode(ctx: BaboonCodecContext, value: PullRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "sessionKey" -> Json.fromString(value.sessionKey),
        "after" -> Json.fromInt(value.after),
        "limit" -> Json.fromInt(value.limit),
        "waitMs" -> Json.fromInt(value.waitMs),
        "activity" -> Activity_JsonCodec.instance.encode(ctx, value.activity)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PullRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            sessionKey <- getField(jsonObject, "sessionKey").flatMap(v => decodeString(v.hcursor))
            after <- getField(jsonObject, "after").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            waitMs <- getField(jsonObject, "waitMs").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            activity <- getField(jsonObject, "activity").flatMap(v => Activity_JsonCodec.circeDecoder(v.hcursor))
          } yield PullRequest(room,sessionKey,after,limit,waitMs,activity)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PullRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PullRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PullRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PullRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PullRequest]] = Lazy(PullRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PullRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PullRequest] = LazyInstance.value
  }
  
  
  object PullRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[PullRequest, BaboonBinCodec[PullRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PullRequest): Unit = {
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
              // after: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.after)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
              // waitMs: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.waitMs)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // activity: blabber.api/:#Activity
              val before = writeMemoryStream.size()
              Activity_UEBACodec.instance.encode(ctx, fakeWriter, value.activity)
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
        BaboonBinTools.writeString(writer, value.sessionKey)
        writer.writeInt(value.after)
        writer.writeInt(value.limit)
        writer.writeInt(value.waitMs)
        Activity_UEBACodec.instance.encode(ctx, writer, value.activity)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PullRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PullRequest(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            sessionKey = _root_.ponygirls.wire.Ueba.string(wire),
            after = wire.readInt(),
            limit = wire.readInt(),
            waitMs = wire.readInt(),
            activity = Activity_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      // sessionKey: #str
      2
    }
  
    def baboonDomainVersion: String = PullRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PullRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PullRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PullRequest]] = Lazy(PullRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PullRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PullRequest] = LazyInstance.value
  }
}