import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class DeleteRiteRequest(
    repositoryId: String,
    id: String,
    expectedRevision: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = DeleteRiteRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = DeleteRiteRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = DeleteRiteRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = DeleteRiteRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = DeleteRiteRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = DeleteRiteRequest.baboonMinReaderVersions
  }
  
  object DeleteRiteRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#DeleteRiteRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[DeleteRiteRequest] = DeleteRiteRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[DeleteRiteRequest] = DeleteRiteRequest_UEBACodec.instance
  }
  
  object DeleteRiteRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[DeleteRiteRequest, BaboonJsonCodec[DeleteRiteRequest]] {
    def encode(ctx: BaboonCodecContext, value: DeleteRiteRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "repositoryId" -> Json.fromString(value.repositoryId),
        "id" -> Json.fromString(value.id),
        "expectedRevision" -> Json.fromInt(value.expectedRevision)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DeleteRiteRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            repositoryId <- getField(jsonObject, "repositoryId").flatMap(v => decodeString(v.hcursor))
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield DeleteRiteRequest(repositoryId,id,expectedRevision)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to DeleteRiteRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = DeleteRiteRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DeleteRiteRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DeleteRiteRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DeleteRiteRequest]] = Lazy(DeleteRiteRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DeleteRiteRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DeleteRiteRequest] = LazyInstance.value
  }
  
  
  object DeleteRiteRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[DeleteRiteRequest, BaboonBinCodec[DeleteRiteRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DeleteRiteRequest): Unit = {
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
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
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
        BaboonBinTools.writeString(writer, value.id)
        writer.writeInt(value.expectedRevision)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DeleteRiteRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          DeleteRiteRequest(
            repositoryId = _root_.ponygirls.wire.Ueba.string(wire),
            id = _root_.ponygirls.wire.Ueba.string(wire),
            expectedRevision = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // repositoryId: #str
      // id: #str
      2
    }
  
    def baboonDomainVersion: String = DeleteRiteRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DeleteRiteRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DeleteRiteRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DeleteRiteRequest]] = Lazy(DeleteRiteRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DeleteRiteRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DeleteRiteRequest] = LazyInstance.value
  }
}