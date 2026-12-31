import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CurationAuditPayload(
    encoding: String,
    content: String,
    digest: String,
    bytes: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationAuditPayload.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationAuditPayload.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationAuditPayload.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationAuditPayload.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationAuditPayload.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationAuditPayload.baboonMinReaderVersions
  }
  
  object CurationAuditPayload {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationAuditPayload"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationAuditPayload] = CurationAuditPayload_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationAuditPayload] = CurationAuditPayload_UEBACodec.instance
  }
  
  object CurationAuditPayload_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationAuditPayload, BaboonJsonCodec[CurationAuditPayload]] {
    def encode(ctx: BaboonCodecContext, value: CurationAuditPayload): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "encoding" -> Json.fromString(value.encoding),
        "content" -> Json.fromString(value.content),
        "digest" -> Json.fromString(value.digest),
        "bytes" -> Json.fromString(value.bytes.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationAuditPayload] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            encoding <- getField(jsonObject, "encoding").flatMap(v => decodeString(v.hcursor))
            content <- getField(jsonObject, "content").flatMap(v => decodeString(v.hcursor))
            digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
            bytes <- getField(jsonObject, "bytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield CurationAuditPayload(encoding,content,digest,bytes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationAuditPayload: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationAuditPayload.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationAuditPayload.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationAuditPayload.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationAuditPayload]] = Lazy(CurationAuditPayload_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationAuditPayload]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationAuditPayload] = LazyInstance.value
  }
  
  
  object CurationAuditPayload_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationAuditPayload, BaboonBinCodec[CurationAuditPayload]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationAuditPayload): Unit = {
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
              // encoding: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.encoding)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // content: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.content)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // digest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.digest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // bytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.bytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.encoding)
        BaboonBinTools.writeString(writer, value.content)
        BaboonBinTools.writeString(writer, value.digest)
        writer.writeLong(value.bytes)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationAuditPayload] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationAuditPayload(
            encoding = _root_.ponygirls.wire.Ueba.string(wire),
            content = _root_.ponygirls.wire.Ueba.string(wire),
            digest = _root_.ponygirls.wire.Ueba.string(wire),
            bytes = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // encoding: #str
      // content: #str
      // digest: #str
      3
    }
  
    def baboonDomainVersion: String = CurationAuditPayload.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationAuditPayload.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationAuditPayload.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationAuditPayload]] = Lazy(CurationAuditPayload_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationAuditPayload]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationAuditPayload] = LazyInstance.value
  }
}