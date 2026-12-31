import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class InspectedEnrollment(
    username: String,
    kind: String,
    expiresAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = InspectedEnrollment.baboonDomainVersion
    override def baboonDomainIdentifier: String = InspectedEnrollment.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = InspectedEnrollment.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = InspectedEnrollment.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = InspectedEnrollment.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = InspectedEnrollment.baboonMinReaderVersions
  }
  
  object InspectedEnrollment {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#InspectedEnrollment"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[InspectedEnrollment] = InspectedEnrollment_JsonCodec.instance
    def codecUeba: BaboonBinCodec[InspectedEnrollment] = InspectedEnrollment_UEBACodec.instance
  }
  
  object InspectedEnrollment_JsonCodec extends BaboonJsonCodec.BaseGenerated[InspectedEnrollment, BaboonJsonCodec[InspectedEnrollment]] {
    def encode(ctx: BaboonCodecContext, value: InspectedEnrollment): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "username" -> Json.fromString(value.username),
        "kind" -> Json.fromString(value.kind),
        "expiresAt" -> Json.fromString(value.expiresAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, InspectedEnrollment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            username <- getField(jsonObject, "username").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => decodeString(v.hcursor))
            expiresAt <- getField(jsonObject, "expiresAt").flatMap(v => decodeString(v.hcursor))
          } yield InspectedEnrollment(username,kind,expiresAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to InspectedEnrollment: object expected"))
      }
    }
  
    def baboonDomainVersion: String = InspectedEnrollment.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InspectedEnrollment.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InspectedEnrollment.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[InspectedEnrollment]] = Lazy(InspectedEnrollment_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[InspectedEnrollment]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[InspectedEnrollment] = LazyInstance.value
  }
  
  
  object InspectedEnrollment_UEBACodec extends BaboonBinCodec.BaseGenerated[InspectedEnrollment, BaboonBinCodec[InspectedEnrollment]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: InspectedEnrollment): Unit = {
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
              // kind: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expiresAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.expiresAt)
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
        BaboonBinTools.writeString(writer, value.kind)
        BaboonBinTools.writeString(writer, value.expiresAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, InspectedEnrollment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          InspectedEnrollment(
            username = _root_.ponygirls.wire.Ueba.string(wire),
            kind = _root_.ponygirls.wire.Ueba.string(wire),
            expiresAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // username: #str
      // kind: #str
      // expiresAt: #str
      3
    }
  
    def baboonDomainVersion: String = InspectedEnrollment.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InspectedEnrollment.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InspectedEnrollment.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[InspectedEnrollment]] = Lazy(InspectedEnrollment_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[InspectedEnrollment]] = cachedLazyInstance
    override def instance: BaboonBinCodec[InspectedEnrollment] = LazyInstance.value
  }
}