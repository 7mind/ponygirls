import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class UploadStatus(
    artifactId: String,
    state: ArtifactState,
    chunkBytes: Int,
    files: List[FileProgress]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = UploadStatus.baboonDomainVersion
    override def baboonDomainIdentifier: String = UploadStatus.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = UploadStatus.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = UploadStatus.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = UploadStatus.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = UploadStatus.baboonMinReaderVersions
  }
  
  object UploadStatus {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#UploadStatus"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[UploadStatus] = UploadStatus_JsonCodec.instance
    def codecUeba: BaboonBinCodec[UploadStatus] = UploadStatus_UEBACodec.instance
  }
  
  object UploadStatus_JsonCodec extends BaboonJsonCodec.BaseGenerated[UploadStatus, BaboonJsonCodec[UploadStatus]] {
    def encode(ctx: BaboonCodecContext, value: UploadStatus): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "artifactId" -> Json.fromString(value.artifactId),
        "state" -> ArtifactState_JsonCodec.instance.encode(ctx, value.state),
        "chunkBytes" -> Json.fromInt(value.chunkBytes),
        "files" -> Json.fromValues(value.files.map(e => FileProgress_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, UploadStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            artifactId <- getField(jsonObject, "artifactId").flatMap(v => decodeString(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => ArtifactState_JsonCodec.circeDecoder(v.hcursor))
            chunkBytes <- getField(jsonObject, "chunkBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            files <- getField(jsonObject, "files").flatMap(v => decodeList(FileProgress_JsonCodec.circeDecoder)(v.hcursor))
          } yield UploadStatus(artifactId,state,chunkBytes,files)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to UploadStatus: object expected"))
      }
    }
  
    def baboonDomainVersion: String = UploadStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[UploadStatus]] = Lazy(UploadStatus_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[UploadStatus]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[UploadStatus] = LazyInstance.value
  }
  
  
  object UploadStatus_UEBACodec extends BaboonBinCodec.BaseGenerated[UploadStatus, BaboonBinCodec[UploadStatus]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: UploadStatus): Unit = {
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
              // artifactId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.artifactId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // state: manure.api/:#ArtifactState
              val before = writeMemoryStream.size()
              ArtifactState_UEBACodec.instance.encode(ctx, fakeWriter, value.state)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // chunkBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.chunkBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // files: #lst[manure.api/:#FileProgress]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.files.size)
              value.files.foreach {
                i =>
                  FileProgress_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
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
        BaboonBinTools.writeString(writer, value.artifactId)
        ArtifactState_UEBACodec.instance.encode(ctx, writer, value.state)
        writer.writeInt(value.chunkBytes)
        writer.writeInt(value.files.size)
        value.files.foreach {
          i =>
            FileProgress_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, UploadStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          UploadStatus(
            artifactId = _root_.ponygirls.wire.Ueba.string(wire),
            state = ArtifactState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            chunkBytes = wire.readInt(),
            files = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => FileProgress_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // artifactId: #str
      // files: #lst[manure.api/:#FileProgress]
      2
    }
  
    def baboonDomainVersion: String = UploadStatus.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadStatus.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadStatus.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[UploadStatus]] = Lazy(UploadStatus_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[UploadStatus]] = cachedLazyInstance
    override def instance: BaboonBinCodec[UploadStatus] = LazyInstance.value
  }
}