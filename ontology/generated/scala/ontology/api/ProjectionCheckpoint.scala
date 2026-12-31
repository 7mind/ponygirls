import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ProjectionCheckpoint(
    instance: ProjectionInstance,
    scope: String,
    generation: Long,
    digest: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionCheckpoint.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionCheckpoint.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionCheckpoint.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionCheckpoint.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionCheckpoint.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionCheckpoint.baboonMinReaderVersions
  }
  
  object ProjectionCheckpoint {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionCheckpoint"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionCheckpoint] = ProjectionCheckpoint_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionCheckpoint] = ProjectionCheckpoint_UEBACodec.instance
  }
  
  object ProjectionCheckpoint_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionCheckpoint, BaboonJsonCodec[ProjectionCheckpoint]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionCheckpoint): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "instance" -> ProjectionInstance_JsonCodec.instance.encode(ctx, value.instance),
        "scope" -> Json.fromString(value.scope),
        "generation" -> Json.fromString(value.generation.toString),
        "digest" -> Json.fromString(value.digest)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionCheckpoint] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            instance <- getField(jsonObject, "instance").flatMap(v => ProjectionInstance_JsonCodec.circeDecoder(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
          } yield ProjectionCheckpoint(instance,scope,generation,digest)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionCheckpoint: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionCheckpoint.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionCheckpoint.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionCheckpoint.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionCheckpoint]] = Lazy(ProjectionCheckpoint_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionCheckpoint]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionCheckpoint] = LazyInstance.value
  }
  
  
  object ProjectionCheckpoint_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionCheckpoint, BaboonBinCodec[ProjectionCheckpoint]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionCheckpoint): Unit = {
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
              // instance: ontology.api/:#ProjectionInstance
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ProjectionInstance_UEBACodec.instance.encode(ctx, fakeWriter, value.instance)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // generation: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.generation)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        ProjectionInstance_UEBACodec.instance.encode(ctx, writer, value.instance)
        BaboonBinTools.writeString(writer, value.scope)
        writer.writeLong(value.generation)
        BaboonBinTools.writeString(writer, value.digest)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionCheckpoint] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionCheckpoint(
            instance = ProjectionInstance_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            generation = wire.readLong(),
            digest = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // instance: ontology.api/:#ProjectionInstance
      // scope: #str
      // digest: #str
      3
    }
  
    def baboonDomainVersion: String = ProjectionCheckpoint.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionCheckpoint.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionCheckpoint.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionCheckpoint]] = Lazy(ProjectionCheckpoint_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionCheckpoint]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionCheckpoint] = LazyInstance.value
  }
}