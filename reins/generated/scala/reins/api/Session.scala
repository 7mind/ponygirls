import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class Session(
    route: String,
    presence: Presence
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Session.baboonDomainVersion
    override def baboonDomainIdentifier: String = Session.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Session.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Session.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Session.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Session.baboonMinReaderVersions
  }
  
  object Session {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Session"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Session] = Session_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Session] = Session_UEBACodec.instance
  }
  
  object Session_JsonCodec extends BaboonJsonCodec.BaseGenerated[Session, BaboonJsonCodec[Session]] {
    def encode(ctx: BaboonCodecContext, value: Session): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "route" -> Json.fromString(value.route),
        "presence" -> Presence_JsonCodec.instance.encode(ctx, value.presence)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Session] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            route <- getField(jsonObject, "route").flatMap(v => decodeString(v.hcursor))
            presence <- getField(jsonObject, "presence").flatMap(v => Presence_JsonCodec.circeDecoder(v.hcursor))
          } yield Session(route,presence)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Session: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Session.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Session.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Session.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Session]] = Lazy(Session_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Session]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Session] = LazyInstance.value
  }
  
  
  object Session_UEBACodec extends BaboonBinCodec.BaseGenerated[Session, BaboonBinCodec[Session]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Session): Unit = {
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
              // route: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.route)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // presence: reins.api/:#Presence
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Presence_UEBACodec.instance.encode(ctx, fakeWriter, value.presence)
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
        BaboonBinTools.writeString(writer, value.route)
        Presence_UEBACodec.instance.encode(ctx, writer, value.presence)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Session] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Session(
            route = _root_.ponygirls.wire.Ueba.string(wire),
            presence = Presence_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // route: #str
      // presence: reins.api/:#Presence
      2
    }
  
    def baboonDomainVersion: String = Session.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Session.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Session.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Session]] = Lazy(Session_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Session]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Session] = LazyInstance.value
  }
}