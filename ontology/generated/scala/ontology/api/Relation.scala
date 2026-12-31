import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class Relation(
    ref: Ref,
    scope: String,
    applicability: Applicability,
    kind: RelationKind,
    sources: List[Ref],
    targets: List[Ref],
    detail: RelationDetail,
    why: String,
    standing: Standing,
    provenance: Provenance
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Relation.baboonDomainVersion
    override def baboonDomainIdentifier: String = Relation.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Relation.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Relation.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Relation.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Relation.baboonMinReaderVersions
  }
  
  object Relation {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Relation"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Relation] = Relation_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Relation] = Relation_UEBACodec.instance
  }
  
  object Relation_JsonCodec extends BaboonJsonCodec.BaseGenerated[Relation, BaboonJsonCodec[Relation]] {
    def encode(ctx: BaboonCodecContext, value: Relation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
        "scope" -> Json.fromString(value.scope),
        "applicability" -> Applicability_JsonCodec.instance.encode(ctx, value.applicability),
        "kind" -> RelationKind_JsonCodec.instance.encode(ctx, value.kind),
        "sources" -> Json.fromValues(value.sources.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "targets" -> Json.fromValues(value.targets.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "detail" -> RelationDetail_JsonCodec.instance.encode(ctx, value.detail),
        "why" -> Json.fromString(value.why),
        "standing" -> Standing_JsonCodec.instance.encode(ctx, value.standing),
        "provenance" -> Provenance_JsonCodec.instance.encode(ctx, value.provenance)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Relation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            applicability <- getField(jsonObject, "applicability").flatMap(v => Applicability_JsonCodec.circeDecoder(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => RelationKind_JsonCodec.circeDecoder(v.hcursor))
            sources <- getField(jsonObject, "sources").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            targets <- getField(jsonObject, "targets").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            detail <- getField(jsonObject, "detail").flatMap(v => RelationDetail_JsonCodec.circeDecoder(v.hcursor))
            why <- getField(jsonObject, "why").flatMap(v => decodeString(v.hcursor))
            standing <- getField(jsonObject, "standing").flatMap(v => Standing_JsonCodec.circeDecoder(v.hcursor))
            provenance <- getField(jsonObject, "provenance").flatMap(v => Provenance_JsonCodec.circeDecoder(v.hcursor))
          } yield Relation(ref,scope,applicability,kind,sources,targets,detail,why,standing,provenance)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Relation: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Relation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Relation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Relation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Relation]] = Lazy(Relation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Relation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Relation] = LazyInstance.value
  }
  
  
  object Relation_UEBACodec extends BaboonBinCodec.BaseGenerated[Relation, BaboonBinCodec[Relation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Relation): Unit = {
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
              // ref: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.ref)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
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
              // applicability: ontology.api/:#Applicability
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Applicability_UEBACodec.instance.encode(ctx, fakeWriter, value.applicability)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // kind: ontology.api/:#RelationKind
              val before = writeMemoryStream.size()
              RelationKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // sources: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.sources.size)
              value.sources.foreach {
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
              // detail: ontology.api/:#RelationDetail
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RelationDetail_UEBACodec.instance.encode(ctx, fakeWriter, value.detail)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // why: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.why)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // standing: ontology.api/:#Standing
              val before = writeMemoryStream.size()
              Standing_UEBACodec.instance.encode(ctx, fakeWriter, value.standing)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // provenance: ontology.api/:#Provenance
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Provenance_UEBACodec.instance.encode(ctx, fakeWriter, value.provenance)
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
        Ref_UEBACodec.instance.encode(ctx, writer, value.ref)
        BaboonBinTools.writeString(writer, value.scope)
        Applicability_UEBACodec.instance.encode(ctx, writer, value.applicability)
        RelationKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        writer.writeInt(value.sources.size)
        value.sources.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.targets.size)
        value.targets.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        RelationDetail_UEBACodec.instance.encode(ctx, writer, value.detail)
        BaboonBinTools.writeString(writer, value.why)
        Standing_UEBACodec.instance.encode(ctx, writer, value.standing)
        Provenance_UEBACodec.instance.encode(ctx, writer, value.provenance)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Relation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Relation(
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            applicability = Applicability_UEBACodec.instance.decode(ctx, wire).toTry.get,
            kind = RelationKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            sources = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            targets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            detail = RelationDetail_UEBACodec.instance.decode(ctx, wire).toTry.get,
            why = _root_.ponygirls.wire.Ueba.string(wire),
            standing = Standing_UEBACodec.instance.decode(ctx, wire).toTry.get,
            provenance = Provenance_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // applicability: ontology.api/:#Applicability
      // sources: #lst[ontology.api/:#Ref]
      // targets: #lst[ontology.api/:#Ref]
      // detail: ontology.api/:#RelationDetail
      // why: #str
      // provenance: ontology.api/:#Provenance
      7
    }
  
    def baboonDomainVersion: String = Relation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Relation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Relation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Relation]] = Lazy(Relation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Relation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Relation] = LazyInstance.value
  }
}