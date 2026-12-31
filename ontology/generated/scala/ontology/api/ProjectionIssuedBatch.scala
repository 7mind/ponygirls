import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ProjectionIssuedBatch(
    startIndex: Int,
    targets: List[ProjectionTarget]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionIssuedBatch.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionIssuedBatch.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionIssuedBatch.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionIssuedBatch.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionIssuedBatch.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionIssuedBatch.baboonMinReaderVersions
  }
  
  object ProjectionIssuedBatch {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionIssuedBatch"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionIssuedBatch] = ProjectionIssuedBatch_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionIssuedBatch] = ProjectionIssuedBatch_UEBACodec.instance
  }
  
  object ProjectionIssuedBatch_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionIssuedBatch, BaboonJsonCodec[ProjectionIssuedBatch]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionIssuedBatch): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "startIndex" -> Json.fromInt(value.startIndex),
        "targets" -> Json.fromValues(value.targets.map(e => ProjectionTarget_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionIssuedBatch] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            startIndex <- getField(jsonObject, "startIndex").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            targets <- getField(jsonObject, "targets").flatMap(v => decodeList(ProjectionTarget_JsonCodec.circeDecoder)(v.hcursor))
          } yield ProjectionIssuedBatch(startIndex,targets)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionIssuedBatch: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionIssuedBatch.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionIssuedBatch.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionIssuedBatch.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionIssuedBatch]] = Lazy(ProjectionIssuedBatch_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionIssuedBatch]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionIssuedBatch] = LazyInstance.value
  }
  
  
  object ProjectionIssuedBatch_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionIssuedBatch, BaboonBinCodec[ProjectionIssuedBatch]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionIssuedBatch): Unit = {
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
              // startIndex: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.startIndex)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // targets: #lst[ontology.api/:#ProjectionTarget]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.targets.size)
              value.targets.foreach {
                i =>
                  ProjectionTarget_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.startIndex)
        writer.writeInt(value.targets.size)
        value.targets.foreach {
          i =>
            ProjectionTarget_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionIssuedBatch] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionIssuedBatch(
            startIndex = wire.readInt(),
            targets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ProjectionTarget_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targets: #lst[ontology.api/:#ProjectionTarget]
      1
    }
  
    def baboonDomainVersion: String = ProjectionIssuedBatch.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionIssuedBatch.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionIssuedBatch.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionIssuedBatch]] = Lazy(ProjectionIssuedBatch_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionIssuedBatch]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionIssuedBatch] = LazyInstance.value
  }
}