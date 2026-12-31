import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SignInStarted(
    location: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SignInStarted.baboonDomainVersion
    override def baboonDomainIdentifier: String = SignInStarted.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SignInStarted.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SignInStarted.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SignInStarted.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SignInStarted.baboonMinReaderVersions
  }
  
  object SignInStarted {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SignInStarted"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SignInStarted] = SignInStarted_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SignInStarted] = SignInStarted_UEBACodec.instance
  }
  
  object SignInStarted_JsonCodec extends BaboonJsonCodec.BaseGenerated[SignInStarted, BaboonJsonCodec[SignInStarted]] {
    def encode(ctx: BaboonCodecContext, value: SignInStarted): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "location" -> Json.fromString(value.location)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SignInStarted] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            location <- getField(jsonObject, "location").flatMap(v => decodeString(v.hcursor))
          } yield SignInStarted(location)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SignInStarted: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SignInStarted.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignInStarted.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignInStarted.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SignInStarted]] = Lazy(SignInStarted_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SignInStarted]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SignInStarted] = LazyInstance.value
  }
  
  
  object SignInStarted_UEBACodec extends BaboonBinCodec.BaseGenerated[SignInStarted, BaboonBinCodec[SignInStarted]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SignInStarted): Unit = {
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
              // location: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.location)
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
        BaboonBinTools.writeString(writer, value.location)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SignInStarted] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SignInStarted(
            location = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // location: #str
      1
    }
  
    def baboonDomainVersion: String = SignInStarted.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignInStarted.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignInStarted.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SignInStarted]] = Lazy(SignInStarted_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SignInStarted]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SignInStarted] = LazyInstance.value
  }
}