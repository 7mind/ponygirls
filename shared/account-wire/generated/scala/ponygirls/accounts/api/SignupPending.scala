import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SignupPending(
    status: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SignupPending.baboonDomainVersion
    override def baboonDomainIdentifier: String = SignupPending.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SignupPending.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SignupPending.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SignupPending.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SignupPending.baboonMinReaderVersions
  }
  
  object SignupPending {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SignupPending"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SignupPending] = SignupPending_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SignupPending] = SignupPending_UEBACodec.instance
  }
  
  object SignupPending_JsonCodec extends BaboonJsonCodec.BaseGenerated[SignupPending, BaboonJsonCodec[SignupPending]] {
    def encode(ctx: BaboonCodecContext, value: SignupPending): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "status" -> Json.fromString(value.status)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SignupPending] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            status <- getField(jsonObject, "status").flatMap(v => decodeString(v.hcursor))
          } yield SignupPending(status)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SignupPending: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SignupPending.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignupPending.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignupPending.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SignupPending]] = Lazy(SignupPending_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SignupPending]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SignupPending] = LazyInstance.value
  }
  
  
  object SignupPending_UEBACodec extends BaboonBinCodec.BaseGenerated[SignupPending, BaboonBinCodec[SignupPending]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SignupPending): Unit = {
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
              // status: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.status)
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
        BaboonBinTools.writeString(writer, value.status)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SignupPending] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SignupPending(
            status = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // status: #str
      1
    }
  
    def baboonDomainVersion: String = SignupPending.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignupPending.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignupPending.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SignupPending]] = Lazy(SignupPending_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SignupPending]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SignupPending] = LazyInstance.value
  }
}