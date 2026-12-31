import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SignupActive(
    status: String,
    user: User
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SignupActive.baboonDomainVersion
    override def baboonDomainIdentifier: String = SignupActive.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SignupActive.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SignupActive.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SignupActive.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SignupActive.baboonMinReaderVersions
  }
  
  object SignupActive {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SignupActive"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SignupActive] = SignupActive_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SignupActive] = SignupActive_UEBACodec.instance
  }
  
  object SignupActive_JsonCodec extends BaboonJsonCodec.BaseGenerated[SignupActive, BaboonJsonCodec[SignupActive]] {
    def encode(ctx: BaboonCodecContext, value: SignupActive): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "status" -> Json.fromString(value.status),
        "user" -> User_JsonCodec.instance.encode(ctx, value.user)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SignupActive] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            status <- getField(jsonObject, "status").flatMap(v => decodeString(v.hcursor))
            user <- getField(jsonObject, "user").flatMap(v => User_JsonCodec.circeDecoder(v.hcursor))
          } yield SignupActive(status,user)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SignupActive: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SignupActive.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignupActive.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignupActive.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SignupActive]] = Lazy(SignupActive_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SignupActive]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SignupActive] = LazyInstance.value
  }
  
  
  object SignupActive_UEBACodec extends BaboonBinCodec.BaseGenerated[SignupActive, BaboonBinCodec[SignupActive]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SignupActive): Unit = {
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
            {
              // user: ponygirls.accounts.api/:#User
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              User_UEBACodec.instance.encode(ctx, fakeWriter, value.user)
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
        User_UEBACodec.instance.encode(ctx, writer, value.user)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SignupActive] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SignupActive(
            status = _root_.ponygirls.wire.Ueba.string(wire),
            user = User_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // status: #str
      // user: ponygirls.accounts.api/:#User
      2
    }
  
    def baboonDomainVersion: String = SignupActive.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignupActive.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignupActive.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SignupActive]] = Lazy(SignupActive_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SignupActive]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SignupActive] = LazyInstance.value
  }
}