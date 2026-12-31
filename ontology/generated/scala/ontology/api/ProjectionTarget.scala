import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ProjectionTarget(
    scope: String,
    generation: Long,
    digest: String,
    origin: ProjectionTargetOrigin
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionTarget.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionTarget.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionTarget.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionTarget.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionTarget.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionTarget.baboonMinReaderVersions
  }
  
  object ProjectionTarget {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionTarget"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionTarget] = ProjectionTarget_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionTarget] = ProjectionTarget_UEBACodec.instance
  }
  
  object ProjectionTarget_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionTarget, BaboonJsonCodec[ProjectionTarget]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionTarget): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "generation" -> Json.fromString(value.generation.toString),
        "digest" -> Json.fromString(value.digest),
        "origin" -> ProjectionTargetOrigin_JsonCodec.instance.encode(ctx, value.origin)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionTarget] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
            origin <- getField(jsonObject, "origin").flatMap(v => ProjectionTargetOrigin_JsonCodec.circeDecoder(v.hcursor))
          } yield ProjectionTarget(scope,generation,digest,origin)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionTarget: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionTarget.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionTarget.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionTarget.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionTarget]] = Lazy(ProjectionTarget_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionTarget]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionTarget] = LazyInstance.value
  }
  
  
  object ProjectionTarget_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionTarget, BaboonBinCodec[ProjectionTarget]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionTarget): Unit = {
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
            {
              // origin: ontology.api/:#ProjectionTargetOrigin
              val before = writeMemoryStream.size()
              ProjectionTargetOrigin_UEBACodec.instance.encode(ctx, fakeWriter, value.origin)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.scope)
        writer.writeLong(value.generation)
        BaboonBinTools.writeString(writer, value.digest)
        ProjectionTargetOrigin_UEBACodec.instance.encode(ctx, writer, value.origin)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionTarget] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionTarget(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            generation = wire.readLong(),
            digest = _root_.ponygirls.wire.Ueba.string(wire),
            origin = ProjectionTargetOrigin_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // digest: #str
      2
    }
  
    def baboonDomainVersion: String = ProjectionTarget.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionTarget.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionTarget.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionTarget]] = Lazy(ProjectionTarget_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionTarget]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionTarget] = LazyInstance.value
  }
}