import scala.util.Try
import io.circe.Decoder.decodeUUID
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.api {
  final case class DeleteCredentialRequest(
    id: UUID,
    expectedRevision: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = DeleteCredentialRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = DeleteCredentialRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = DeleteCredentialRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = DeleteCredentialRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = DeleteCredentialRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = DeleteCredentialRequest.baboonMinReaderVersions
  }
  
  object DeleteCredentialRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#DeleteCredentialRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[DeleteCredentialRequest] = DeleteCredentialRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[DeleteCredentialRequest] = DeleteCredentialRequest_UEBACodec.instance
  }
  
  object DeleteCredentialRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[DeleteCredentialRequest, BaboonJsonCodec[DeleteCredentialRequest]] {
    def encode(ctx: BaboonCodecContext, value: DeleteCredentialRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "expectedRevision" -> Json.fromInt(value.expectedRevision)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DeleteCredentialRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield DeleteCredentialRequest(id,expectedRevision)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to DeleteCredentialRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = DeleteCredentialRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DeleteCredentialRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DeleteCredentialRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DeleteCredentialRequest]] = Lazy(DeleteCredentialRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DeleteCredentialRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DeleteCredentialRequest] = LazyInstance.value
  }
  
  
  object DeleteCredentialRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[DeleteCredentialRequest, BaboonBinCodec[DeleteCredentialRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DeleteCredentialRequest): Unit = {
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
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.id)
        writer.writeInt(value.expectedRevision)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DeleteCredentialRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          DeleteCredentialRequest(
            id = BaboonBinTools.readUid(wire),
            expectedRevision = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = DeleteCredentialRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DeleteCredentialRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DeleteCredentialRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DeleteCredentialRequest]] = Lazy(DeleteCredentialRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DeleteCredentialRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DeleteCredentialRequest] = LazyInstance.value
  }
}