import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class ProjectionInstance(
    targetId: String,
    incarnation: UUID
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionInstance.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionInstance.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionInstance.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionInstance.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionInstance.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionInstance.baboonMinReaderVersions
  }
  
  object ProjectionInstance {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionInstance"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionInstance] = ProjectionInstance_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionInstance] = ProjectionInstance_UEBACodec.instance
  }
  
  object ProjectionInstance_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionInstance, BaboonJsonCodec[ProjectionInstance]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionInstance): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "targetId" -> Json.fromString(value.targetId),
        "incarnation" -> Json.fromString(value.incarnation.toString())
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionInstance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            targetId <- getField(jsonObject, "targetId").flatMap(v => decodeString(v.hcursor))
            incarnation <- getField(jsonObject, "incarnation").flatMap(v => decodeUUID(v.hcursor))
          } yield ProjectionInstance(targetId,incarnation)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionInstance: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionInstance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionInstance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionInstance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionInstance]] = Lazy(ProjectionInstance_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionInstance]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionInstance] = LazyInstance.value
  }
  
  
  object ProjectionInstance_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionInstance, BaboonBinCodec[ProjectionInstance]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionInstance): Unit = {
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
              // targetId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.targetId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // incarnation: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.incarnation)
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
        BaboonBinTools.writeString(writer, value.targetId)
        BaboonBinTools.writeUid(writer, value.incarnation)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionInstance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionInstance(
            targetId = _root_.ponygirls.wire.Ueba.string(wire),
            incarnation = BaboonBinTools.readUid(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetId: #str
      1
    }
  
    def baboonDomainVersion: String = ProjectionInstance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionInstance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionInstance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionInstance]] = Lazy(ProjectionInstance_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionInstance]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionInstance] = LazyInstance.value
  }
}