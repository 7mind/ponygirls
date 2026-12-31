import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class Capsule(
    id: UUID,
    requestId: UUID,
    owner: Actor,
    payload: CapsulePayload,
    payloadDigest: String,
    limits: CapsuleLimits,
    preparedAt: String,
    preparationTrace: RequestTrace
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Capsule.baboonDomainVersion
    override def baboonDomainIdentifier: String = Capsule.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Capsule.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Capsule.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Capsule.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Capsule.baboonMinReaderVersions
  }
  
  object Capsule {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Capsule"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Capsule] = Capsule_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Capsule] = Capsule_UEBACodec.instance
  }
  
  object Capsule_JsonCodec extends BaboonJsonCodec.BaseGenerated[Capsule, BaboonJsonCodec[Capsule]] {
    def encode(ctx: BaboonCodecContext, value: Capsule): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "owner" -> Actor_JsonCodec.instance.encode(ctx, value.owner),
        "payload" -> CapsulePayload_JsonCodec.instance.encode(ctx, value.payload),
        "payloadDigest" -> Json.fromString(value.payloadDigest),
        "limits" -> CapsuleLimits_JsonCodec.instance.encode(ctx, value.limits),
        "preparedAt" -> Json.fromString(value.preparedAt),
        "preparationTrace" -> RequestTrace_JsonCodec.instance.encode(ctx, value.preparationTrace)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Capsule] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            owner <- getField(jsonObject, "owner").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            payload <- getField(jsonObject, "payload").flatMap(v => CapsulePayload_JsonCodec.circeDecoder(v.hcursor))
            payloadDigest <- getField(jsonObject, "payloadDigest").flatMap(v => decodeString(v.hcursor))
            limits <- getField(jsonObject, "limits").flatMap(v => CapsuleLimits_JsonCodec.circeDecoder(v.hcursor))
            preparedAt <- getField(jsonObject, "preparedAt").flatMap(v => decodeString(v.hcursor))
            preparationTrace <- getField(jsonObject, "preparationTrace").flatMap(v => RequestTrace_JsonCodec.circeDecoder(v.hcursor))
          } yield Capsule(id,requestId,owner,payload,payloadDigest,limits,preparedAt,preparationTrace)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Capsule: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Capsule.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Capsule.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Capsule.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Capsule]] = Lazy(Capsule_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Capsule]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Capsule] = LazyInstance.value
  }
  
  
  object Capsule_UEBACodec extends BaboonBinCodec.BaseGenerated[Capsule, BaboonBinCodec[Capsule]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Capsule): Unit = {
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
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
              // payload: ontology.api/:#CapsulePayload
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CapsulePayload_UEBACodec.instance.encode(ctx, fakeWriter, value.payload)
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
              // limits: ontology.api/:#CapsuleLimits
              val before = writeMemoryStream.size()
              CapsuleLimits_UEBACodec.instance.encode(ctx, fakeWriter, value.limits)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 9, "Invalid UEBA field length: " + length)
            }
            {
              // preparedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.preparedAt)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        Actor_UEBACodec.instance.encode(ctx, writer, value.owner)
        CapsulePayload_UEBACodec.instance.encode(ctx, writer, value.payload)
        BaboonBinTools.writeString(writer, value.payloadDigest)
        CapsuleLimits_UEBACodec.instance.encode(ctx, writer, value.limits)
        BaboonBinTools.writeString(writer, value.preparedAt)
        RequestTrace_UEBACodec.instance.encode(ctx, writer, value.preparationTrace)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Capsule] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Capsule(
            id = BaboonBinTools.readUid(wire),
            requestId = BaboonBinTools.readUid(wire),
            owner = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            payload = CapsulePayload_UEBACodec.instance.decode(ctx, wire).toTry.get,
            payloadDigest = _root_.ponygirls.wire.Ueba.string(wire),
            limits = CapsuleLimits_UEBACodec.instance.decode(ctx, wire).toTry.get,
            preparedAt = _root_.ponygirls.wire.Ueba.string(wire),
            preparationTrace = RequestTrace_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // owner: ontology.api/:#Actor
      // payload: ontology.api/:#CapsulePayload
      // payloadDigest: #str
      // preparedAt: #str
      // preparationTrace: ontology.api/:#RequestTrace
      5
    }
  
    def baboonDomainVersion: String = Capsule.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Capsule.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Capsule.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Capsule]] = Lazy(Capsule_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Capsule]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Capsule] = LazyInstance.value
  }
}