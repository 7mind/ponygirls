import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class Binding(
    ref: Ref,
    scope: String,
    definition: Ref,
    context: List[Ref],
    workContext: String,
    provenance: Provenance
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Binding.baboonDomainVersion
    override def baboonDomainIdentifier: String = Binding.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Binding.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Binding.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Binding.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Binding.baboonMinReaderVersions
  }
  
  object Binding {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Binding"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Binding] = Binding_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Binding] = Binding_UEBACodec.instance
  }
  
  object Binding_JsonCodec extends BaboonJsonCodec.BaseGenerated[Binding, BaboonJsonCodec[Binding]] {
    def encode(ctx: BaboonCodecContext, value: Binding): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
        "scope" -> Json.fromString(value.scope),
        "definition" -> Ref_JsonCodec.instance.encode(ctx, value.definition),
        "context" -> Json.fromValues(value.context.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "workContext" -> Json.fromString(value.workContext),
        "provenance" -> Provenance_JsonCodec.instance.encode(ctx, value.provenance)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Binding] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            definition <- getField(jsonObject, "definition").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            context <- getField(jsonObject, "context").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            workContext <- getField(jsonObject, "workContext").flatMap(v => decodeString(v.hcursor))
            provenance <- getField(jsonObject, "provenance").flatMap(v => Provenance_JsonCodec.circeDecoder(v.hcursor))
          } yield Binding(ref,scope,definition,context,workContext,provenance)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Binding: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Binding.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Binding.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Binding.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Binding]] = Lazy(Binding_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Binding]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Binding] = LazyInstance.value
  }
  
  
  object Binding_UEBACodec extends BaboonBinCodec.BaseGenerated[Binding, BaboonBinCodec[Binding]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Binding): Unit = {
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
              // definition: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.definition)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // context: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.context.size)
              value.context.foreach {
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
              // workContext: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.workContext)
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
        Ref_UEBACodec.instance.encode(ctx, writer, value.definition)
        writer.writeInt(value.context.size)
        value.context.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        BaboonBinTools.writeString(writer, value.workContext)
        Provenance_UEBACodec.instance.encode(ctx, writer, value.provenance)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Binding] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Binding(
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            definition = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            context = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            workContext = _root_.ponygirls.wire.Ueba.string(wire),
            provenance = Provenance_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // context: #lst[ontology.api/:#Ref]
      // workContext: #str
      // provenance: ontology.api/:#Provenance
      4
    }
  
    def baboonDomainVersion: String = Binding.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Binding.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Binding.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Binding]] = Lazy(Binding_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Binding]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Binding] = LazyInstance.value
  }
}