import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class Judgment(
    id: UUID,
    scope: String,
    requestId: UUID,
    presentationId: UUID,
    action: ReviewAction,
    rationale: String,
    actor: Actor,
    recordedAt: String,
    source: Ref,
    presentationSource: Ref,
    input: Ref
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Judgment.baboonDomainVersion
    override def baboonDomainIdentifier: String = Judgment.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Judgment.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Judgment.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Judgment.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Judgment.baboonMinReaderVersions
  }
  
  object Judgment {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Judgment"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Judgment] = Judgment_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Judgment] = Judgment_UEBACodec.instance
  }
  
  object Judgment_JsonCodec extends BaboonJsonCodec.BaseGenerated[Judgment, BaboonJsonCodec[Judgment]] {
    def encode(ctx: BaboonCodecContext, value: Judgment): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "scope" -> Json.fromString(value.scope),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "presentationId" -> Json.fromString(value.presentationId.toString()),
        "action" -> ReviewAction_JsonCodec.instance.encode(ctx, value.action),
        "rationale" -> Json.fromString(value.rationale),
        "actor" -> Actor_JsonCodec.instance.encode(ctx, value.actor),
        "recordedAt" -> Json.fromString(value.recordedAt),
        "source" -> Ref_JsonCodec.instance.encode(ctx, value.source),
        "presentationSource" -> Ref_JsonCodec.instance.encode(ctx, value.presentationSource),
        "input" -> Ref_JsonCodec.instance.encode(ctx, value.input)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Judgment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            presentationId <- getField(jsonObject, "presentationId").flatMap(v => decodeUUID(v.hcursor))
            action <- getField(jsonObject, "action").flatMap(v => ReviewAction_JsonCodec.circeDecoder(v.hcursor))
            rationale <- getField(jsonObject, "rationale").flatMap(v => decodeString(v.hcursor))
            actor <- getField(jsonObject, "actor").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            recordedAt <- getField(jsonObject, "recordedAt").flatMap(v => decodeString(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            presentationSource <- getField(jsonObject, "presentationSource").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            input <- getField(jsonObject, "input").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
          } yield Judgment(id,scope,requestId,presentationId,action,rationale,actor,recordedAt,source,presentationSource,input)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Judgment: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Judgment.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Judgment.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Judgment.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Judgment]] = Lazy(Judgment_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Judgment]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Judgment] = LazyInstance.value
  }
  
  
  object Judgment_UEBACodec extends BaboonBinCodec.BaseGenerated[Judgment, BaboonBinCodec[Judgment]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Judgment): Unit = {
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
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // presentationId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.presentationId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // action: ontology.api/:#ReviewAction
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ReviewAction_UEBACodec.instance.encode(ctx, fakeWriter, value.action)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rationale: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.rationale)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // actor: ontology.api/:#Actor
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Actor_UEBACodec.instance.encode(ctx, fakeWriter, value.actor)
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
              // source: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // presentationSource: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.presentationSource)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // input: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.input)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeString(writer, value.scope)
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeUid(writer, value.presentationId)
        ReviewAction_UEBACodec.instance.encode(ctx, writer, value.action)
        BaboonBinTools.writeString(writer, value.rationale)
        Actor_UEBACodec.instance.encode(ctx, writer, value.actor)
        BaboonBinTools.writeString(writer, value.recordedAt)
        Ref_UEBACodec.instance.encode(ctx, writer, value.source)
        Ref_UEBACodec.instance.encode(ctx, writer, value.presentationSource)
        Ref_UEBACodec.instance.encode(ctx, writer, value.input)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Judgment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Judgment(
            id = BaboonBinTools.readUid(wire),
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire),
            presentationId = BaboonBinTools.readUid(wire),
            action = ReviewAction_UEBACodec.instance.decode(ctx, wire).toTry.get,
            rationale = _root_.ponygirls.wire.Ueba.string(wire),
            actor = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            recordedAt = _root_.ponygirls.wire.Ueba.string(wire),
            source = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            presentationSource = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            input = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // action: ontology.api/:#ReviewAction
      // rationale: #str
      // actor: ontology.api/:#Actor
      // recordedAt: #str
      5
    }
  
    def baboonDomainVersion: String = Judgment.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Judgment.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Judgment.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Judgment]] = Lazy(Judgment_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Judgment]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Judgment] = LazyInstance.value
  }
}