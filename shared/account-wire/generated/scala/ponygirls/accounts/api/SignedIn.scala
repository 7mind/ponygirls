import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SignedIn(
    user: User
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SignedIn.baboonDomainVersion
    override def baboonDomainIdentifier: String = SignedIn.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SignedIn.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SignedIn.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SignedIn.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SignedIn.baboonMinReaderVersions
  }
  
  object SignedIn {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SignedIn"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SignedIn] = SignedIn_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SignedIn] = SignedIn_UEBACodec.instance
  }
  
  object SignedIn_JsonCodec extends BaboonJsonCodec.BaseGenerated[SignedIn, BaboonJsonCodec[SignedIn]] {
    def encode(ctx: BaboonCodecContext, value: SignedIn): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "user" -> User_JsonCodec.instance.encode(ctx, value.user)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SignedIn] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            user <- getField(jsonObject, "user").flatMap(v => User_JsonCodec.circeDecoder(v.hcursor))
          } yield SignedIn(user)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SignedIn: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SignedIn.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignedIn.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignedIn.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SignedIn]] = Lazy(SignedIn_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SignedIn]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SignedIn] = LazyInstance.value
  }
  
  
  object SignedIn_UEBACodec extends BaboonBinCodec.BaseGenerated[SignedIn, BaboonBinCodec[SignedIn]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SignedIn): Unit = {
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
        User_UEBACodec.instance.encode(ctx, writer, value.user)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SignedIn] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SignedIn(
            user = User_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // user: ponygirls.accounts.api/:#User
      1
    }
  
    def baboonDomainVersion: String = SignedIn.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SignedIn.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SignedIn.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SignedIn]] = Lazy(SignedIn_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SignedIn]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SignedIn] = LazyInstance.value
  }
}