import scala.util.Try
import io.circe.Decoder.decodeUUID
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class ProjectionAckInput(
    sessionId: UUID,
    requestId: UUID,
    target: ProjectionTarget,
    observed: ProjectionCheckpoint
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionAckInput.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionAckInput.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionAckInput.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionAckInput.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionAckInput.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionAckInput.baboonMinReaderVersions
  }
  
  object ProjectionAckInput {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionAckInput"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionAckInput] = ProjectionAckInput_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionAckInput] = ProjectionAckInput_UEBACodec.instance
  }
  
  object ProjectionAckInput_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionAckInput, BaboonJsonCodec[ProjectionAckInput]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionAckInput): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sessionId" -> Json.fromString(value.sessionId.toString()),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "target" -> ProjectionTarget_JsonCodec.instance.encode(ctx, value.target),
        "observed" -> ProjectionCheckpoint_JsonCodec.instance.encode(ctx, value.observed)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionAckInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            target <- getField(jsonObject, "target").flatMap(v => ProjectionTarget_JsonCodec.circeDecoder(v.hcursor))
            observed <- getField(jsonObject, "observed").flatMap(v => ProjectionCheckpoint_JsonCodec.circeDecoder(v.hcursor))
          } yield ProjectionAckInput(sessionId,requestId,target,observed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionAckInput: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionAckInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionAckInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionAckInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionAckInput]] = Lazy(ProjectionAckInput_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionAckInput]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionAckInput] = LazyInstance.value
  }
  
  
  object ProjectionAckInput_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionAckInput, BaboonBinCodec[ProjectionAckInput]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionAckInput): Unit = {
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
            {
              // target: ontology.api/:#ProjectionTarget
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ProjectionTarget_UEBACodec.instance.encode(ctx, fakeWriter, value.target)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // observed: ontology.api/:#ProjectionCheckpoint
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ProjectionCheckpoint_UEBACodec.instance.encode(ctx, fakeWriter, value.observed)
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
        BaboonBinTools.writeUid(writer, value.sessionId)
        BaboonBinTools.writeUid(writer, value.requestId)
        ProjectionTarget_UEBACodec.instance.encode(ctx, writer, value.target)
        ProjectionCheckpoint_UEBACodec.instance.encode(ctx, writer, value.observed)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionAckInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionAckInput(
            sessionId = BaboonBinTools.readUid(wire),
            requestId = BaboonBinTools.readUid(wire),
            target = ProjectionTarget_UEBACodec.instance.decode(ctx, wire).toTry.get,
            observed = ProjectionCheckpoint_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // target: ontology.api/:#ProjectionTarget
      // observed: ontology.api/:#ProjectionCheckpoint
      2
    }
  
    def baboonDomainVersion: String = ProjectionAckInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionAckInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionAckInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionAckInput]] = Lazy(ProjectionAckInput_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionAckInput]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionAckInput] = LazyInstance.value
  }
}