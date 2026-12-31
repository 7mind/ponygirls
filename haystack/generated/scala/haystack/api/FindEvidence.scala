import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class FindEvidence(
    kind: FindEvidenceKind,
    field: String,
    pointer: String,
    revision: Int,
    excerpt: String,
    cutBefore: Boolean,
    cutAfter: Boolean,
    marks: List[FindMark]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindEvidence.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindEvidence.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindEvidence.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindEvidence.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindEvidence.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindEvidence.baboonMinReaderVersions
  }
  
  object FindEvidence {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindEvidence"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindEvidence] = FindEvidence_JsonCodec.instance
    def codecUeba: BaboonBinCodec[FindEvidence] = FindEvidence_UEBACodec.instance
  }
  
  object FindEvidence_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindEvidence, BaboonJsonCodec[FindEvidence]] {
    def encode(ctx: BaboonCodecContext, value: FindEvidence): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "kind" -> FindEvidenceKind_JsonCodec.instance.encode(ctx, value.kind),
        "field" -> Json.fromString(value.field),
        "pointer" -> Json.fromString(value.pointer),
        "revision" -> Json.fromInt(value.revision),
        "excerpt" -> Json.fromString(value.excerpt),
        "cutBefore" -> Json.fromBoolean(value.cutBefore),
        "cutAfter" -> Json.fromBoolean(value.cutAfter),
        "marks" -> Json.fromValues(value.marks.map(e => FindMark_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindEvidence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            kind <- getField(jsonObject, "kind").flatMap(v => FindEvidenceKind_JsonCodec.circeDecoder(v.hcursor))
            field <- getField(jsonObject, "field").flatMap(v => decodeString(v.hcursor))
            pointer <- getField(jsonObject, "pointer").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            excerpt <- getField(jsonObject, "excerpt").flatMap(v => decodeString(v.hcursor))
            cutBefore <- getField(jsonObject, "cutBefore").flatMap(v => decodeBoolean(v.hcursor))
            cutAfter <- getField(jsonObject, "cutAfter").flatMap(v => decodeBoolean(v.hcursor))
            marks <- getField(jsonObject, "marks").flatMap(v => decodeList(FindMark_JsonCodec.circeDecoder)(v.hcursor))
          } yield FindEvidence(kind,field,pointer,revision,excerpt,cutBefore,cutAfter,marks)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindEvidence: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindEvidence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindEvidence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindEvidence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindEvidence]] = Lazy(FindEvidence_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindEvidence]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindEvidence] = LazyInstance.value
  }
  
  
  object FindEvidence_UEBACodec extends BaboonBinCodec.BaseGenerated[FindEvidence, BaboonBinCodec[FindEvidence]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: FindEvidence): Unit = {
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
              // kind: haystack.api/:#FindEvidenceKind
              val before = writeMemoryStream.size()
              FindEvidenceKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // field: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.field)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // pointer: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.pointer)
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
              // excerpt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.excerpt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cutBefore: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.cutBefore)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // cutAfter: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.cutAfter)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // marks: #lst[haystack.api/:#FindMark]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.marks.size)
              value.marks.foreach {
                i =>
                  FindMark_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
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
        FindEvidenceKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        BaboonBinTools.writeString(writer, value.field)
        BaboonBinTools.writeString(writer, value.pointer)
        writer.writeInt(value.revision)
        BaboonBinTools.writeString(writer, value.excerpt)
        writer.writeBoolean(value.cutBefore)
        writer.writeBoolean(value.cutAfter)
        writer.writeInt(value.marks.size)
        value.marks.foreach {
          i =>
            FindMark_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, FindEvidence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          FindEvidence(
            kind = FindEvidenceKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            field = _root_.ponygirls.wire.Ueba.string(wire),
            pointer = _root_.ponygirls.wire.Ueba.string(wire),
            revision = wire.readInt(),
            excerpt = _root_.ponygirls.wire.Ueba.string(wire),
            cutBefore = _root_.ponygirls.wire.Ueba.flag(wire),
            cutAfter = _root_.ponygirls.wire.Ueba.flag(wire),
            marks = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => FindMark_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // field: #str
      // pointer: #str
      // excerpt: #str
      // marks: #lst[haystack.api/:#FindMark]
      4
    }
  
    def baboonDomainVersion: String = FindEvidence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindEvidence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindEvidence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[FindEvidence]] = Lazy(FindEvidence_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[FindEvidence]] = cachedLazyInstance
    override def instance: BaboonBinCodec[FindEvidence] = LazyInstance.value
  }
}