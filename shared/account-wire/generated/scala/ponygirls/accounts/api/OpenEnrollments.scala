import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class OpenEnrollments(
    enrollments: List[Enrollment]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = OpenEnrollments.baboonDomainVersion
    override def baboonDomainIdentifier: String = OpenEnrollments.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = OpenEnrollments.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = OpenEnrollments.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = OpenEnrollments.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = OpenEnrollments.baboonMinReaderVersions
  }
  
  object OpenEnrollments {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#OpenEnrollments"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[OpenEnrollments] = OpenEnrollments_JsonCodec.instance
    def codecUeba: BaboonBinCodec[OpenEnrollments] = OpenEnrollments_UEBACodec.instance
  }
  
  object OpenEnrollments_JsonCodec extends BaboonJsonCodec.BaseGenerated[OpenEnrollments, BaboonJsonCodec[OpenEnrollments]] {
    def encode(ctx: BaboonCodecContext, value: OpenEnrollments): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "enrollments" -> Json.fromValues(value.enrollments.map(e => Enrollment_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, OpenEnrollments] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            enrollments <- getField(jsonObject, "enrollments").flatMap(v => decodeList(Enrollment_JsonCodec.circeDecoder)(v.hcursor))
          } yield OpenEnrollments(enrollments)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to OpenEnrollments: object expected"))
      }
    }
  
    def baboonDomainVersion: String = OpenEnrollments.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OpenEnrollments.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OpenEnrollments.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[OpenEnrollments]] = Lazy(OpenEnrollments_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[OpenEnrollments]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[OpenEnrollments] = LazyInstance.value
  }
  
  
  object OpenEnrollments_UEBACodec extends BaboonBinCodec.BaseGenerated[OpenEnrollments, BaboonBinCodec[OpenEnrollments]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: OpenEnrollments): Unit = {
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
              // enrollments: #lst[ponygirls.accounts.api/:#Enrollment]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.enrollments.size)
              value.enrollments.foreach {
                i =>
                  Enrollment_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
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
        writer.writeInt(value.enrollments.size)
        value.enrollments.foreach {
          i =>
            Enrollment_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, OpenEnrollments] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          OpenEnrollments(
            enrollments = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Enrollment_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // enrollments: #lst[ponygirls.accounts.api/:#Enrollment]
      1
    }
  
    def baboonDomainVersion: String = OpenEnrollments.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OpenEnrollments.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OpenEnrollments.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[OpenEnrollments]] = Lazy(OpenEnrollments_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[OpenEnrollments]] = cachedLazyInstance
    override def instance: BaboonBinCodec[OpenEnrollments] = LazyInstance.value
  }
}