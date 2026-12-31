import scala.util.Try
import io.circe.Decoder.decodeUUID
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class ProjectionCheckpointWitness(
    checkpoint: ProjectionCheckpoint,
    sessionId: UUID,
    requestId: UUID
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionCheckpointWitness.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionCheckpointWitness.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionCheckpointWitness.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionCheckpointWitness.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionCheckpointWitness.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionCheckpointWitness.baboonMinReaderVersions
  }
  
  object ProjectionCheckpointWitness {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionCheckpointWitness"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionCheckpointWitness] = ProjectionCheckpointWitness_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionCheckpointWitness] = ProjectionCheckpointWitness_UEBACodec.instance
  }
  
  object ProjectionCheckpointWitness_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionCheckpointWitness, BaboonJsonCodec[ProjectionCheckpointWitness]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionCheckpointWitness): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "checkpoint" -> ProjectionCheckpoint_JsonCodec.instance.encode(ctx, value.checkpoint),
        "sessionId" -> Json.fromString(value.sessionId.toString()),
        "requestId" -> Json.fromString(value.requestId.toString())
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionCheckpointWitness] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            checkpoint <- getField(jsonObject, "checkpoint").flatMap(v => ProjectionCheckpoint_JsonCodec.circeDecoder(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
          } yield ProjectionCheckpointWitness(checkpoint,sessionId,requestId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionCheckpointWitness: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionCheckpointWitness.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionCheckpointWitness.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionCheckpointWitness.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionCheckpointWitness]] = Lazy(ProjectionCheckpointWitness_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionCheckpointWitness]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionCheckpointWitness] = LazyInstance.value
  }
  
  
  object ProjectionCheckpointWitness_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionCheckpointWitness, BaboonBinCodec[ProjectionCheckpointWitness]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionCheckpointWitness): Unit = {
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
              // checkpoint: ontology.api/:#ProjectionCheckpoint
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ProjectionCheckpoint_UEBACodec.instance.encode(ctx, fakeWriter, value.checkpoint)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sessionId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.sessionId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
        ProjectionCheckpoint_UEBACodec.instance.encode(ctx, writer, value.checkpoint)
        BaboonBinTools.writeUid(writer, value.sessionId)
        BaboonBinTools.writeUid(writer, value.requestId)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionCheckpointWitness] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionCheckpointWitness(
            checkpoint = ProjectionCheckpoint_UEBACodec.instance.decode(ctx, wire).toTry.get,
            sessionId = BaboonBinTools.readUid(wire),
            requestId = BaboonBinTools.readUid(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // checkpoint: ontology.api/:#ProjectionCheckpoint
      1
    }
  
    def baboonDomainVersion: String = ProjectionCheckpointWitness.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionCheckpointWitness.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionCheckpointWitness.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionCheckpointWitness]] = Lazy(ProjectionCheckpointWitness_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionCheckpointWitness]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionCheckpointWitness] = LazyInstance.value
  }
}