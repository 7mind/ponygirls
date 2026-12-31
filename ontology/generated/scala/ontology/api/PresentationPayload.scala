import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class PresentationPayload(
    scope: String,
    generation: Long,
    targets: List[Ref],
    records: List[GraphRecord],
    sourceRefs: List[Ref],
    manifest: PresentationManifest
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PresentationPayload.baboonDomainVersion
    override def baboonDomainIdentifier: String = PresentationPayload.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PresentationPayload.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PresentationPayload.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PresentationPayload.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PresentationPayload.baboonMinReaderVersions
  }
  
  object PresentationPayload {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#PresentationPayload"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PresentationPayload] = PresentationPayload_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PresentationPayload] = PresentationPayload_UEBACodec.instance
  }
  
  object PresentationPayload_JsonCodec extends BaboonJsonCodec.BaseGenerated[PresentationPayload, BaboonJsonCodec[PresentationPayload]] {
    def encode(ctx: BaboonCodecContext, value: PresentationPayload): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "generation" -> Json.fromString(value.generation.toString),
        "targets" -> Json.fromValues(value.targets.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "records" -> Json.fromValues(value.records.map(e => GraphRecord_JsonCodec.instance.encode(ctx, e))),
        "sourceRefs" -> Json.fromValues(value.sourceRefs.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "manifest" -> PresentationManifest_JsonCodec.instance.encode(ctx, value.manifest)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PresentationPayload] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            targets <- getField(jsonObject, "targets").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            records <- getField(jsonObject, "records").flatMap(v => decodeList(GraphRecord_JsonCodec.circeDecoder)(v.hcursor))
            sourceRefs <- getField(jsonObject, "sourceRefs").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            manifest <- getField(jsonObject, "manifest").flatMap(v => PresentationManifest_JsonCodec.circeDecoder(v.hcursor))
          } yield PresentationPayload(scope,generation,targets,records,sourceRefs,manifest)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PresentationPayload: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PresentationPayload.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PresentationPayload.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PresentationPayload.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PresentationPayload]] = Lazy(PresentationPayload_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PresentationPayload]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PresentationPayload] = LazyInstance.value
  }
  
  
  object PresentationPayload_UEBACodec extends BaboonBinCodec.BaseGenerated[PresentationPayload, BaboonBinCodec[PresentationPayload]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PresentationPayload): Unit = {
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
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // generation: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.generation)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // targets: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.targets.size)
              value.targets.foreach {
                i =>
                  Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // records: #lst[ontology.api/:#GraphRecord]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.records.size)
              value.records.foreach {
                i =>
                  GraphRecord_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sourceRefs: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.sourceRefs.size)
              value.sourceRefs.foreach {
                i =>
                  Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // manifest: ontology.api/:#PresentationManifest
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              PresentationManifest_UEBACodec.instance.encode(ctx, fakeWriter, value.manifest)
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
        BaboonBinTools.writeString(writer, value.scope)
        writer.writeLong(value.generation)
        writer.writeInt(value.targets.size)
        value.targets.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.records.size)
        value.records.foreach {
          i =>
            GraphRecord_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.sourceRefs.size)
        value.sourceRefs.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        PresentationManifest_UEBACodec.instance.encode(ctx, writer, value.manifest)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PresentationPayload] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PresentationPayload(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            generation = wire.readLong(),
            targets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            records = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => GraphRecord_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            sourceRefs = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            manifest = PresentationManifest_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // targets: #lst[ontology.api/:#Ref]
      // records: #lst[ontology.api/:#GraphRecord]
      // sourceRefs: #lst[ontology.api/:#Ref]
      // manifest: ontology.api/:#PresentationManifest
      5
    }
  
    def baboonDomainVersion: String = PresentationPayload.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PresentationPayload.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PresentationPayload.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PresentationPayload]] = Lazy(PresentationPayload_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PresentationPayload]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PresentationPayload] = LazyInstance.value
  }
}