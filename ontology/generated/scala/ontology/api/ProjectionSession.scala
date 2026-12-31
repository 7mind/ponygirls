import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class ProjectionSession(
    id: UUID,
    fence: CoordinatorFence,
    instance: ProjectionInstance,
    actor: Actor,
    scopes: List[String],
    batchLimit: Int,
    openedAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionSession.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionSession.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionSession.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionSession.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionSession.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionSession.baboonMinReaderVersions
  }
  
  object ProjectionSession {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionSession"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionSession] = ProjectionSession_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionSession] = ProjectionSession_UEBACodec.instance
  }
  
  object ProjectionSession_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionSession, BaboonJsonCodec[ProjectionSession]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionSession): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "fence" -> CoordinatorFence_JsonCodec.instance.encode(ctx, value.fence),
        "instance" -> ProjectionInstance_JsonCodec.instance.encode(ctx, value.instance),
        "actor" -> Actor_JsonCodec.instance.encode(ctx, value.actor),
        "scopes" -> Json.fromValues(value.scopes.map(e => Json.fromString(e))),
        "batchLimit" -> Json.fromInt(value.batchLimit),
        "openedAt" -> Json.fromString(value.openedAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionSession] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            fence <- getField(jsonObject, "fence").flatMap(v => CoordinatorFence_JsonCodec.circeDecoder(v.hcursor))
            instance <- getField(jsonObject, "instance").flatMap(v => ProjectionInstance_JsonCodec.circeDecoder(v.hcursor))
            actor <- getField(jsonObject, "actor").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            scopes <- getField(jsonObject, "scopes").flatMap(v => decodeList(decodeString)(v.hcursor))
            batchLimit <- getField(jsonObject, "batchLimit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            openedAt <- getField(jsonObject, "openedAt").flatMap(v => decodeString(v.hcursor))
          } yield ProjectionSession(id,fence,instance,actor,scopes,batchLimit,openedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionSession: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionSession.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionSession.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionSession.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionSession]] = Lazy(ProjectionSession_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionSession]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionSession] = LazyInstance.value
  }
  
  
  object ProjectionSession_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionSession, BaboonBinCodec[ProjectionSession]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionSession): Unit = {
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
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // fence: ontology.api/:#CoordinatorFence
              val before = writeMemoryStream.size()
              CoordinatorFence_UEBACodec.instance.encode(ctx, fakeWriter, value.fence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 25, "Invalid UEBA field length: " + length)
            }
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
              // actor: ontology.api/:#Actor
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Actor_UEBACodec.instance.encode(ctx, fakeWriter, value.actor)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // scopes: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.scopes.size)
              value.scopes.foreach {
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
              // batchLimit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.batchLimit)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // openedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.openedAt)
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
        BaboonBinTools.writeUid(writer, value.id)
        CoordinatorFence_UEBACodec.instance.encode(ctx, writer, value.fence)
        ProjectionInstance_UEBACodec.instance.encode(ctx, writer, value.instance)
        Actor_UEBACodec.instance.encode(ctx, writer, value.actor)
        writer.writeInt(value.scopes.size)
        value.scopes.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        writer.writeInt(value.batchLimit)
        BaboonBinTools.writeString(writer, value.openedAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionSession] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionSession(
            id = BaboonBinTools.readUid(wire),
            fence = CoordinatorFence_UEBACodec.instance.decode(ctx, wire).toTry.get,
            instance = ProjectionInstance_UEBACodec.instance.decode(ctx, wire).toTry.get,
            actor = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scopes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            batchLimit = wire.readInt(),
            openedAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // instance: ontology.api/:#ProjectionInstance
      // actor: ontology.api/:#Actor
      // scopes: #lst[#str]
      // openedAt: #str
      4
    }
  
    def baboonDomainVersion: String = ProjectionSession.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionSession.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionSession.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionSession]] = Lazy(ProjectionSession_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionSession]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionSession] = LazyInstance.value
  }
}