import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class PutResult(
    key: String,
    revision: Int,
    metadata: Metadata,
    replayed: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PutResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = PutResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PutResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PutResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PutResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PutResult.baboonMinReaderVersions
  }
  
  object PutResult {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#PutResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PutResult] = PutResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PutResult] = PutResult_UEBACodec.instance
  }
  
  object PutResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[PutResult, BaboonJsonCodec[PutResult]] {
    def encode(ctx: BaboonCodecContext, value: PutResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "key" -> Json.fromString(value.key),
        "revision" -> Json.fromInt(value.revision),
        "metadata" -> Metadata_JsonCodec.instance.encode(ctx, value.metadata),
        "replayed" -> Json.fromBoolean(value.replayed)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PutResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            key <- getField(jsonObject, "key").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            metadata <- getField(jsonObject, "metadata").flatMap(v => Metadata_JsonCodec.circeDecoder(v.hcursor))
            replayed <- getField(jsonObject, "replayed").flatMap(v => decodeBoolean(v.hcursor))
          } yield PutResult(key,revision,metadata,replayed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PutResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PutResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PutResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PutResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PutResult]] = Lazy(PutResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PutResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PutResult] = LazyInstance.value
  }
  
  
  object PutResult_UEBACodec extends BaboonBinCodec.BaseGenerated[PutResult, BaboonBinCodec[PutResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PutResult): Unit = {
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
              // key: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.key)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // metadata: haystack.api/:#Metadata
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Metadata_UEBACodec.instance.encode(ctx, fakeWriter, value.metadata)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // replayed: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.replayed)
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
        BaboonBinTools.writeString(writer, value.key)
        writer.writeInt(value.revision)
        Metadata_UEBACodec.instance.encode(ctx, writer, value.metadata)
        writer.writeBoolean(value.replayed)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PutResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PutResult(
            key = _root_.ponygirls.wire.Ueba.string(wire),
            revision = wire.readInt(),
            metadata = Metadata_UEBACodec.instance.decode(ctx, wire).toTry.get,
            replayed = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // key: #str
      // metadata: haystack.api/:#Metadata
      2
    }
  
    def baboonDomainVersion: String = PutResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PutResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PutResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PutResult]] = Lazy(PutResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PutResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PutResult] = LazyInstance.value
  }
}