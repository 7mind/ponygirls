import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class Definition(
    ref: Ref,
    scope: String,
    applicability: Applicability,
    content: Content,
    standing: Standing,
    basis: List[Ref],
    changeReason: Option[String],
    provenance: Provenance
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Definition.baboonDomainVersion
    override def baboonDomainIdentifier: String = Definition.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Definition.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Definition.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Definition.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Definition.baboonMinReaderVersions
  }
  
  object Definition {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Definition"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Definition] = Definition_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Definition] = Definition_UEBACodec.instance
  }
  
  object Definition_JsonCodec extends BaboonJsonCodec.BaseGenerated[Definition, BaboonJsonCodec[Definition]] {
    def encode(ctx: BaboonCodecContext, value: Definition): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
        "scope" -> Json.fromString(value.scope),
        "applicability" -> Applicability_JsonCodec.instance.encode(ctx, value.applicability),
        "content" -> Content_JsonCodec.instance.encode(ctx, value.content),
        "standing" -> Standing_JsonCodec.instance.encode(ctx, value.standing),
        "basis" -> Json.fromValues(value.basis.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "changeReason" -> value.changeReason.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "provenance" -> Provenance_JsonCodec.instance.encode(ctx, value.provenance)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Definition] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            applicability <- getField(jsonObject, "applicability").flatMap(v => Applicability_JsonCodec.circeDecoder(v.hcursor))
            content <- getField(jsonObject, "content").flatMap(v => Content_JsonCodec.circeDecoder(v.hcursor))
            standing <- getField(jsonObject, "standing").flatMap(v => Standing_JsonCodec.circeDecoder(v.hcursor))
            basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            changeReason <- getField(jsonObject, "changeReason").flatMap(v => decodeOption(decodeString)(v.hcursor))
            provenance <- getField(jsonObject, "provenance").flatMap(v => Provenance_JsonCodec.circeDecoder(v.hcursor))
          } yield Definition(ref,scope,applicability,content,standing,basis,changeReason,provenance)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Definition: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Definition.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Definition.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Definition.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Definition]] = Lazy(Definition_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Definition]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Definition] = LazyInstance.value
  }
  
  
  object Definition_UEBACodec extends BaboonBinCodec.BaseGenerated[Definition, BaboonBinCodec[Definition]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Definition): Unit = {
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
              // content: ontology.api/:#Content
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Content_UEBACodec.instance.encode(ctx, fakeWriter, value.content)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 2, "Invalid UEBA field length: " + length)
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
              // basis: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.basis.size)
              value.basis.foreach {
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
              // changeReason: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.changeReason.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.changeReason.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        Content_UEBACodec.instance.encode(ctx, writer, value.content)
        Standing_UEBACodec.instance.encode(ctx, writer, value.standing)
        writer.writeInt(value.basis.size)
        value.basis.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.changeReason.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.changeReason.get)
        }
        Provenance_UEBACodec.instance.encode(ctx, writer, value.provenance)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Definition] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Definition(
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            applicability = Applicability_UEBACodec.instance.decode(ctx, wire).toTry.get,
            content = Content_UEBACodec.instance.decode(ctx, wire).toTry.get,
            standing = Standing_UEBACodec.instance.decode(ctx, wire).toTry.get,
            basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            changeReason = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            provenance = Provenance_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // applicability: ontology.api/:#Applicability
      // content: ontology.api/:#Content
      // basis: #lst[ontology.api/:#Ref]
      // changeReason: #opt[#str]
      // provenance: ontology.api/:#Provenance
      6
    }
  
    def baboonDomainVersion: String = Definition.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Definition.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Definition.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Definition]] = Lazy(Definition_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Definition]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Definition] = LazyInstance.value
  }
}