import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ReportedInheritance(
    kind: InheritanceKind,
    sourceScope: String,
    generation: Long,
    sourceFrontier: Long,
    coveredFrontier: Long,
    bindingRefs: List[Ref],
    sourceRefs: List[Ref],
    anchor: Option[InheritanceAnchor]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ReportedInheritance.baboonDomainVersion
    override def baboonDomainIdentifier: String = ReportedInheritance.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ReportedInheritance.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ReportedInheritance.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ReportedInheritance.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ReportedInheritance.baboonMinReaderVersions
  }
  
  object ReportedInheritance {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ReportedInheritance"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ReportedInheritance] = ReportedInheritance_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ReportedInheritance] = ReportedInheritance_UEBACodec.instance
  }
  
  object ReportedInheritance_JsonCodec extends BaboonJsonCodec.BaseGenerated[ReportedInheritance, BaboonJsonCodec[ReportedInheritance]] {
    def encode(ctx: BaboonCodecContext, value: ReportedInheritance): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "kind" -> InheritanceKind_JsonCodec.instance.encode(ctx, value.kind),
        "sourceScope" -> Json.fromString(value.sourceScope),
        "generation" -> Json.fromString(value.generation.toString),
        "sourceFrontier" -> Json.fromString(value.sourceFrontier.toString),
        "coveredFrontier" -> Json.fromString(value.coveredFrontier.toString),
        "bindingRefs" -> Json.fromValues(value.bindingRefs.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "sourceRefs" -> Json.fromValues(value.sourceRefs.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "anchor" -> value.anchor.map(v => InheritanceAnchor_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ReportedInheritance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            kind <- getField(jsonObject, "kind").flatMap(v => InheritanceKind_JsonCodec.circeDecoder(v.hcursor))
            sourceScope <- getField(jsonObject, "sourceScope").flatMap(v => decodeString(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            sourceFrontier <- getField(jsonObject, "sourceFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            coveredFrontier <- getField(jsonObject, "coveredFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            bindingRefs <- getField(jsonObject, "bindingRefs").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            sourceRefs <- getField(jsonObject, "sourceRefs").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            anchor <- getField(jsonObject, "anchor").flatMap(v => decodeOption(InheritanceAnchor_JsonCodec.circeDecoder)(v.hcursor))
          } yield ReportedInheritance(kind,sourceScope,generation,sourceFrontier,coveredFrontier,bindingRefs,sourceRefs,anchor)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReportedInheritance: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ReportedInheritance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReportedInheritance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReportedInheritance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ReportedInheritance]] = Lazy(ReportedInheritance_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ReportedInheritance]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ReportedInheritance] = LazyInstance.value
  }
  
  
  object ReportedInheritance_UEBACodec extends BaboonBinCodec.BaseGenerated[ReportedInheritance, BaboonBinCodec[ReportedInheritance]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ReportedInheritance): Unit = {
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
              // kind: ontology.api/:#InheritanceKind
              val before = writeMemoryStream.size()
              InheritanceKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // sourceScope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sourceScope)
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
              // sourceFrontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.sourceFrontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // coveredFrontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.coveredFrontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // bindingRefs: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.bindingRefs.size)
              value.bindingRefs.foreach {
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
              // anchor: #opt[ontology.api/:#InheritanceAnchor]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.anchor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                InheritanceAnchor_UEBACodec.instance.encode(ctx, fakeWriter, value.anchor.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(40, 1).contains(length), "Invalid UEBA field length: " + length)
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
        InheritanceKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        BaboonBinTools.writeString(writer, value.sourceScope)
        writer.writeLong(value.generation)
        writer.writeLong(value.sourceFrontier)
        writer.writeLong(value.coveredFrontier)
        writer.writeInt(value.bindingRefs.size)
        value.bindingRefs.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.sourceRefs.size)
        value.sourceRefs.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.anchor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          InheritanceAnchor_UEBACodec.instance.encode(ctx, writer, value.anchor.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ReportedInheritance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ReportedInheritance(
            kind = InheritanceKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            sourceScope = _root_.ponygirls.wire.Ueba.string(wire),
            generation = wire.readLong(),
            sourceFrontier = wire.readLong(),
            coveredFrontier = wire.readLong(),
            bindingRefs = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            sourceRefs = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            anchor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(InheritanceAnchor_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // sourceScope: #str
      // bindingRefs: #lst[ontology.api/:#Ref]
      // sourceRefs: #lst[ontology.api/:#Ref]
      // anchor: #opt[ontology.api/:#InheritanceAnchor]
      4
    }
  
    def baboonDomainVersion: String = ReportedInheritance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReportedInheritance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReportedInheritance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ReportedInheritance]] = Lazy(ReportedInheritance_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ReportedInheritance]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ReportedInheritance] = LazyInstance.value
  }
}