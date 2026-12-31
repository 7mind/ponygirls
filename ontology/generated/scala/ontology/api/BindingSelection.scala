import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class BindingSelection(
    ref: Ref,
    scope: String,
    binding: Ref,
    selected: Boolean,
    reason: String,
    basis: List[Ref],
    provenance: Provenance
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = BindingSelection.baboonDomainVersion
    override def baboonDomainIdentifier: String = BindingSelection.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = BindingSelection.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = BindingSelection.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = BindingSelection.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = BindingSelection.baboonMinReaderVersions
  }
  
  object BindingSelection {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#BindingSelection"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[BindingSelection] = BindingSelection_JsonCodec.instance
    def codecUeba: BaboonBinCodec[BindingSelection] = BindingSelection_UEBACodec.instance
  }
  
  object BindingSelection_JsonCodec extends BaboonJsonCodec.BaseGenerated[BindingSelection, BaboonJsonCodec[BindingSelection]] {
    def encode(ctx: BaboonCodecContext, value: BindingSelection): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
        "scope" -> Json.fromString(value.scope),
        "binding" -> Ref_JsonCodec.instance.encode(ctx, value.binding),
        "selected" -> Json.fromBoolean(value.selected),
        "reason" -> Json.fromString(value.reason),
        "basis" -> Json.fromValues(value.basis.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "provenance" -> Provenance_JsonCodec.instance.encode(ctx, value.provenance)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, BindingSelection] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            binding <- getField(jsonObject, "binding").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            selected <- getField(jsonObject, "selected").flatMap(v => decodeBoolean(v.hcursor))
            reason <- getField(jsonObject, "reason").flatMap(v => decodeString(v.hcursor))
            basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            provenance <- getField(jsonObject, "provenance").flatMap(v => Provenance_JsonCodec.circeDecoder(v.hcursor))
          } yield BindingSelection(ref,scope,binding,selected,reason,basis,provenance)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to BindingSelection: object expected"))
      }
    }
  
    def baboonDomainVersion: String = BindingSelection.baboonDomainVersion
    
    def baboonDomainIdentifier: String = BindingSelection.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = BindingSelection.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[BindingSelection]] = Lazy(BindingSelection_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[BindingSelection]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[BindingSelection] = LazyInstance.value
  }
  
  
  object BindingSelection_UEBACodec extends BaboonBinCodec.BaseGenerated[BindingSelection, BaboonBinCodec[BindingSelection]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: BindingSelection): Unit = {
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
              // binding: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.binding)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // selected: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.selected)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // reason: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.reason)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        Ref_UEBACodec.instance.encode(ctx, writer, value.binding)
        writer.writeBoolean(value.selected)
        BaboonBinTools.writeString(writer, value.reason)
        writer.writeInt(value.basis.size)
        value.basis.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        Provenance_UEBACodec.instance.encode(ctx, writer, value.provenance)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, BindingSelection] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          BindingSelection(
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            binding = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            selected = _root_.ponygirls.wire.Ueba.flag(wire),
            reason = _root_.ponygirls.wire.Ueba.string(wire),
            basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            provenance = Provenance_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // reason: #str
      // basis: #lst[ontology.api/:#Ref]
      // provenance: ontology.api/:#Provenance
      4
    }
  
    def baboonDomainVersion: String = BindingSelection.baboonDomainVersion
    
    def baboonDomainIdentifier: String = BindingSelection.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = BindingSelection.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[BindingSelection]] = Lazy(BindingSelection_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[BindingSelection]] = cachedLazyInstance
    override def instance: BaboonBinCodec[BindingSelection] = LazyInstance.value
  }
}