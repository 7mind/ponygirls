import scala.util.Try
import io.circe.Decoder.decodeUUID
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class Ref(
    id: UUID,
    revision: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Ref.baboonDomainVersion
    override def baboonDomainIdentifier: String = Ref.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Ref.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Ref.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Ref.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Ref.baboonMinReaderVersions
  }
  
  object Ref {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Ref"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Ref] = Ref_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Ref] = Ref_UEBACodec.instance
  }
  
  object Ref_JsonCodec extends BaboonJsonCodec.BaseGenerated[Ref, BaboonJsonCodec[Ref]] {
    def encode(ctx: BaboonCodecContext, value: Ref): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "revision" -> Json.fromInt(value.revision)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Ref] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield Ref(id,revision)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Ref: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Ref.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Ref.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Ref.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Ref]] = Lazy(Ref_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Ref]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Ref] = LazyInstance.value
  }
  
  
  object Ref_UEBACodec extends BaboonBinCodec.BaseGenerated[Ref, BaboonBinCodec[Ref]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Ref): Unit = {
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
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.revision)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Ref] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Ref(
            id = BaboonBinTools.readUid(wire),
            revision = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Ref.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Ref.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Ref.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Ref]] = Lazy(Ref_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Ref]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Ref] = LazyInstance.value
  }
}