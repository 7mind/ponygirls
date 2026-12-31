import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class IssuedEnrollment(
    enrollment: Enrollment,
    code: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IssuedEnrollment.baboonDomainVersion
    override def baboonDomainIdentifier: String = IssuedEnrollment.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IssuedEnrollment.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IssuedEnrollment.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IssuedEnrollment.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IssuedEnrollment.baboonMinReaderVersions
  }
  
  object IssuedEnrollment {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#IssuedEnrollment"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IssuedEnrollment] = IssuedEnrollment_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IssuedEnrollment] = IssuedEnrollment_UEBACodec.instance
  }
  
  object IssuedEnrollment_JsonCodec extends BaboonJsonCodec.BaseGenerated[IssuedEnrollment, BaboonJsonCodec[IssuedEnrollment]] {
    def encode(ctx: BaboonCodecContext, value: IssuedEnrollment): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "enrollment" -> Enrollment_JsonCodec.instance.encode(ctx, value.enrollment),
        "code" -> Json.fromString(value.code)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IssuedEnrollment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            enrollment <- getField(jsonObject, "enrollment").flatMap(v => Enrollment_JsonCodec.circeDecoder(v.hcursor))
            code <- getField(jsonObject, "code").flatMap(v => decodeString(v.hcursor))
          } yield IssuedEnrollment(enrollment,code)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IssuedEnrollment: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IssuedEnrollment.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IssuedEnrollment.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IssuedEnrollment.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IssuedEnrollment]] = Lazy(IssuedEnrollment_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IssuedEnrollment]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IssuedEnrollment] = LazyInstance.value
  }
  
  
  object IssuedEnrollment_UEBACodec extends BaboonBinCodec.BaseGenerated[IssuedEnrollment, BaboonBinCodec[IssuedEnrollment]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IssuedEnrollment): Unit = {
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
              // enrollment: ponygirls.accounts.api/:#Enrollment
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Enrollment_UEBACodec.instance.encode(ctx, fakeWriter, value.enrollment)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // code: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.code)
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
        Enrollment_UEBACodec.instance.encode(ctx, writer, value.enrollment)
        BaboonBinTools.writeString(writer, value.code)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IssuedEnrollment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IssuedEnrollment(
            enrollment = Enrollment_UEBACodec.instance.decode(ctx, wire).toTry.get,
            code = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // enrollment: ponygirls.accounts.api/:#Enrollment
      // code: #str
      2
    }
  
    def baboonDomainVersion: String = IssuedEnrollment.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IssuedEnrollment.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IssuedEnrollment.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IssuedEnrollment]] = Lazy(IssuedEnrollment_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IssuedEnrollment]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IssuedEnrollment] = LazyInstance.value
  }
}