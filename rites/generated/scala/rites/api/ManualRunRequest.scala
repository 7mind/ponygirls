import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.api {
  final case class ManualRunRequest(
    repositoryId: String,
    riteId: String,
    requestId: UUID
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ManualRunRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ManualRunRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ManualRunRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ManualRunRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ManualRunRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ManualRunRequest.baboonMinReaderVersions
  }
  
  object ManualRunRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#ManualRunRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ManualRunRequest] = ManualRunRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ManualRunRequest] = ManualRunRequest_UEBACodec.instance
  }
  
  object ManualRunRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ManualRunRequest, BaboonJsonCodec[ManualRunRequest]] {
    def encode(ctx: BaboonCodecContext, value: ManualRunRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "repositoryId" -> Json.fromString(value.repositoryId),
        "riteId" -> Json.fromString(value.riteId),
        "requestId" -> Json.fromString(value.requestId.toString())
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ManualRunRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            repositoryId <- getField(jsonObject, "repositoryId").flatMap(v => decodeString(v.hcursor))
            riteId <- getField(jsonObject, "riteId").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
          } yield ManualRunRequest(repositoryId,riteId,requestId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ManualRunRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ManualRunRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ManualRunRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ManualRunRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ManualRunRequest]] = Lazy(ManualRunRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ManualRunRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ManualRunRequest] = LazyInstance.value
  }
  
  
  object ManualRunRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ManualRunRequest, BaboonBinCodec[ManualRunRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ManualRunRequest): Unit = {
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
              // repositoryId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.repositoryId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // riteId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.riteId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.repositoryId)
        BaboonBinTools.writeString(writer, value.riteId)
        BaboonBinTools.writeUid(writer, value.requestId)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ManualRunRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ManualRunRequest(
            repositoryId = _root_.ponygirls.wire.Ueba.string(wire),
            riteId = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // repositoryId: #str
      // riteId: #str
      2
    }
  
    def baboonDomainVersion: String = ManualRunRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ManualRunRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ManualRunRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ManualRunRequest]] = Lazy(ManualRunRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ManualRunRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ManualRunRequest] = LazyInstance.value
  }
}