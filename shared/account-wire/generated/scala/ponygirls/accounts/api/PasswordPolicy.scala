import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class PasswordPolicy(
    minLength: Int,
    maxLength: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PasswordPolicy.baboonDomainVersion
    override def baboonDomainIdentifier: String = PasswordPolicy.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PasswordPolicy.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PasswordPolicy.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PasswordPolicy.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PasswordPolicy.baboonMinReaderVersions
  }
  
  object PasswordPolicy {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#PasswordPolicy"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PasswordPolicy] = PasswordPolicy_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PasswordPolicy] = PasswordPolicy_UEBACodec.instance
  }
  
  object PasswordPolicy_JsonCodec extends BaboonJsonCodec.BaseGenerated[PasswordPolicy, BaboonJsonCodec[PasswordPolicy]] {
    def encode(ctx: BaboonCodecContext, value: PasswordPolicy): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "minLength" -> Json.fromInt(value.minLength),
        "maxLength" -> Json.fromInt(value.maxLength)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PasswordPolicy] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            minLength <- getField(jsonObject, "minLength").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maxLength <- getField(jsonObject, "maxLength").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield PasswordPolicy(minLength,maxLength)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PasswordPolicy: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PasswordPolicy.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PasswordPolicy.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PasswordPolicy.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PasswordPolicy]] = Lazy(PasswordPolicy_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PasswordPolicy]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PasswordPolicy] = LazyInstance.value
  }
  
  
  object PasswordPolicy_UEBACodec extends BaboonBinCodec.BaseGenerated[PasswordPolicy, BaboonBinCodec[PasswordPolicy]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PasswordPolicy): Unit = {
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
              // minLength: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.minLength)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maxLength: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maxLength)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.minLength)
        writer.writeInt(value.maxLength)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PasswordPolicy] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PasswordPolicy(
            minLength = wire.readInt(),
            maxLength = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = PasswordPolicy.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PasswordPolicy.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PasswordPolicy.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PasswordPolicy]] = Lazy(PasswordPolicy_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PasswordPolicy]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PasswordPolicy] = LazyInstance.value
  }
}