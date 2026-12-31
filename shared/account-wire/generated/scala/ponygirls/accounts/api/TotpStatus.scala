import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class TotpStatus(
    required: Boolean,
    state: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = TotpStatus.baboonDomainVersion
    override def baboonDomainIdentifier: String = TotpStatus.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = TotpStatus.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = TotpStatus.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = TotpStatus.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = TotpStatus.baboonMinReaderVersions
  }
  
  object TotpStatus {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#TotpStatus"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[TotpStatus] = TotpStatus_JsonCodec.instance
    def codecUeba: BaboonBinCodec[TotpStatus] = TotpStatus_UEBACodec.instance
  }
  
  object TotpStatus_JsonCodec extends BaboonJsonCodec.BaseGenerated[TotpStatus, BaboonJsonCodec[TotpStatus]] {
    def encode(ctx: BaboonCodecContext, value: TotpStatus): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "required" -> Json.fromBoolean(value.required),
        "state" -> Json.fromString(value.state)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, TotpStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            required <- getField(jsonObject, "required").flatMap(v => decodeBoolean(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => decodeString(v.hcursor))
          } yield TotpStatus(required,state)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to TotpStatus: object expected"))
      }
    }
  
    def baboonDomainVersion: String = TotpStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TotpStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TotpStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[TotpStatus]] = Lazy(TotpStatus_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[TotpStatus]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[TotpStatus] = LazyInstance.value
  }
  
  
  object TotpStatus_UEBACodec extends BaboonBinCodec.BaseGenerated[TotpStatus, BaboonBinCodec[TotpStatus]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: TotpStatus): Unit = {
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
              // required: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.required)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // state: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.state)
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
        writer.writeBoolean(value.required)
        BaboonBinTools.writeString(writer, value.state)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, TotpStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          TotpStatus(
            required = _root_.ponygirls.wire.Ueba.flag(wire),
            state = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // state: #str
      1
    }
  
    def baboonDomainVersion: String = TotpStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = TotpStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = TotpStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[TotpStatus]] = Lazy(TotpStatus_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[TotpStatus]] = cachedLazyInstance
    override def instance: BaboonBinCodec[TotpStatus] = LazyInstance.value
  }
}