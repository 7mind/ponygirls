import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class HistoryRequest(
    key: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = HistoryRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = HistoryRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = HistoryRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = HistoryRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = HistoryRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = HistoryRequest.baboonMinReaderVersions
  }
  
  object HistoryRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#HistoryRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[HistoryRequest] = HistoryRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[HistoryRequest] = HistoryRequest_UEBACodec.instance
  }
  
  object HistoryRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[HistoryRequest, BaboonJsonCodec[HistoryRequest]] {
    def encode(ctx: BaboonCodecContext, value: HistoryRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "key" -> Json.fromString(value.key)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, HistoryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            key <- getField(jsonObject, "key").flatMap(v => decodeString(v.hcursor))
          } yield HistoryRequest(key)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to HistoryRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = HistoryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[HistoryRequest]] = Lazy(HistoryRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[HistoryRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[HistoryRequest] = LazyInstance.value
  }
  
  
  object HistoryRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[HistoryRequest, BaboonBinCodec[HistoryRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: HistoryRequest): Unit = {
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
              // key: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.key)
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
        BaboonBinTools.writeString(writer, value.key)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, HistoryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          HistoryRequest(
            key = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // key: #str
      1
    }
  
    def baboonDomainVersion: String = HistoryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[HistoryRequest]] = Lazy(HistoryRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[HistoryRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[HistoryRequest] = LazyInstance.value
  }
}