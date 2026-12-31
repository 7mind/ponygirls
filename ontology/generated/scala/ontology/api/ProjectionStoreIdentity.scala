import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ProjectionStoreIdentity(
    format: Int,
    instance: ProjectionInstance
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionStoreIdentity.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionStoreIdentity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionStoreIdentity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionStoreIdentity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionStoreIdentity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionStoreIdentity.baboonMinReaderVersions
  }
  
  object ProjectionStoreIdentity {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionStoreIdentity"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionStoreIdentity] = ProjectionStoreIdentity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionStoreIdentity] = ProjectionStoreIdentity_UEBACodec.instance
  }
  
  object ProjectionStoreIdentity_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionStoreIdentity, BaboonJsonCodec[ProjectionStoreIdentity]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionStoreIdentity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "format" -> Json.fromInt(value.format),
        "instance" -> ProjectionInstance_JsonCodec.instance.encode(ctx, value.instance)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionStoreIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            format <- getField(jsonObject, "format").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            instance <- getField(jsonObject, "instance").flatMap(v => ProjectionInstance_JsonCodec.circeDecoder(v.hcursor))
          } yield ProjectionStoreIdentity(format,instance)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionStoreIdentity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionStoreIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionStoreIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionStoreIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionStoreIdentity]] = Lazy(ProjectionStoreIdentity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionStoreIdentity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionStoreIdentity] = LazyInstance.value
  }
  
  
  object ProjectionStoreIdentity_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionStoreIdentity, BaboonBinCodec[ProjectionStoreIdentity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionStoreIdentity): Unit = {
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
              // format: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.format)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.format)
        ProjectionInstance_UEBACodec.instance.encode(ctx, writer, value.instance)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionStoreIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionStoreIdentity(
            format = wire.readInt(),
            instance = ProjectionInstance_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // instance: ontology.api/:#ProjectionInstance
      1
    }
  
    def baboonDomainVersion: String = ProjectionStoreIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionStoreIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionStoreIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionStoreIdentity]] = Lazy(ProjectionStoreIdentity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionStoreIdentity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionStoreIdentity] = LazyInstance.value
  }
}