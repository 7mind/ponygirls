import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.api {
  final case class SaveRepositoryRequest(
    id: String,
    forge: ForgeKind,
    host: String,
    project: String,
    baseBranch: String,
    credentialId: UUID,
    expectedRevision: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SaveRepositoryRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SaveRepositoryRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SaveRepositoryRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SaveRepositoryRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SaveRepositoryRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SaveRepositoryRequest.baboonMinReaderVersions
  }
  
  object SaveRepositoryRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#SaveRepositoryRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SaveRepositoryRequest] = SaveRepositoryRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SaveRepositoryRequest] = SaveRepositoryRequest_UEBACodec.instance
  }
  
  object SaveRepositoryRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SaveRepositoryRequest, BaboonJsonCodec[SaveRepositoryRequest]] {
    def encode(ctx: BaboonCodecContext, value: SaveRepositoryRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "forge" -> ForgeKind_JsonCodec.instance.encode(ctx, value.forge),
        "host" -> Json.fromString(value.host),
        "project" -> Json.fromString(value.project),
        "baseBranch" -> Json.fromString(value.baseBranch),
        "credentialId" -> Json.fromString(value.credentialId.toString()),
        "expectedRevision" -> Json.fromInt(value.expectedRevision)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SaveRepositoryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            forge <- getField(jsonObject, "forge").flatMap(v => ForgeKind_JsonCodec.circeDecoder(v.hcursor))
            host <- getField(jsonObject, "host").flatMap(v => decodeString(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeString(v.hcursor))
            baseBranch <- getField(jsonObject, "baseBranch").flatMap(v => decodeString(v.hcursor))
            credentialId <- getField(jsonObject, "credentialId").flatMap(v => decodeUUID(v.hcursor))
            expectedRevision <- getField(jsonObject, "expectedRevision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield SaveRepositoryRequest(id,forge,host,project,baseBranch,credentialId,expectedRevision)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SaveRepositoryRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SaveRepositoryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SaveRepositoryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SaveRepositoryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SaveRepositoryRequest]] = Lazy(SaveRepositoryRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SaveRepositoryRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SaveRepositoryRequest] = LazyInstance.value
  }
  
  
  object SaveRepositoryRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SaveRepositoryRequest, BaboonBinCodec[SaveRepositoryRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SaveRepositoryRequest): Unit = {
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
              // forge: rites.api/:#ForgeKind
              val before = writeMemoryStream.size()
              ForgeKind_UEBACodec.instance.encode(ctx, fakeWriter, value.forge)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // host: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.host)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // project: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.project)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // baseBranch: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.baseBranch)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // credentialId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.credentialId)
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
        BaboonBinTools.writeString(writer, value.id)
        ForgeKind_UEBACodec.instance.encode(ctx, writer, value.forge)
        BaboonBinTools.writeString(writer, value.host)
        BaboonBinTools.writeString(writer, value.project)
        BaboonBinTools.writeString(writer, value.baseBranch)
        BaboonBinTools.writeUid(writer, value.credentialId)
        writer.writeInt(value.expectedRevision)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SaveRepositoryRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SaveRepositoryRequest(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            forge = ForgeKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            host = _root_.ponygirls.wire.Ueba.string(wire),
            project = _root_.ponygirls.wire.Ueba.string(wire),
            baseBranch = _root_.ponygirls.wire.Ueba.string(wire),
            credentialId = BaboonBinTools.readUid(wire),
            expectedRevision = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // host: #str
      // project: #str
      // baseBranch: #str
      4
    }
  
    def baboonDomainVersion: String = SaveRepositoryRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SaveRepositoryRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SaveRepositoryRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SaveRepositoryRequest]] = Lazy(SaveRepositoryRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SaveRepositoryRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SaveRepositoryRequest] = LazyInstance.value
  }
}