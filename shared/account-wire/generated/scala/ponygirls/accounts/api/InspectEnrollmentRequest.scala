import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class InspectEnrollmentRequest(
    code: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = InspectEnrollmentRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = InspectEnrollmentRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = InspectEnrollmentRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = InspectEnrollmentRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = InspectEnrollmentRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = InspectEnrollmentRequest.baboonMinReaderVersions
  }
  
  object InspectEnrollmentRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#InspectEnrollmentRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[InspectEnrollmentRequest] = InspectEnrollmentRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[InspectEnrollmentRequest] = InspectEnrollmentRequest_UEBACodec.instance
  }
  
  object InspectEnrollmentRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[InspectEnrollmentRequest, BaboonJsonCodec[InspectEnrollmentRequest]] {
    def encode(ctx: BaboonCodecContext, value: InspectEnrollmentRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "code" -> Json.fromString(value.code)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, InspectEnrollmentRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            code <- getField(jsonObject, "code").flatMap(v => decodeString(v.hcursor))
          } yield InspectEnrollmentRequest(code)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to InspectEnrollmentRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = InspectEnrollmentRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InspectEnrollmentRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InspectEnrollmentRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[InspectEnrollmentRequest]] = Lazy(InspectEnrollmentRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[InspectEnrollmentRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[InspectEnrollmentRequest] = LazyInstance.value
  }
  
  
  object InspectEnrollmentRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[InspectEnrollmentRequest, BaboonBinCodec[InspectEnrollmentRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: InspectEnrollmentRequest): Unit = {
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
        BaboonBinTools.writeString(writer, value.code)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, InspectEnrollmentRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          InspectEnrollmentRequest(
            code = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // code: #str
      1
    }
  
    def baboonDomainVersion: String = InspectEnrollmentRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InspectEnrollmentRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InspectEnrollmentRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[InspectEnrollmentRequest]] = Lazy(InspectEnrollmentRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[InspectEnrollmentRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[InspectEnrollmentRequest] = LazyInstance.value
  }
}