import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class Presentation(
    id: UUID,
    owner: Actor,
    reservedSourceRef: Ref,
    payload: PresentationPayload,
    payloadDigest: String,
    createdAt: String,
    preparationTrace: RequestTrace
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Presentation.baboonDomainVersion
    override def baboonDomainIdentifier: String = Presentation.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Presentation.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Presentation.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Presentation.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Presentation.baboonMinReaderVersions
  }
  
  object Presentation {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Presentation"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Presentation] = Presentation_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Presentation] = Presentation_UEBACodec.instance
  }
  
  object Presentation_JsonCodec extends BaboonJsonCodec.BaseGenerated[Presentation, BaboonJsonCodec[Presentation]] {
    def encode(ctx: BaboonCodecContext, value: Presentation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "owner" -> Actor_JsonCodec.instance.encode(ctx, value.owner),
        "reservedSourceRef" -> Ref_JsonCodec.instance.encode(ctx, value.reservedSourceRef),
        "payload" -> PresentationPayload_JsonCodec.instance.encode(ctx, value.payload),
        "payloadDigest" -> Json.fromString(value.payloadDigest),
        "createdAt" -> Json.fromString(value.createdAt),
        "preparationTrace" -> RequestTrace_JsonCodec.instance.encode(ctx, value.preparationTrace)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Presentation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            owner <- getField(jsonObject, "owner").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            reservedSourceRef <- getField(jsonObject, "reservedSourceRef").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            payload <- getField(jsonObject, "payload").flatMap(v => PresentationPayload_JsonCodec.circeDecoder(v.hcursor))
            payloadDigest <- getField(jsonObject, "payloadDigest").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            preparationTrace <- getField(jsonObject, "preparationTrace").flatMap(v => RequestTrace_JsonCodec.circeDecoder(v.hcursor))
          } yield Presentation(id,owner,reservedSourceRef,payload,payloadDigest,createdAt,preparationTrace)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Presentation: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Presentation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Presentation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Presentation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Presentation]] = Lazy(Presentation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Presentation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Presentation] = LazyInstance.value
  }
  
  
  object Presentation_UEBACodec extends BaboonBinCodec.BaseGenerated[Presentation, BaboonBinCodec[Presentation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Presentation): Unit = {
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
              // owner: ontology.api/:#Actor
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Actor_UEBACodec.instance.encode(ctx, fakeWriter, value.owner)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // reservedSourceRef: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.reservedSourceRef)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // payload: ontology.api/:#PresentationPayload
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              PresentationPayload_UEBACodec.instance.encode(ctx, fakeWriter, value.payload)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // payloadDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.payloadDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // createdAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // preparationTrace: ontology.api/:#RequestTrace
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RequestTrace_UEBACodec.instance.encode(ctx, fakeWriter, value.preparationTrace)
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
        BaboonBinTools.writeUid(writer, value.id)
        Actor_UEBACodec.instance.encode(ctx, writer, value.owner)
        Ref_UEBACodec.instance.encode(ctx, writer, value.reservedSourceRef)
        PresentationPayload_UEBACodec.instance.encode(ctx, writer, value.payload)
        BaboonBinTools.writeString(writer, value.payloadDigest)
        BaboonBinTools.writeString(writer, value.createdAt)
        RequestTrace_UEBACodec.instance.encode(ctx, writer, value.preparationTrace)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Presentation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Presentation(
            id = BaboonBinTools.readUid(wire),
            owner = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            reservedSourceRef = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            payload = PresentationPayload_UEBACodec.instance.decode(ctx, wire).toTry.get,
            payloadDigest = _root_.ponygirls.wire.Ueba.string(wire),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            preparationTrace = RequestTrace_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // owner: ontology.api/:#Actor
      // payload: ontology.api/:#PresentationPayload
      // payloadDigest: #str
      // createdAt: #str
      // preparationTrace: ontology.api/:#RequestTrace
      5
    }
  
    def baboonDomainVersion: String = Presentation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Presentation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Presentation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Presentation]] = Lazy(Presentation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Presentation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Presentation] = LazyInstance.value
  }
}