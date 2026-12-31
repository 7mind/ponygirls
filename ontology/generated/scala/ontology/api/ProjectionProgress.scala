import scala.util.Try
import io.circe.Decoder.decodeOption
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ProjectionProgress(
    issuedThrough: Int,
    batch: Option[ProjectionIssuedBatch]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionProgress.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionProgress.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionProgress.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionProgress.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionProgress.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionProgress.baboonMinReaderVersions
  }
  
  object ProjectionProgress {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionProgress"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionProgress] = ProjectionProgress_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionProgress] = ProjectionProgress_UEBACodec.instance
  }
  
  object ProjectionProgress_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionProgress, BaboonJsonCodec[ProjectionProgress]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionProgress): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "issuedThrough" -> Json.fromInt(value.issuedThrough),
        "batch" -> value.batch.map(v => ProjectionIssuedBatch_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionProgress] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            issuedThrough <- getField(jsonObject, "issuedThrough").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            batch <- getField(jsonObject, "batch").flatMap(v => decodeOption(ProjectionIssuedBatch_JsonCodec.circeDecoder)(v.hcursor))
          } yield ProjectionProgress(issuedThrough,batch)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionProgress: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionProgress.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionProgress.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionProgress.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionProgress]] = Lazy(ProjectionProgress_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionProgress]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionProgress] = LazyInstance.value
  }
  
  
  object ProjectionProgress_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionProgress, BaboonBinCodec[ProjectionProgress]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionProgress): Unit = {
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
              // issuedThrough: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.issuedThrough)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // batch: #opt[ontology.api/:#ProjectionIssuedBatch]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.batch.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ProjectionIssuedBatch_UEBACodec.instance.encode(ctx, fakeWriter, value.batch.get)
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
        writer.writeInt(value.issuedThrough)
        if (value.batch.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ProjectionIssuedBatch_UEBACodec.instance.encode(ctx, writer, value.batch.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionProgress] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionProgress(
            issuedThrough = wire.readInt(),
            batch = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ProjectionIssuedBatch_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // batch: #opt[ontology.api/:#ProjectionIssuedBatch]
      1
    }
  
    def baboonDomainVersion: String = ProjectionProgress.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionProgress.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionProgress.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionProgress]] = Lazy(ProjectionProgress_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionProgress]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionProgress] = LazyInstance.value
  }
}