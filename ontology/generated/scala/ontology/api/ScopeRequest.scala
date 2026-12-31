import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ScopeRequest(
    scope: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ScopeRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ScopeRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ScopeRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ScopeRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ScopeRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ScopeRequest.baboonMinReaderVersions
  }
  
  object ScopeRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ScopeRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ScopeRequest] = ScopeRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ScopeRequest] = ScopeRequest_UEBACodec.instance
  }
  
  object ScopeRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ScopeRequest, BaboonJsonCodec[ScopeRequest]] {
    def encode(ctx: BaboonCodecContext, value: ScopeRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ScopeRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
          } yield ScopeRequest(scope)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ScopeRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ScopeRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ScopeRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ScopeRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ScopeRequest]] = Lazy(ScopeRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ScopeRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ScopeRequest] = LazyInstance.value
  }
  
  
  object ScopeRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ScopeRequest, BaboonBinCodec[ScopeRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ScopeRequest): Unit = {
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
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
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
        BaboonBinTools.writeString(writer, value.scope)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ScopeRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ScopeRequest(
            scope = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      1
    }
  
    def baboonDomainVersion: String = ScopeRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ScopeRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ScopeRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ScopeRequest]] = Lazy(ScopeRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ScopeRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ScopeRequest] = LazyInstance.value
  }
}