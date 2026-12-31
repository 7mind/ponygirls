import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class UsernamePolicy(
    pattern: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = UsernamePolicy.baboonDomainVersion
    override def baboonDomainIdentifier: String = UsernamePolicy.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = UsernamePolicy.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = UsernamePolicy.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = UsernamePolicy.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = UsernamePolicy.baboonMinReaderVersions
  }
  
  object UsernamePolicy {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#UsernamePolicy"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[UsernamePolicy] = UsernamePolicy_JsonCodec.instance
    def codecUeba: BaboonBinCodec[UsernamePolicy] = UsernamePolicy_UEBACodec.instance
  }
  
  object UsernamePolicy_JsonCodec extends BaboonJsonCodec.BaseGenerated[UsernamePolicy, BaboonJsonCodec[UsernamePolicy]] {
    def encode(ctx: BaboonCodecContext, value: UsernamePolicy): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "pattern" -> Json.fromString(value.pattern)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, UsernamePolicy] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            pattern <- getField(jsonObject, "pattern").flatMap(v => decodeString(v.hcursor))
          } yield UsernamePolicy(pattern)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to UsernamePolicy: object expected"))
      }
    }
  
    def baboonDomainVersion: String = UsernamePolicy.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UsernamePolicy.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UsernamePolicy.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[UsernamePolicy]] = Lazy(UsernamePolicy_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[UsernamePolicy]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[UsernamePolicy] = LazyInstance.value
  }
  
  
  object UsernamePolicy_UEBACodec extends BaboonBinCodec.BaseGenerated[UsernamePolicy, BaboonBinCodec[UsernamePolicy]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: UsernamePolicy): Unit = {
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
              // pattern: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.pattern)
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
        BaboonBinTools.writeString(writer, value.pattern)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, UsernamePolicy] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          UsernamePolicy(
            pattern = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // pattern: #str
      1
    }
  
    def baboonDomainVersion: String = UsernamePolicy.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UsernamePolicy.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UsernamePolicy.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[UsernamePolicy]] = Lazy(UsernamePolicy_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[UsernamePolicy]] = cachedLazyInstance
    override def instance: BaboonBinCodec[UsernamePolicy] = LazyInstance.value
  }
}