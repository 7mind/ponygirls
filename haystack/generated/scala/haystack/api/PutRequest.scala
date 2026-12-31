import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package haystack.api {
  final case class PutRequest(
    key: String,
    document: DocumentPayload,
    expectedRevision: Int,
    requestId: UUID
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PutRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = PutRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PutRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PutRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PutRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PutRequest.baboonMinReaderVersions
  }
  
  object PutRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#PutRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PutRequest] = PutRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PutRequest] = PutRequest_UEBACodec.instance
  }
  
  object PutRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[PutRequest, BaboonJsonCodec[PutRequest]] {
    def encode(ctx: BaboonCodecContext, value: PutRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "key" -> Json.fromString(value.key),
        "document" -> DocumentPayload_JsonCodec.instance.encode(ctx, value.document),
        "expectedRevision" -> Json.fromInt(value.expectedRevision),
        "requestId" -> Json.fromString(value.requestId.toString())
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PutRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            key <- getField(jsonObject, "key").flatMap(v => decodeString(v.hcursor))
            document <- getField(jsonObject, "document").flatMap(v => DocumentPayload_JsonCodec.circeDecoder(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
          } yield PutRequest(key,document,expectedRevision,requestId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PutRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PutRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PutRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PutRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PutRequest]] = Lazy(PutRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PutRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PutRequest] = LazyInstance.value
  }
  
  
  object PutRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[PutRequest, BaboonBinCodec[PutRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PutRequest): Unit = {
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
            {
              // document: haystack.api/:#DocumentPayload
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              DocumentPayload_UEBACodec.instance.encode(ctx, fakeWriter, value.document)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expectedRevision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.expectedRevision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
        DocumentPayload_UEBACodec.instance.encode(ctx, writer, value.document)
        writer.writeInt(value.expectedRevision)
        BaboonBinTools.writeUid(writer, value.requestId)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PutRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PutRequest(
            key = _root_.ponygirls.wire.Ueba.string(wire),
            document = DocumentPayload_UEBACodec.instance.decode(ctx, wire).toTry.get,
            expectedRevision = wire.readInt(),
            requestId = BaboonBinTools.readUid(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // key: #str
      // document: haystack.api/:#DocumentPayload
      2
    }
  
    def baboonDomainVersion: String = PutRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PutRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PutRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PutRequest]] = Lazy(PutRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PutRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PutRequest] = LazyInstance.value
  }
}