import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class TotpPolicy(
    algorithm: String,
    digits: Int,
    period: Int,
    secretBytes: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = TotpPolicy.baboonDomainVersion
    override def baboonDomainIdentifier: String = TotpPolicy.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = TotpPolicy.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = TotpPolicy.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = TotpPolicy.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = TotpPolicy.baboonMinReaderVersions
  }
  
  object TotpPolicy {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#TotpPolicy"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[TotpPolicy] = TotpPolicy_JsonCodec.instance
    def codecUeba: BaboonBinCodec[TotpPolicy] = TotpPolicy_UEBACodec.instance
  }
  
  object TotpPolicy_JsonCodec extends BaboonJsonCodec.BaseGenerated[TotpPolicy, BaboonJsonCodec[TotpPolicy]] {
    def encode(ctx: BaboonCodecContext, value: TotpPolicy): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "algorithm" -> Json.fromString(value.algorithm),
        "digits" -> Json.fromInt(value.digits),
        "period" -> Json.fromInt(value.period),
        "secretBytes" -> Json.fromInt(value.secretBytes)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, TotpPolicy] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            algorithm <- getField(jsonObject, "algorithm").flatMap(v => decodeString(v.hcursor))
            digits <- getField(jsonObject, "digits").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            period <- getField(jsonObject, "period").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            secretBytes <- getField(jsonObject, "secretBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield TotpPolicy(algorithm,digits,period,secretBytes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to TotpPolicy: object expected"))
      }
    }
  
    def baboonDomainVersion: String = TotpPolicy.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TotpPolicy.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TotpPolicy.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[TotpPolicy]] = Lazy(TotpPolicy_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[TotpPolicy]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[TotpPolicy] = LazyInstance.value
  }
  
  
  object TotpPolicy_UEBACodec extends BaboonBinCodec.BaseGenerated[TotpPolicy, BaboonBinCodec[TotpPolicy]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: TotpPolicy): Unit = {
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
              // algorithm: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.algorithm)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // digits: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.digits)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // period: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.period)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // secretBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.secretBytes)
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
        BaboonBinTools.writeString(writer, value.algorithm)
        writer.writeInt(value.digits)
        writer.writeInt(value.period)
        writer.writeInt(value.secretBytes)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, TotpPolicy] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          TotpPolicy(
            algorithm = _root_.ponygirls.wire.Ueba.string(wire),
            digits = wire.readInt(),
            period = wire.readInt(),
            secretBytes = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // algorithm: #str
      1
    }
  
    def baboonDomainVersion: String = TotpPolicy.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TotpPolicy.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TotpPolicy.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[TotpPolicy]] = Lazy(TotpPolicy_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[TotpPolicy]] = cachedLazyInstance
    override def instance: BaboonBinCodec[TotpPolicy] = LazyInstance.value
  }
}