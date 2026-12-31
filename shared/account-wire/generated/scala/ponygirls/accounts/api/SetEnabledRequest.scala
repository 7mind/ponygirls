import scala.util.Try
import io.circe.Decoder.decodeBoolean
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SetEnabledRequest(
    enabled: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SetEnabledRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SetEnabledRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SetEnabledRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SetEnabledRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SetEnabledRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SetEnabledRequest.baboonMinReaderVersions
  }
  
  object SetEnabledRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SetEnabledRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SetEnabledRequest] = SetEnabledRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SetEnabledRequest] = SetEnabledRequest_UEBACodec.instance
  }
  
  object SetEnabledRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SetEnabledRequest, BaboonJsonCodec[SetEnabledRequest]] {
    def encode(ctx: BaboonCodecContext, value: SetEnabledRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "enabled" -> Json.fromBoolean(value.enabled)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SetEnabledRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            enabled <- getField(jsonObject, "enabled").flatMap(v => decodeBoolean(v.hcursor))
          } yield SetEnabledRequest(enabled)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SetEnabledRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SetEnabledRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetEnabledRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetEnabledRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SetEnabledRequest]] = Lazy(SetEnabledRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SetEnabledRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SetEnabledRequest] = LazyInstance.value
  }
  
  
  object SetEnabledRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SetEnabledRequest, BaboonBinCodec[SetEnabledRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SetEnabledRequest): Unit = {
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
              // enabled: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.enabled)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        writer.writeBoolean(value.enabled)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SetEnabledRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SetEnabledRequest(
            enabled = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = SetEnabledRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetEnabledRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetEnabledRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SetEnabledRequest]] = Lazy(SetEnabledRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SetEnabledRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SetEnabledRequest] = LazyInstance.value
  }
}