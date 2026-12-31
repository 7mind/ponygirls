import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class Limits(
    bodyBytes: Int,
    recipients: Int,
    postsPerMinute: Int,
    duplicateWindowMs: Int,
    participantsPerRoom: Int,
    aboutChars: Int,
    topicChars: Int,
    pullLimit: Int,
    pullWaitMs: Int,
    historyLimit: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Limits.baboonDomainVersion
    override def baboonDomainIdentifier: String = Limits.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Limits.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Limits.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Limits.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Limits.baboonMinReaderVersions
  }
  
  object Limits {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#Limits"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Limits] = Limits_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Limits] = Limits_UEBACodec.instance
  }
  
  object Limits_JsonCodec extends BaboonJsonCodec.BaseGenerated[Limits, BaboonJsonCodec[Limits]] {
    def encode(ctx: BaboonCodecContext, value: Limits): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "bodyBytes" -> Json.fromInt(value.bodyBytes),
        "recipients" -> Json.fromInt(value.recipients),
        "postsPerMinute" -> Json.fromInt(value.postsPerMinute),
        "duplicateWindowMs" -> Json.fromInt(value.duplicateWindowMs),
        "participantsPerRoom" -> Json.fromInt(value.participantsPerRoom),
        "aboutChars" -> Json.fromInt(value.aboutChars),
        "topicChars" -> Json.fromInt(value.topicChars),
        "pullLimit" -> Json.fromInt(value.pullLimit),
        "pullWaitMs" -> Json.fromInt(value.pullWaitMs),
        "historyLimit" -> Json.fromInt(value.historyLimit)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Limits] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            bodyBytes <- getField(jsonObject, "bodyBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            recipients <- getField(jsonObject, "recipients").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            postsPerMinute <- getField(jsonObject, "postsPerMinute").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            duplicateWindowMs <- getField(jsonObject, "duplicateWindowMs").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            participantsPerRoom <- getField(jsonObject, "participantsPerRoom").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            aboutChars <- getField(jsonObject, "aboutChars").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            topicChars <- getField(jsonObject, "topicChars").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            pullLimit <- getField(jsonObject, "pullLimit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            pullWaitMs <- getField(jsonObject, "pullWaitMs").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            historyLimit <- getField(jsonObject, "historyLimit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield Limits(bodyBytes,recipients,postsPerMinute,duplicateWindowMs,participantsPerRoom,aboutChars,topicChars,pullLimit,pullWaitMs,historyLimit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Limits: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Limits.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Limits.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Limits.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Limits]] = Lazy(Limits_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Limits]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Limits] = LazyInstance.value
  }
  
  
  object Limits_UEBACodec extends BaboonBinCodec.BaseGenerated[Limits, BaboonBinCodec[Limits]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Limits): Unit = {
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
              // bodyBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.bodyBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // recipients: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.recipients)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // postsPerMinute: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.postsPerMinute)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // duplicateWindowMs: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.duplicateWindowMs)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // participantsPerRoom: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.participantsPerRoom)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // aboutChars: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.aboutChars)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // topicChars: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.topicChars)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // pullLimit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.pullLimit)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // pullWaitMs: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.pullWaitMs)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // historyLimit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.historyLimit)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.bodyBytes)
        writer.writeInt(value.recipients)
        writer.writeInt(value.postsPerMinute)
        writer.writeInt(value.duplicateWindowMs)
        writer.writeInt(value.participantsPerRoom)
        writer.writeInt(value.aboutChars)
        writer.writeInt(value.topicChars)
        writer.writeInt(value.pullLimit)
        writer.writeInt(value.pullWaitMs)
        writer.writeInt(value.historyLimit)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Limits] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Limits(
            bodyBytes = wire.readInt(),
            recipients = wire.readInt(),
            postsPerMinute = wire.readInt(),
            duplicateWindowMs = wire.readInt(),
            participantsPerRoom = wire.readInt(),
            aboutChars = wire.readInt(),
            topicChars = wire.readInt(),
            pullLimit = wire.readInt(),
            pullWaitMs = wire.readInt(),
            historyLimit = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Limits.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Limits.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Limits.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Limits]] = Lazy(Limits_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Limits]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Limits] = LazyInstance.value
  }
}