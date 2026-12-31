import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class Provenance(
    contributor: Actor,
    recorder: Actor,
    input: UUID,
    recordedAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Provenance.baboonDomainVersion
    override def baboonDomainIdentifier: String = Provenance.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Provenance.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Provenance.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Provenance.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Provenance.baboonMinReaderVersions
  }
  
  object Provenance {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Provenance"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Provenance] = Provenance_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Provenance] = Provenance_UEBACodec.instance
  }
  
  object Provenance_JsonCodec extends BaboonJsonCodec.BaseGenerated[Provenance, BaboonJsonCodec[Provenance]] {
    def encode(ctx: BaboonCodecContext, value: Provenance): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "contributor" -> Actor_JsonCodec.instance.encode(ctx, value.contributor),
        "recorder" -> Actor_JsonCodec.instance.encode(ctx, value.recorder),
        "input" -> Json.fromString(value.input.toString()),
        "recordedAt" -> Json.fromString(value.recordedAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Provenance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            contributor <- getField(jsonObject, "contributor").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            recorder <- getField(jsonObject, "recorder").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            input <- getField(jsonObject, "input").flatMap(v => decodeUUID(v.hcursor))
            recordedAt <- getField(jsonObject, "recordedAt").flatMap(v => decodeString(v.hcursor))
          } yield Provenance(contributor,recorder,input,recordedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Provenance: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Provenance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Provenance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Provenance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Provenance]] = Lazy(Provenance_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Provenance]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Provenance] = LazyInstance.value
  }
  
  
  object Provenance_UEBACodec extends BaboonBinCodec.BaseGenerated[Provenance, BaboonBinCodec[Provenance]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Provenance): Unit = {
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
              // contributor: ontology.api/:#Actor
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Actor_UEBACodec.instance.encode(ctx, fakeWriter, value.contributor)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // recorder: ontology.api/:#Actor
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Actor_UEBACodec.instance.encode(ctx, fakeWriter, value.recorder)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // input: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.input)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // recordedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.recordedAt)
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
        Actor_UEBACodec.instance.encode(ctx, writer, value.contributor)
        Actor_UEBACodec.instance.encode(ctx, writer, value.recorder)
        BaboonBinTools.writeUid(writer, value.input)
        BaboonBinTools.writeString(writer, value.recordedAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Provenance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Provenance(
            contributor = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            recorder = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            input = BaboonBinTools.readUid(wire),
            recordedAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // contributor: ontology.api/:#Actor
      // recorder: ontology.api/:#Actor
      // recordedAt: #str
      3
    }
  
    def baboonDomainVersion: String = Provenance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Provenance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Provenance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Provenance]] = Lazy(Provenance_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Provenance]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Provenance] = LazyInstance.value
  }
}