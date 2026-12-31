import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class Artifact(
    artifactId: String,
    name: String,
    kind: ArtifactKind,
    visibility: Visibility,
    state: ArtifactState,
    createdByUser: String,
    createdAt: String,
    expiresAt: Option[String],
    totalBytes: Long,
    fileCount: Int,
    contentUrl: String,
    tags: List[String],
    hostname: Option[String],
    projectPath: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Artifact.baboonDomainVersion
    override def baboonDomainIdentifier: String = Artifact.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Artifact.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Artifact.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Artifact.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Artifact.baboonMinReaderVersions
  }
  
  object Artifact {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#Artifact"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Artifact] = Artifact_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Artifact] = Artifact_UEBACodec.instance
  }
  
  object Artifact_JsonCodec extends BaboonJsonCodec.BaseGenerated[Artifact, BaboonJsonCodec[Artifact]] {
    def encode(ctx: BaboonCodecContext, value: Artifact): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "artifactId" -> Json.fromString(value.artifactId),
        "name" -> Json.fromString(value.name),
        "kind" -> ArtifactKind_JsonCodec.instance.encode(ctx, value.kind),
        "visibility" -> Visibility_JsonCodec.instance.encode(ctx, value.visibility),
        "state" -> ArtifactState_JsonCodec.instance.encode(ctx, value.state),
        "createdByUser" -> Json.fromString(value.createdByUser),
        "createdAt" -> Json.fromString(value.createdAt),
        "expiresAt" -> value.expiresAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "totalBytes" -> Json.fromString(value.totalBytes.toString),
        "fileCount" -> Json.fromInt(value.fileCount),
        "contentUrl" -> Json.fromString(value.contentUrl),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e))),
        "hostname" -> value.hostname.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "projectPath" -> value.projectPath.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Artifact] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            artifactId <- getField(jsonObject, "artifactId").flatMap(v => decodeString(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => ArtifactKind_JsonCodec.circeDecoder(v.hcursor))
            visibility <- getField(jsonObject, "visibility").flatMap(v => Visibility_JsonCodec.circeDecoder(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => ArtifactState_JsonCodec.circeDecoder(v.hcursor))
            createdByUser <- getField(jsonObject, "createdByUser").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            expiresAt <- getField(jsonObject, "expiresAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            totalBytes <- getField(jsonObject, "totalBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            fileCount <- getField(jsonObject, "fileCount").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            contentUrl <- getField(jsonObject, "contentUrl").flatMap(v => decodeString(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
            hostname <- getField(jsonObject, "hostname").flatMap(v => decodeOption(decodeString)(v.hcursor))
            projectPath <- getField(jsonObject, "projectPath").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield Artifact(artifactId,name,kind,visibility,state,createdByUser,createdAt,expiresAt,totalBytes,fileCount,contentUrl,tags,hostname,projectPath)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Artifact: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Artifact.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Artifact.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Artifact.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Artifact]] = Lazy(Artifact_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Artifact]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Artifact] = LazyInstance.value
  }
  
  
  object Artifact_UEBACodec extends BaboonBinCodec.BaseGenerated[Artifact, BaboonBinCodec[Artifact]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Artifact): Unit = {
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
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // kind: manure.api/:#ArtifactKind
              val before = writeMemoryStream.size()
              ArtifactKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // visibility: manure.api/:#Visibility
              val before = writeMemoryStream.size()
              Visibility_UEBACodec.instance.encode(ctx, fakeWriter, value.visibility)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
              // createdByUser: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdByUser)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // createdAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expiresAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.expiresAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.expiresAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // totalBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.totalBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // fileCount: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.fileCount)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // contentUrl: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.contentUrl)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // tags: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tags.size)
              value.tags.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // hostname: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.hostname.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.hostname.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // projectPath: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.projectPath.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.projectPath.get)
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
        BaboonBinTools.writeString(writer, value.name)
        ArtifactKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        Visibility_UEBACodec.instance.encode(ctx, writer, value.visibility)
        ArtifactState_UEBACodec.instance.encode(ctx, writer, value.state)
        BaboonBinTools.writeString(writer, value.createdByUser)
        BaboonBinTools.writeString(writer, value.createdAt)
        if (value.expiresAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.expiresAt.get)
        }
        writer.writeLong(value.totalBytes)
        writer.writeInt(value.fileCount)
        BaboonBinTools.writeString(writer, value.contentUrl)
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        if (value.hostname.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.hostname.get)
        }
        if (value.projectPath.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.projectPath.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Artifact] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Artifact(
            artifactId = _root_.ponygirls.wire.Ueba.string(wire),
            name = _root_.ponygirls.wire.Ueba.string(wire),
            kind = ArtifactKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            visibility = Visibility_UEBACodec.instance.decode(ctx, wire).toTry.get,
            state = ArtifactState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            createdByUser = _root_.ponygirls.wire.Ueba.string(wire),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            expiresAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            totalBytes = wire.readLong(),
            fileCount = wire.readInt(),
            contentUrl = _root_.ponygirls.wire.Ueba.string(wire),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            hostname = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            projectPath = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // artifactId: #str
      // name: #str
      // createdByUser: #str
      // createdAt: #str
      // expiresAt: #opt[#str]
      // contentUrl: #str
      // tags: #lst[#str]
      // hostname: #opt[#str]
      // projectPath: #opt[#str]
      9
    }
  
    def baboonDomainVersion: String = Artifact.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Artifact.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Artifact.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Artifact]] = Lazy(Artifact_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Artifact]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Artifact] = LazyInstance.value
  }
}