import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class InputReceipt(
    ref: Ref,
    scope: String,
    generation: Long,
    kind: InputKind,
    contributor: Actor,
    recorder: Actor,
    submitter: Actor,
    encoding: String,
    content: String,
    digest: String,
    recordedAt: String,
    contributionContext: ContextRecord,
    ingress: RequestTrace
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = InputReceipt.baboonDomainVersion
    override def baboonDomainIdentifier: String = InputReceipt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = InputReceipt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = InputReceipt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = InputReceipt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = InputReceipt.baboonMinReaderVersions
  }
  
  object InputReceipt {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#InputReceipt"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[InputReceipt] = InputReceipt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[InputReceipt] = InputReceipt_UEBACodec.instance
  }
  
  object InputReceipt_JsonCodec extends BaboonJsonCodec.BaseGenerated[InputReceipt, BaboonJsonCodec[InputReceipt]] {
    def encode(ctx: BaboonCodecContext, value: InputReceipt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
        "scope" -> Json.fromString(value.scope),
        "generation" -> Json.fromString(value.generation.toString),
        "kind" -> InputKind_JsonCodec.instance.encode(ctx, value.kind),
        "contributor" -> Actor_JsonCodec.instance.encode(ctx, value.contributor),
        "recorder" -> Actor_JsonCodec.instance.encode(ctx, value.recorder),
        "submitter" -> Actor_JsonCodec.instance.encode(ctx, value.submitter),
        "encoding" -> Json.fromString(value.encoding),
        "content" -> Json.fromString(value.content),
        "digest" -> Json.fromString(value.digest),
        "recordedAt" -> Json.fromString(value.recordedAt),
        "contributionContext" -> ContextRecord_JsonCodec.instance.encode(ctx, value.contributionContext),
        "ingress" -> RequestTrace_JsonCodec.instance.encode(ctx, value.ingress)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, InputReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => InputKind_JsonCodec.circeDecoder(v.hcursor))
            contributor <- getField(jsonObject, "contributor").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            recorder <- getField(jsonObject, "recorder").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            submitter <- getField(jsonObject, "submitter").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            encoding <- getField(jsonObject, "encoding").flatMap(v => decodeString(v.hcursor))
            content <- getField(jsonObject, "content").flatMap(v => decodeString(v.hcursor))
            digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
            recordedAt <- getField(jsonObject, "recordedAt").flatMap(v => decodeString(v.hcursor))
            contributionContext <- getField(jsonObject, "contributionContext").flatMap(v => ContextRecord_JsonCodec.circeDecoder(v.hcursor))
            ingress <- getField(jsonObject, "ingress").flatMap(v => RequestTrace_JsonCodec.circeDecoder(v.hcursor))
          } yield InputReceipt(ref,scope,generation,kind,contributor,recorder,submitter,encoding,content,digest,recordedAt,contributionContext,ingress)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to InputReceipt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = InputReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InputReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InputReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[InputReceipt]] = Lazy(InputReceipt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[InputReceipt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[InputReceipt] = LazyInstance.value
  }
  
  
  object InputReceipt_UEBACodec extends BaboonBinCodec.BaseGenerated[InputReceipt, BaboonBinCodec[InputReceipt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: InputReceipt): Unit = {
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
              // generation: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.generation)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // kind: ontology.api/:#InputKind
              val before = writeMemoryStream.size()
              InputKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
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
              // submitter: ontology.api/:#Actor
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Actor_UEBACodec.instance.encode(ctx, fakeWriter, value.submitter)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // encoding: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.encoding)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // content: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.content)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // digest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.digest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
            {
              // contributionContext: ontology.api/:#ContextRecord
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ContextRecord_UEBACodec.instance.encode(ctx, fakeWriter, value.contributionContext)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // ingress: ontology.api/:#RequestTrace
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RequestTrace_UEBACodec.instance.encode(ctx, fakeWriter, value.ingress)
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
        writer.writeLong(value.generation)
        InputKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        Actor_UEBACodec.instance.encode(ctx, writer, value.contributor)
        Actor_UEBACodec.instance.encode(ctx, writer, value.recorder)
        Actor_UEBACodec.instance.encode(ctx, writer, value.submitter)
        BaboonBinTools.writeString(writer, value.encoding)
        BaboonBinTools.writeString(writer, value.content)
        BaboonBinTools.writeString(writer, value.digest)
        BaboonBinTools.writeString(writer, value.recordedAt)
        ContextRecord_UEBACodec.instance.encode(ctx, writer, value.contributionContext)
        RequestTrace_UEBACodec.instance.encode(ctx, writer, value.ingress)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, InputReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          InputReceipt(
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            generation = wire.readLong(),
            kind = InputKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            contributor = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            recorder = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            submitter = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            encoding = _root_.ponygirls.wire.Ueba.string(wire),
            content = _root_.ponygirls.wire.Ueba.string(wire),
            digest = _root_.ponygirls.wire.Ueba.string(wire),
            recordedAt = _root_.ponygirls.wire.Ueba.string(wire),
            contributionContext = ContextRecord_UEBACodec.instance.decode(ctx, wire).toTry.get,
            ingress = RequestTrace_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // contributor: ontology.api/:#Actor
      // recorder: ontology.api/:#Actor
      // submitter: ontology.api/:#Actor
      // encoding: #str
      // content: #str
      // digest: #str
      // recordedAt: #str
      // contributionContext: ontology.api/:#ContextRecord
      // ingress: ontology.api/:#RequestTrace
      10
    }
  
    def baboonDomainVersion: String = InputReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InputReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InputReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[InputReceipt]] = Lazy(InputReceipt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[InputReceipt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[InputReceipt] = LazyInstance.value
  }
}