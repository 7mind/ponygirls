import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class SaveRiteRequest(
    repositoryId: String,
    id: String,
    schedule: String,
    promptPath: String,
    modelId: String,
    enabled: Boolean,
    expectedRevision: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SaveRiteRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SaveRiteRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SaveRiteRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SaveRiteRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SaveRiteRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SaveRiteRequest.baboonMinReaderVersions
  }
  
  object SaveRiteRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#SaveRiteRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SaveRiteRequest] = SaveRiteRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SaveRiteRequest] = SaveRiteRequest_UEBACodec.instance
  }
  
  object SaveRiteRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SaveRiteRequest, BaboonJsonCodec[SaveRiteRequest]] {
    def encode(ctx: BaboonCodecContext, value: SaveRiteRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "repositoryId" -> Json.fromString(value.repositoryId),
        "id" -> Json.fromString(value.id),
        "schedule" -> Json.fromString(value.schedule),
        "promptPath" -> Json.fromString(value.promptPath),
        "modelId" -> Json.fromString(value.modelId),
        "enabled" -> Json.fromBoolean(value.enabled),
        "expectedRevision" -> Json.fromInt(value.expectedRevision)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SaveRiteRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            repositoryId <- getField(jsonObject, "repositoryId").flatMap(v => decodeString(v.hcursor))
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            schedule <- getField(jsonObject, "schedule").flatMap(v => decodeString(v.hcursor))
            promptPath <- getField(jsonObject, "promptPath").flatMap(v => decodeString(v.hcursor))
            modelId <- getField(jsonObject, "modelId").flatMap(v => decodeString(v.hcursor))
            enabled <- getField(jsonObject, "enabled").flatMap(v => decodeBoolean(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield SaveRiteRequest(repositoryId,id,schedule,promptPath,modelId,enabled,expectedRevision)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SaveRiteRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SaveRiteRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SaveRiteRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SaveRiteRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SaveRiteRequest]] = Lazy(SaveRiteRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SaveRiteRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SaveRiteRequest] = LazyInstance.value
  }
  
  
  object SaveRiteRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SaveRiteRequest, BaboonBinCodec[SaveRiteRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SaveRiteRequest): Unit = {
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
              // schedule: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.schedule)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // promptPath: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.promptPath)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // modelId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.modelId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // enabled: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.enabled)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.schedule)
        BaboonBinTools.writeString(writer, value.promptPath)
        BaboonBinTools.writeString(writer, value.modelId)
        writer.writeBoolean(value.enabled)
        writer.writeInt(value.expectedRevision)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SaveRiteRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SaveRiteRequest(
            repositoryId = _root_.ponygirls.wire.Ueba.string(wire),
            id = _root_.ponygirls.wire.Ueba.string(wire),
            schedule = _root_.ponygirls.wire.Ueba.string(wire),
            promptPath = _root_.ponygirls.wire.Ueba.string(wire),
            modelId = _root_.ponygirls.wire.Ueba.string(wire),
            enabled = _root_.ponygirls.wire.Ueba.flag(wire),
            expectedRevision = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // repositoryId: #str
      // id: #str
      // schedule: #str
      // promptPath: #str
      // modelId: #str
      5
    }
  
    def baboonDomainVersion: String = SaveRiteRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SaveRiteRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SaveRiteRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SaveRiteRequest]] = Lazy(SaveRiteRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SaveRiteRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SaveRiteRequest] = LazyInstance.value
  }
}