import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class SetIndexingRequest(
    choice: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SetIndexingRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SetIndexingRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SetIndexingRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SetIndexingRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SetIndexingRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SetIndexingRequest.baboonMinReaderVersions
  }
  
  object SetIndexingRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#SetIndexingRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SetIndexingRequest] = SetIndexingRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SetIndexingRequest] = SetIndexingRequest_UEBACodec.instance
  }
  
  object SetIndexingRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SetIndexingRequest, BaboonJsonCodec[SetIndexingRequest]] {
    def encode(ctx: BaboonCodecContext, value: SetIndexingRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "choice" -> Json.fromString(value.choice)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SetIndexingRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            choice <- getField(jsonObject, "choice").flatMap(v => decodeString(v.hcursor))
          } yield SetIndexingRequest(choice)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SetIndexingRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SetIndexingRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetIndexingRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetIndexingRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SetIndexingRequest]] = Lazy(SetIndexingRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SetIndexingRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SetIndexingRequest] = LazyInstance.value
  }
  
  
  object SetIndexingRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SetIndexingRequest, BaboonBinCodec[SetIndexingRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SetIndexingRequest): Unit = {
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
              // choice: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.choice)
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
        BaboonBinTools.writeString(writer, value.choice)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SetIndexingRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SetIndexingRequest(
            choice = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // choice: #str
      1
    }
  
    def baboonDomainVersion: String = SetIndexingRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SetIndexingRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SetIndexingRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SetIndexingRequest]] = Lazy(SetIndexingRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SetIndexingRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SetIndexingRequest] = LazyInstance.value
  }
}