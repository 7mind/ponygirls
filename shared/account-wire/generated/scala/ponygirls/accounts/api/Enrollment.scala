import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Enrollment(
    id: String,
    username: String,
    kind: String,
    createdBy: String,
    createdAt: String,
    expiresAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Enrollment.baboonDomainVersion
    override def baboonDomainIdentifier: String = Enrollment.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Enrollment.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Enrollment.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Enrollment.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Enrollment.baboonMinReaderVersions
  }
  
  object Enrollment {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Enrollment"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Enrollment] = Enrollment_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Enrollment] = Enrollment_UEBACodec.instance
  }
  
  object Enrollment_JsonCodec extends BaboonJsonCodec.BaseGenerated[Enrollment, BaboonJsonCodec[Enrollment]] {
    def encode(ctx: BaboonCodecContext, value: Enrollment): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "username" -> Json.fromString(value.username),
        "kind" -> Json.fromString(value.kind),
        "createdBy" -> Json.fromString(value.createdBy),
        "createdAt" -> Json.fromString(value.createdAt),
        "expiresAt" -> Json.fromString(value.expiresAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Enrollment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            username <- getField(jsonObject, "username").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => decodeString(v.hcursor))
            createdBy <- getField(jsonObject, "createdBy").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            expiresAt <- getField(jsonObject, "expiresAt").flatMap(v => decodeString(v.hcursor))
          } yield Enrollment(id,username,kind,createdBy,createdAt,expiresAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Enrollment: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Enrollment.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Enrollment.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Enrollment.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Enrollment]] = Lazy(Enrollment_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Enrollment]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Enrollment] = LazyInstance.value
  }
  
  
  object Enrollment_UEBACodec extends BaboonBinCodec.BaseGenerated[Enrollment, BaboonBinCodec[Enrollment]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Enrollment): Unit = {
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
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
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
              // createdBy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdBy)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.id)
        BaboonBinTools.writeString(writer, value.username)
        BaboonBinTools.writeString(writer, value.kind)
        BaboonBinTools.writeString(writer, value.createdBy)
        BaboonBinTools.writeString(writer, value.createdAt)
        BaboonBinTools.writeString(writer, value.expiresAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Enrollment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Enrollment(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            username = _root_.ponygirls.wire.Ueba.string(wire),
            kind = _root_.ponygirls.wire.Ueba.string(wire),
            createdBy = _root_.ponygirls.wire.Ueba.string(wire),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            expiresAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // username: #str
      // kind: #str
      // createdBy: #str
      // createdAt: #str
      // expiresAt: #str
      6
    }
  
    def baboonDomainVersion: String = Enrollment.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Enrollment.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Enrollment.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Enrollment]] = Lazy(Enrollment_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Enrollment]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Enrollment] = LazyInstance.value
  }
}