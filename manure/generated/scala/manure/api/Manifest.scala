import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class Manifest(
    artifactId: String,
    state: ArtifactState,
    files: List[ManifestEntry]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Manifest.baboonDomainVersion
    override def baboonDomainIdentifier: String = Manifest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Manifest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Manifest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Manifest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Manifest.baboonMinReaderVersions
  }
  
  object Manifest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#Manifest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Manifest] = Manifest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Manifest] = Manifest_UEBACodec.instance
  }
  
  object Manifest_JsonCodec extends BaboonJsonCodec.BaseGenerated[Manifest, BaboonJsonCodec[Manifest]] {
    def encode(ctx: BaboonCodecContext, value: Manifest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "artifactId" -> Json.fromString(value.artifactId),
        "state" -> ArtifactState_JsonCodec.instance.encode(ctx, value.state),
        "files" -> Json.fromValues(value.files.map(e => ManifestEntry_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Manifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            artifactId <- getField(jsonObject, "artifactId").flatMap(v => decodeString(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => ArtifactState_JsonCodec.circeDecoder(v.hcursor))
            files <- getField(jsonObject, "files").flatMap(v => decodeList(ManifestEntry_JsonCodec.circeDecoder)(v.hcursor))
          } yield Manifest(artifactId,state,files)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Manifest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Manifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Manifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Manifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Manifest]] = Lazy(Manifest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Manifest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Manifest] = LazyInstance.value
  }
  
  
  object Manifest_UEBACodec extends BaboonBinCodec.BaseGenerated[Manifest, BaboonBinCodec[Manifest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Manifest): Unit = {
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
              // files: #lst[manure.api/:#ManifestEntry]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.files.size)
              value.files.foreach {
                i =>
                  ManifestEntry_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.files.size)
        value.files.foreach {
          i =>
            ManifestEntry_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Manifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Manifest(
            artifactId = _root_.ponygirls.wire.Ueba.string(wire),
            state = ArtifactState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            files = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ManifestEntry_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // artifactId: #str
      // files: #lst[manure.api/:#ManifestEntry]
      2
    }
  
    def baboonDomainVersion: String = Manifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Manifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Manifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Manifest]] = Lazy(Manifest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Manifest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Manifest] = LazyInstance.value
  }
}