import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class GatewayRequest(
    owner: String,
    operation: NetworkRequest
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = GatewayRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = GatewayRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = GatewayRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = GatewayRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = GatewayRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = GatewayRequest.baboonMinReaderVersions
  }
  
  object GatewayRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#GatewayRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[GatewayRequest] = GatewayRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[GatewayRequest] = GatewayRequest_UEBACodec.instance
  }
  
  object GatewayRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[GatewayRequest, BaboonJsonCodec[GatewayRequest]] {
    def encode(ctx: BaboonCodecContext, value: GatewayRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "owner" -> Json.fromString(value.owner),
        "operation" -> NetworkRequest_JsonCodec.instance.encode(ctx, value.operation)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GatewayRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            owner <- getField(jsonObject, "owner").flatMap(v => decodeString(v.hcursor))
            operation <- getField(jsonObject, "operation").flatMap(v => NetworkRequest_JsonCodec.circeDecoder(v.hcursor))
          } yield GatewayRequest(owner,operation)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to GatewayRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = GatewayRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GatewayRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GatewayRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GatewayRequest]] = Lazy(GatewayRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[GatewayRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[GatewayRequest] = LazyInstance.value
  }
  
  
  object GatewayRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[GatewayRequest, BaboonBinCodec[GatewayRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GatewayRequest): Unit = {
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
              // owner: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.owner)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // operation: reins.api/:#NetworkRequest
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              NetworkRequest_UEBACodec.instance.encode(ctx, fakeWriter, value.operation)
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
        BaboonBinTools.writeString(writer, value.owner)
        NetworkRequest_UEBACodec.instance.encode(ctx, writer, value.operation)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GatewayRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          GatewayRequest(
            owner = _root_.ponygirls.wire.Ueba.string(wire),
            operation = NetworkRequest_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // owner: #str
      // operation: reins.api/:#NetworkRequest
      2
    }
  
    def baboonDomainVersion: String = GatewayRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GatewayRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GatewayRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GatewayRequest]] = Lazy(GatewayRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[GatewayRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[GatewayRequest] = LazyInstance.value
  }
}